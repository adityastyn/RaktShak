package com.raktshak.servlet;

import com.raktshak.service.AlertService;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.*;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * SSEServlet — Server-Sent Events endpoint for real-time push notifications.
 *
 * Routes (both handled by this servlet):
 *   GET /sse/alerts     → Subscribes to all alert events (STOCK_CRITICAL, MATCH_FOUND, etc.)
 *   GET /sse/inventory  → Subscribes to inventory state updates (polled from AlertService)
 *
 * SSE Protocol:
 *   - Response Content-Type: text/event-stream
 *   - Keep-alive: sends ": ping\n\n" comment every 20s to prevent proxy timeout
 *   - Reconnection: JS EventSource reconnects automatically on disconnect
 *   - event IDs are sent so clients can resume from last-seen event on reconnect
 *
 * Async:
 *   - This servlet is declared async-supported in web.xml
 *   - Uses AsyncContext to keep the response stream open without blocking a thread
 *   - Client is registered in AlertService's registry
 *   - When the client disconnects (AsyncListener.onComplete/onError), it is removed
 *
 * Auth:
 *   - BasicAuthFilter already ran — hospitalId is in request attribute
 */
public class SSEServlet extends HttpServlet {

    private static final Logger log = LoggerFactory.getLogger(SSEServlet.class);
    private static final long   KEEP_ALIVE_INTERVAL_MS = 20_000L; // 20s

    // Java 21 Virtual Threads for long-lived Server-Sent Event (SSE) connections
    private static final ExecutorService virtualExecutor = Executors.newVirtualThreadPerTaskExecutor();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws IOException, ServletException {

        // ── Set SSE response headers ──────────────────────────────────────────
        resp.setContentType("text/event-stream");
        resp.setCharacterEncoding("UTF-8");
        resp.setHeader("Cache-Control",  "no-cache");
        resp.setHeader("Connection",     "keep-alive");
        resp.setHeader("X-Accel-Buffering", "no"); // Disable nginx buffering

        int hospitalId = (int) req.getAttribute("hospitalId");
        String sessionId = "sse-" + hospitalId + "-" + UUID.randomUUID().toString().substring(0, 8);

        PrintWriter writer = resp.getWriter();

        // ── Register with AlertService ────────────────────────────────────────
        AlertService.getInstance().registerClient(sessionId, writer);

        // ── Start async context ───────────────────────────────────────────────
        AsyncContext asyncCtx = req.startAsync();
        asyncCtx.setTimeout(0); // No timeout — keep alive indefinitely

        // ── Send initial connected event ──────────────────────────────────────
        writer.write("event: CONNECTED\n");
        writer.write("data: {\"sessionId\":\"" + sessionId + "\",\"hospitalId\":" + hospitalId + "}\n\n");
        writer.flush();

        // ── Add lifecycle listener ────────────────────────────────────────────
        asyncCtx.addListener(new AsyncListener() {
            @Override
            public void onComplete(AsyncEvent event) {
                AlertService.getInstance().removeClient(sessionId);
                log.info("[SSEServlet] Client disconnected (onComplete): {}", sessionId);
            }

            @Override
            public void onTimeout(AsyncEvent event) {
                AlertService.getInstance().removeClient(sessionId);
                log.info("[SSEServlet] Client timed out: {}", sessionId);
                asyncCtx.complete();
            }

            @Override
            public void onError(AsyncEvent event) {
                AlertService.getInstance().removeClient(sessionId);
                log.info("[SSEServlet] Client error: {}", sessionId);
                asyncCtx.complete();
            }

            @Override
            public void onStartAsync(AsyncEvent event) {}
        });

        // ── Keep-alive ping task (Java 21 Virtual Thread) ───────────────────
        // Sends an SSE comment every 20s to keep the connection alive through
        // proxies and load balancers that close idle connections.
        virtualExecutor.submit(() -> {
            try {
                while (!writer.checkError()) {
                    Thread.sleep(KEEP_ALIVE_INTERVAL_MS);
                    writer.write(": ping\n\n"); // SSE comment — clients ignore it
                    writer.flush();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            // Connection dropped — trigger async completion
            try {
                asyncCtx.complete();
            } catch (IllegalStateException ignored) {}
        });

        log.info("[SSEServlet] SSE connection established: {} (hospitalId={})", sessionId, hospitalId);
    }
}
