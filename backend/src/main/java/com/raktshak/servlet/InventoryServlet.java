package com.raktshak.servlet;

import com.raktshak.model.AlertEvent;
import com.raktshak.model.Inventory;
import com.raktshak.service.AlertService;
import com.raktshak.service.InventoryService;
import com.raktshak.util.JsonUtil;
import jakarta.servlet.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * InventoryServlet — REST endpoints for blood inventory.
 *
 * Routes:
 *   GET  /api/inventory               → All inventory (dashboard)
 *   GET  /api/inventory/{hospitalId}  → Hospital's 32 inventory rows
 *   PUT  /api/inventory/claim         → Decrement stock (claim units)
 *   GET  /api/inventory/critical      → All critical-stock slots
 *
 * After a successful claim, immediately push an SSE alert if the
 * new stock level crossed into critical territory.
 */
public class InventoryServlet extends HttpServlet {

    private static final Logger log = LoggerFactory.getLogger(InventoryServlet.class);
    private final InventoryService inventoryService = new InventoryService();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String pathInfo = req.getPathInfo();
        int requestingHospitalId = (int) req.getAttribute("hospitalId");

        try {
            if (pathInfo == null || pathInfo.equals("/")) {
                // GET /api/inventory → full dashboard data
                List<Inventory> all = inventoryService.getAllInventory();
                JsonUtil.writeSuccess(resp, all);

            } else if (pathInfo.equals("/critical")) {
                // GET /api/inventory/critical → critical stock slots
                List<Inventory> critical = inventoryService.getCriticalStock();
                JsonUtil.writeSuccess(resp, critical);

            } else {
                // GET /api/inventory/{hospitalId}
                String idStr = pathInfo.substring(1);
                try {
                    int hospitalId = Integer.parseInt(idStr);
                    List<Inventory> inv = inventoryService.getHospitalInventory(hospitalId);
                    JsonUtil.writeSuccess(resp, inv);
                } catch (NumberFormatException e) {
                    JsonUtil.writeError(resp, 400, "Invalid hospital ID: " + idStr);
                }
            }
        } catch (SQLException e) {
            log.error("[InventoryServlet] DB error on GET", e);
            JsonUtil.writeError(resp, 500, "Database error: " + e.getMessage());
        }
    }

    @Override
    protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String pathInfo = req.getPathInfo();
        int requestingHospitalId = (int) req.getAttribute("hospitalId");

        if (!"/claim".equals(pathInfo)) {
            JsonUtil.writeError(resp, 404, "Unknown inventory endpoint: " + pathInfo);
            return;
        }

        // Parse request body
        Map<?, ?> body;
        try {
            body = JsonUtil.fromJson(req.getReader().lines()
                .reduce("", String::concat), Map.class);
        } catch (Exception e) {
            JsonUtil.writeError(resp, 400, "Invalid JSON body");
            return;
        }

        // Validate required fields
        String bloodType = (String) body.get("bloodType");
        String component = (String) body.get("component");
        String urgency   = body.get("urgency") != null ? body.get("urgency").toString() : "ROUTINE";
        Object unitsObj  = body.get("units");

        if (bloodType == null || component == null || unitsObj == null) {
            JsonUtil.writeError(resp, 422, "Required fields: bloodType, component, units");
            return;
        }

        int units;
        try { units = ((Number) unitsObj).intValue(); }
        catch (Exception e) {
            JsonUtil.writeError(resp, 400, "units must be a positive integer");
            return;
        }

        if (units <= 0) {
            JsonUtil.writeError(resp, 400, "units must be > 0");
            return;
        }

        // A hospital can only claim from its own inventory
        // (unless we implement cross-hospital transfers — future feature)
        InventoryService.DecrementResult result =
            inventoryService.claimUnits(requestingHospitalId, bloodType, component, units, urgency);

        switch (result.status()) {
            case SUCCESS -> {
                // Check if new stock level is critical and push SSE alert
                checkAndPushAlertAfterClaim(requestingHospitalId, bloodType, component,
                                             result.unitsRemaining());
                JsonUtil.writeSuccess(resp, Map.of(
                    "hospitalId",      requestingHospitalId,
                    "bloodType",       bloodType,
                    "component",       component,
                    "unitsClaimed",    units,
                    "unitsRemaining",  result.unitsRemaining(),
                    "message",         result.message()
                ));
            }
            case INSUFFICIENT_STOCK ->
                JsonUtil.writeError(resp, 409, result.message());
            case NOT_FOUND ->
                JsonUtil.writeError(resp, 404, result.message());
            case CONCURRENT_CONFLICT ->
                JsonUtil.writeError(resp, 503, "Inventory temporarily locked — please retry");
            default ->
                JsonUtil.writeError(resp, 500, "Inventory update failed: " + result.message());
        }
    }

    /** Push SSE alert if units dropped below critical threshold after a claim. */
    private void checkAndPushAlertAfterClaim(int hospitalId, String bloodType,
                                              String component, int remaining) {
        boolean isCritical = switch (component) {
            case "PLT"  -> remaining < 3;
            case "FFP"  -> remaining < 8;
            default     -> remaining < 5;
        };

        if (isCritical) {
            int threshold = switch (component) {
                case "PLT"  -> 3;
                case "FFP"  -> 8;
                default     -> 5;
            };
            AlertService.getInstance().pushCriticalAlert(
                hospitalId, "Hospital #" + hospitalId,
                bloodType, component, remaining, threshold
            );
        }
    }
}
