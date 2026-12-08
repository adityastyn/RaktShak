package com.raktshak.service;

import com.raktshak.dao.AlertDAO;
import com.raktshak.dao.InventoryDAO;
import com.raktshak.model.AlertEvent;
import com.raktshak.model.Inventory;
import com.raktshak.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.PrintWriter;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * AlertService — Event-driven inventory monitoring + SSE broadcast engine.
 *
 * ==========================================================================
 * DESIGN
 * ==========================================================================
 *
 * 1. A ScheduledExecutorService polls the DB for critical inventory every
 *    POLL_INTERVAL_SECONDS.
 *
 * 2. When a slot crosses into CRITICAL/EMPTY, an AlertEvent is generated.
 *    To avoid alert spam, each (hospitalId, bloodType, component) key is
 *    tracked in a ConcurrentHashMap. An alert fires only when:
 *      - Status transitions INTO critical (was non-critical last poll)
 *      - OR status transitions OUT of critical (recovery alert)
 *
 * 3. Alerts are broadcast to all connected SSE clients via their PrintWriter.
 *    SSE clients register/deregister via registerClient()/removeClient().
 *
 * 4. AlertService is also called directly from InventoryService after each
 *    successful decrement — for immediate push without waiting for next poll.
 *
 * SSE Format (per RFC 8895):
 *   id: {alertId}\n
 *   event: {alertType}\n
 *   data: {json}\n
 *   \n
 *
 * ==========================================================================
 * SSE CLIENT REGISTRY
 * ==========================================================================
 * Clients are stored as a ConcurrentHashMap<String, PrintWriter>:
 *   key = sessionId (unique per SSE connection)
 *   value = PrintWriter wrapping the response's OutputStream
 *
 * The PrintWriter's checkError() is used to detect broken connections.
 * Stale clients are removed automatically on next broadcast.
 */
public class AlertService {

    private static final Logger log = LoggerFactory.getLogger(AlertService.class);

    // Singleton
    private static final AlertService INSTANCE = new AlertService();
    public static AlertService getInstance() { return INSTANCE; }

    // ── Configuration ─────────────────────────────────────────────────────────
    private static final int POLL_INTERVAL_SECONDS = 30;       // Poll DB every 30s
    private static final int THREAD_POOL_CORE_SIZE = 2;        // Scheduler + cleanup thread

    // ── Internal State ────────────────────────────────────────────────────────
    // SSE client registry: sessionId → PrintWriter
    private final ConcurrentHashMap<String, PrintWriter> sseClients = new ConcurrentHashMap<>();

    // Track last-known critical status to detect transitions
    // Key: "hospitalId:bloodType:component", Value: true if was critical last poll
    private final ConcurrentHashMap<String, Boolean> lastCriticalState = new ConcurrentHashMap<>();

    // Monotonically increasing alert ID for SSE event ordering
    private final AtomicLong alertIdCounter = new AtomicLong(1);

    // In-memory alert history (last 200 alerts, for new clients to catch up)
    private final Deque<AlertEvent> recentAlerts = new ArrayDeque<>(200);

    private final ScheduledExecutorService scheduler;
    private final ExecutorService virtualExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final InventoryDAO inventoryDAO = new InventoryDAO();
    private final AlertDAO alertDAO = new AlertDAO();

    // ── Constructor & Lifecycle ───────────────────────────────────────────────
    private AlertService() {
        scheduler = Executors.newScheduledThreadPool(THREAD_POOL_CORE_SIZE, r -> {
            Thread t = new Thread(r, "raktshak-alert-scheduler");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Start the polling scheduler. Called by AppLifecycleListener on startup.
     */
    public void start() {
        // Initialize baseline state without flooding alerts on startup
        try {
            List<Inventory> initial = inventoryDAO.findCriticalStock();
            for (Inventory inv : initial) {
                lastCriticalState.put(inv.getHospitalId() + ":" + inv.getBloodType() + ":" + inv.getComponent(), true);
            }
            log.info("[AlertService] Baseline state initialized with {} slots without alert storm.", initial.size());
        } catch (Exception e) {
            log.warn("[AlertService] Could not pre-populate baseline state", e);
        }

        scheduler.scheduleAtFixedRate(
            this::pollAndBroadcast,
            POLL_INTERVAL_SECONDS,
            POLL_INTERVAL_SECONDS,
            TimeUnit.SECONDS
        );
        log.info("[AlertService] Started. Polling every {}s. SSE broadcast ready.", POLL_INTERVAL_SECONDS);
    }

    /**
     * Stop the scheduler. Called by AppLifecycleListener on undeploy.
     */
    public void stop() {
        scheduler.shutdownNow();
        virtualExecutor.shutdownNow();
        log.info("[AlertService] Stopped.");
    }

    // ── SSE Client Registration ───────────────────────────────────────────────

    /**
     * Register a new SSE client.
     * After registration, send at most 5 recent alerts to catch up without flooding.
     *
     * @param sessionId Unique ID for this SSE connection
     * @param writer    PrintWriter of the HTTP response OutputStream
     */
    public void registerClient(String sessionId, PrintWriter writer) {
        sseClients.put(sessionId, writer);
        log.info("[AlertService] SSE client registered: {} (total: {})", sessionId, sseClients.size());

        // Send at most 5 recent alerts so new clients see the latest critical updates without spam
        synchronized (recentAlerts) {
            int skip = Math.max(0, recentAlerts.size() - 5);
            recentAlerts.stream().skip(skip).forEach(alert -> sendToClient(writer, alert));
        }
        writer.flush();
    }

    /** Remove a disconnected SSE client. */
    public void removeClient(String sessionId) {
        sseClients.remove(sessionId);
        log.info("[AlertService] SSE client removed: {} (total: {})", sessionId, sseClients.size());
    }

    // ── Direct Alert Push ─────────────────────────────────────────────────────

    /**
     * Immediately broadcast an alert to all connected SSE clients,
     * then asynchronously persist it to the alert_log table.
     * Called by InventoryService after a decrement crossing a critical threshold,
     * and by the polling scheduler on state transitions.
     */
    public void pushAlert(AlertEvent alert) {
        alert.setAlertId(alertIdCounter.getAndIncrement());
        addToHistory(alert);
        broadcast(alert);
        log.info("[AlertService] Alert pushed: {} | {}", alert.getAlertType(), alert.getMessage());

        // Persist to DB on a virtual thread — non-blocking to the broadcast path
        virtualExecutor.submit(() -> alertDAO.insert(alert));
    }

    /** Create and push a stock-critical alert. */
    public void pushCriticalAlert(int hospitalId, String hospitalName,
                                   String bloodType, String component,
                                   int unitsAvailable, int threshold) {
        AlertEvent.AlertType type = unitsAvailable == 0
            ? AlertEvent.AlertType.STOCK_EMPTY
            : AlertEvent.AlertType.STOCK_CRITICAL;

        pushAlert(new AlertEvent(type, hospitalId, hospitalName, bloodType,
                                  component, unitsAvailable, threshold));
    }

    /** Returns the last N alerts for API polling fallback. */
    public List<AlertEvent> getRecentAlerts(int limit) {
        synchronized (recentAlerts) {
            return recentAlerts.stream()
                .skip(Math.max(0, recentAlerts.size() - limit))
                .toList();
        }
    }

    /** Returns count of currently connected SSE clients. */
    public int getConnectedClientCount() { return sseClients.size(); }

    // ── Scheduler: Poll & Broadcast ───────────────────────────────────────────

    /**
     * Core polling method — runs every POLL_INTERVAL_SECONDS.
     * Queries DB for critical inventory, detects state transitions,
     * and broadcasts new alerts.
     */
    private void pollAndBroadcast() {
        try {
            List<Inventory> criticalSlots = inventoryDAO.findCriticalStock();
            Set<String> currentlyCritical = new HashSet<>();

            for (Inventory inv : criticalSlots) {
                String key = inv.getHospitalId() + ":" + inv.getBloodType() + ":" + inv.getComponent();
                currentlyCritical.add(key);

                boolean wasCritical = lastCriticalState.getOrDefault(key, false);
                if (!wasCritical) {
                    // Transition: non-critical → critical
                    int threshold = switch (inv.getComponent()) {
                        case PLT -> 3;
                        case FFP -> 8;
                        default  -> 5;
                    };
                    AlertEvent alert = new AlertEvent(
                        inv.getUnitsAvailable() == 0
                            ? AlertEvent.AlertType.STOCK_EMPTY
                            : AlertEvent.AlertType.STOCK_CRITICAL,
                        inv.getHospitalId(),
                        inv.getHospitalName() != null ? inv.getHospitalName() : "Hospital #" + inv.getHospitalId(),
                        inv.getBloodType(),
                        inv.getComponent().name(),
                        inv.getUnitsAvailable(),
                        threshold
                    );
                    pushAlert(alert);
                }
                lastCriticalState.put(key, true);
            }

            // Detect recovery transitions (was critical, now isn't)
            for (Map.Entry<String, Boolean> entry : lastCriticalState.entrySet()) {
                if (entry.getValue() && !currentlyCritical.contains(entry.getKey())) {
                    String[] parts = entry.getKey().split(":");
                    if (parts.length == 3) {
                        try {
                            int hid = Integer.parseInt(parts[0]);
                            pushAlert(new AlertEvent(
                                AlertEvent.AlertType.STOCK_RECOVERED,
                                hid, "Hospital #" + hid, parts[1], parts[2], -1, -1
                            ));
                        } catch (NumberFormatException ignored) {}
                    }
                    lastCriticalState.put(entry.getKey(), false);
                }
            }

        } catch (SQLException e) {
            log.error("[AlertService] Error polling inventory for alerts", e);
        }
    }

    // ── SSE Broadcast Helpers ─────────────────────────────────────────────────

    private void broadcast(AlertEvent alert) {
        if (sseClients.isEmpty()) return;

        List<String> staleClients = new ArrayList<>();
        for (Map.Entry<String, PrintWriter> entry : sseClients.entrySet()) {
            boolean ok = sendToClient(entry.getValue(), alert);
            if (!ok) staleClients.add(entry.getKey());
        }
        // Remove broken connections
        staleClients.forEach(id -> {
            sseClients.remove(id);
            log.info("[AlertService] Removed stale SSE client: {}", id);
        });
    }

    /**
     * Writes a single SSE event to a client writer.
     * SSE format (RFC 8895):
     *   id: {n}\n
     *   event: {type}\n
     *   data: {json}\n
     *   \n
     *
     * @return false if the client connection is broken
     */
    private boolean sendToClient(PrintWriter writer, AlertEvent alert) {
        try {
            String json = JsonUtil.toJson(alert);
            writer.write("id: " + alert.getAlertId() + "\n");
            writer.write("event: " + alert.getAlertType().name() + "\n");
            writer.write("data: " + json + "\n");
            writer.write("\n");  // Empty line terminates the event
            writer.flush();
            return !writer.checkError();
        } catch (IOException e) {
            return false;
        }
    }

    private void addToHistory(AlertEvent alert) {
        synchronized (recentAlerts) {
            if (recentAlerts.size() >= 200) recentAlerts.pollFirst();
            recentAlerts.addLast(alert);
        }
    }
}
