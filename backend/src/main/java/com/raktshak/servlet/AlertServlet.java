package com.raktshak.servlet;

import com.raktshak.dao.AlertDAO;
import com.raktshak.model.AlertEvent;
import com.raktshak.service.AlertService;
import com.raktshak.util.JsonUtil;
import jakarta.servlet.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * AlertServlet — REST endpoints for alert history and acknowledgement.
 *
 * Routes:
 *   GET  /api/alerts                → Recent alerts for authenticated hospital (from DB)
 *   GET  /api/alerts/all            → All recent alerts across network (from DB, last 100)
 *   GET  /api/alerts/unread         → Unacknowledged alerts for this hospital
 *   GET  /api/alerts/live           → Recent alerts from in-memory ring buffer (fast)
 *   PUT  /api/alerts/{id}/ack       → Acknowledge a specific alert
 *   GET  /api/alerts/sse-stats      → SSE connection statistics
 */
public class AlertServlet extends HttpServlet {

    private static final Logger log = LoggerFactory.getLogger(AlertServlet.class);
    private final AlertDAO alertDAO = new AlertDAO();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        int hospitalId = (int) req.getAttribute("hospitalId");
        String pathInfo = req.getPathInfo(); // null | "/all" | "/unread" | "/live" | "/sse-stats" | "/{id}/ack"

        try {
            if (pathInfo == null || pathInfo.equals("/")) {
                // GET /api/alerts → this hospital's last 50 alerts from DB
                int limit = parseIntParam(req, "limit", 50);
                List<AlertEvent> alerts = alertDAO.findRecentByHospital(hospitalId, limit);
                JsonUtil.writeSuccess(resp, alerts);

            } else if ("/all".equals(pathInfo)) {
                // GET /api/alerts/all → last 100 alerts across all hospitals
                int limit = parseIntParam(req, "limit", 100);
                List<AlertEvent> alerts = alertDAO.findRecentAll(limit);
                JsonUtil.writeSuccess(resp, alerts);

            } else if ("/unread".equals(pathInfo)) {
                // GET /api/alerts/unread → unacknowledged alerts + badge count
                List<AlertEvent> unread = alertDAO.findUnacknowledged(hospitalId);
                JsonUtil.writeSuccess(resp, Map.of(
                    "unreadCount", unread.size(),
                    "alerts",      unread
                ));

            } else if ("/live".equals(pathInfo)) {
                // GET /api/alerts/live → from in-memory ring buffer (zero DB hit)
                // Used by the dashboard on initial load before SSE connects
                int limit = parseIntParam(req, "limit", 30);
                List<AlertEvent> live = AlertService.getInstance().getRecentAlerts(limit);
                JsonUtil.writeSuccess(resp, live);

            } else if ("/sse-stats".equals(pathInfo)) {
                // GET /api/alerts/sse-stats → live SSE connection count (monitoring)
                int connected = AlertService.getInstance().getConnectedClientCount();
                JsonUtil.writeSuccess(resp, Map.of(
                    "connectedClients", connected,
                    "message", connected + " hospital dashboard(s) connected via SSE"
                ));

            } else {
                JsonUtil.writeError(resp, 404, "Unknown alert endpoint: " + pathInfo);
            }

        } catch (Exception e) {
            log.error("[AlertServlet] Error on GET", e);
            JsonUtil.writeError(resp, 500, "Error fetching alerts: " + e.getMessage());
        }
    }

    @Override
    protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        int hospitalId = (int) req.getAttribute("hospitalId");
        String pathInfo = req.getPathInfo(); // "/{id}/ack"

        if (pathInfo == null || !pathInfo.endsWith("/ack")) {
            JsonUtil.writeError(resp, 400, "PUT path must be /api/alerts/{id}/ack");
            return;
        }

        String[] segments = pathInfo.split("/");
        if (segments.length < 3) { JsonUtil.writeError(resp, 400, "Invalid path"); return; }

        long alertId;
        try { alertId = Long.parseLong(segments[1]); }
        catch (NumberFormatException e) { JsonUtil.writeError(resp, 400, "Invalid alert ID"); return; }

        boolean acked = alertDAO.acknowledge(alertId, hospitalId);
        if (acked) {
            JsonUtil.writeSuccess(resp, Map.of("alertId", alertId, "acknowledged", true));
        } else {
            JsonUtil.writeError(resp, 404, "Alert " + alertId + " not found, already acknowledged, or not owned by this hospital");
        }
    }

    private int parseIntParam(HttpServletRequest req, String param, int defaultVal) {
        String raw = req.getParameter(param);
        if (raw == null) return defaultVal;
        try { return Math.min(500, Math.max(1, Integer.parseInt(raw))); }
        catch (NumberFormatException e) { return defaultVal; }
    }
}
