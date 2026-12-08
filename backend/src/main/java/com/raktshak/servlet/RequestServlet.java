package com.raktshak.servlet;

import com.raktshak.config.DatabaseConfig;
import com.raktshak.model.BloodRequest;
import com.raktshak.service.AlertService;
import com.raktshak.model.AlertEvent;
import com.raktshak.util.JsonUtil;
import jakarta.servlet.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.sql.*;
import java.util.*;

/**
 * RequestServlet — Blood request lifecycle management.
 *
 * Routes:
 *   GET  /api/requests              → All active requests for the authenticated hospital
 *   GET  /api/requests/all          → All active requests across all hospitals (dashboard)
 *   POST /api/requests              → Create a new blood request
 *   PUT  /api/requests/{id}/status  → Update status (FULFILLED, CANCELLED)
 *   GET  /api/requests/{id}         → Single request details
 *
 * When a CRITICAL or URGENT request is created, AlertService immediately
 * pushes a REQUEST_CREATED event to all connected SSE clients so other
 * hospitals can see live demand across the network.
 */
public class RequestServlet extends HttpServlet {

    private static final Logger log = LoggerFactory.getLogger(RequestServlet.class);

    // ── SQL ──────────────────────────────────────────────────────────────────
    private static final String SQL_FIND_ACTIVE_FOR_HOSPITAL =
        "SELECT r.request_id, r.hospital_id, h.name AS hospital_name, " +
        "       r.blood_type, r.component, r.units_needed, r.urgency_level, " +
        "       r.status, r.radius_km, r.notes, r.created_at, r.updated_at, " +
        "       TIMESTAMPDIFF(MINUTE, r.created_at, NOW()) AS age_minutes " +
        "FROM blood_requests r " +
        "INNER JOIN hospitals h ON h.id = r.hospital_id " +
        "WHERE r.hospital_id = ? AND r.status IN ('PENDING','MATCHING') " +
        "ORDER BY FIELD(r.urgency_level,'CRITICAL','URGENT','ROUTINE'), r.created_at ASC";

    private static final String SQL_FIND_ALL_ACTIVE =
        "SELECT r.request_id, r.hospital_id, h.name AS hospital_name, " +
        "       r.blood_type, r.component, r.units_needed, r.urgency_level, " +
        "       r.status, r.radius_km, r.notes, r.created_at, r.updated_at, " +
        "       TIMESTAMPDIFF(MINUTE, r.created_at, NOW()) AS age_minutes " +
        "FROM blood_requests r " +
        "INNER JOIN hospitals h ON h.id = r.hospital_id " +
        "WHERE r.status IN ('PENDING','MATCHING') " +
        "ORDER BY FIELD(r.urgency_level,'CRITICAL','URGENT','ROUTINE'), r.created_at ASC " +
        "LIMIT 200";

    private static final String SQL_FIND_BY_ID =
        "SELECT r.request_id, r.hospital_id, h.name AS hospital_name, " +
        "       r.blood_type, r.component, r.units_needed, r.urgency_level, " +
        "       r.status, r.radius_km, r.notes, r.created_at, r.updated_at, " +
        "       TIMESTAMPDIFF(MINUTE, r.created_at, NOW()) AS age_minutes " +
        "FROM blood_requests r " +
        "INNER JOIN hospitals h ON h.id = r.hospital_id " +
        "WHERE r.request_id = ? LIMIT 1";

    private static final String SQL_INSERT =
        "INSERT INTO blood_requests " +
        "(hospital_id, blood_type, component, units_needed, urgency_level, status, radius_km, notes) " +
        "VALUES (?, ?, ?, ?, ?, 'PENDING', ?, ?)";

    private static final String SQL_UPDATE_STATUS =
        "UPDATE blood_requests " +
        "SET status = ?, updated_at = NOW(), " +
        "    fulfilled_at = CASE WHEN ? = 'FULFILLED' THEN NOW() ELSE NULL END " +
        "WHERE request_id = ? AND hospital_id = ?";

    // ── GET ───────────────────────────────────────────────────────────────────
    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        int hospitalId = (int) req.getAttribute("hospitalId");
        String pathInfo = req.getPathInfo(); // null | "/all" | "/{id}"

        try (Connection conn = DatabaseConfig.getConnection()) {
            if (pathInfo == null || pathInfo.equals("/")) {
                // GET /api/requests → my hospital's active requests
                JsonUtil.writeSuccess(resp, fetchRequests(conn, SQL_FIND_ACTIVE_FOR_HOSPITAL, hospitalId));

            } else if ("/all".equals(pathInfo)) {
                // GET /api/requests/all → all active across network (dashboard)
                JsonUtil.writeSuccess(resp, fetchAllRequests(conn));

            } else {
                // GET /api/requests/{id}
                try {
                    long requestId = Long.parseLong(pathInfo.substring(1));
                    BloodRequest r = fetchById(conn, requestId);
                    if (r == null) JsonUtil.writeError(resp, 404, "Request " + requestId + " not found");
                    else           JsonUtil.writeSuccess(resp, r);
                } catch (NumberFormatException e) {
                    JsonUtil.writeError(resp, 400, "Invalid request ID: " + pathInfo.substring(1));
                }
            }
        } catch (SQLException e) {
            log.error("[RequestServlet] DB error on GET", e);
            JsonUtil.writeError(resp, 500, "Database error: " + e.getMessage());
        }
    }

    // ── POST ─────────────────────────────────────────────────────────────────
    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        int hospitalId = (int) req.getAttribute("hospitalId");
        String username = (String) req.getAttribute("hospitalUsername");

        Map<?, ?> body;
        try {
            body = JsonUtil.fromJson(req.getReader().lines().reduce("", String::concat), Map.class);
        } catch (Exception e) {
            JsonUtil.writeError(resp, 400, "Invalid JSON body");
            return;
        }

        // Validate required fields
        String bloodType   = (String) body.get("bloodType");
        String component   = (String) body.get("component");
        String urgencyStr  = body.get("urgency") != null ? body.get("urgency").toString() : "ROUTINE";
        Object unitsObj    = body.get("units");
        double radiusKm    = body.containsKey("radiusKm") ? ((Number)body.get("radiusKm")).doubleValue() : 10.0;
        String notes       = body.get("notes") != null ? body.get("notes").toString() : null;

        if (bloodType == null || component == null || unitsObj == null) {
            JsonUtil.writeError(resp, 422, "Required fields: bloodType, component, units");
            return;
        }

        // Validate enums
        BloodRequest.UrgencyLevel urgency;
        try { urgency = BloodRequest.UrgencyLevel.valueOf(urgencyStr.toUpperCase()); }
        catch (IllegalArgumentException e) {
            JsonUtil.writeError(resp, 400, "Invalid urgency: " + urgencyStr + ". Valid: CRITICAL, URGENT, ROUTINE");
            return;
        }

        int units;
        try { units = ((Number) unitsObj).intValue(); }
        catch (Exception e) { JsonUtil.writeError(resp, 400, "units must be a number"); return; }

        if (units <= 0) { JsonUtil.writeError(resp, 400, "units must be > 0"); return; }

        // Insert the request
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_INSERT, Statement.RETURN_GENERATED_KEYS)) {

            ps.setInt   (1, hospitalId);
            ps.setString(2, bloodType);
            ps.setString(3, component);
            ps.setInt   (4, units);
            ps.setString(5, urgency.name());
            ps.setDouble(6, radiusKm);
            ps.setString(7, notes);
            ps.executeUpdate();

            long requestId;
            try (ResultSet keys = ps.getGeneratedKeys()) {
                requestId = keys.next() ? keys.getLong(1) : -1;
            }

            // Push SSE alert for CRITICAL and URGENT requests immediately
            if (urgency == BloodRequest.UrgencyLevel.CRITICAL ||
                urgency == BloodRequest.UrgencyLevel.URGENT) {
                AlertEvent alert = new AlertEvent(
                    AlertEvent.AlertType.REQUEST_CREATED,
                    hospitalId, "Hospital #" + hospitalId,
                    bloodType, component, units, 0
                );
                alert.setMessage(String.format("[%s REQUEST] %s needs %d unit(s) of %s %s urgently",
                    urgency.name(), username, units, bloodType, component));
                AlertService.getInstance().pushAlert(alert);
            }

            log.info("[RequestServlet] Request created: id={}, hospital={}, {}/{}, {}u, urgency={}",
                     requestId, hospitalId, bloodType, component, units, urgency);

            JsonUtil.writeJson(resp, 201, Map.of(
                "success",   true,
                "requestId", requestId,
                "status",    "PENDING",
                "message",   "Blood request created successfully"
            ));

        } catch (SQLException e) {
            log.error("[RequestServlet] DB error on POST", e);
            JsonUtil.writeError(resp, 500, "Failed to create request: " + e.getMessage());
        }
    }

    // ── PUT ──────────────────────────────────────────────────────────────────
    @Override
    protected void doPut(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        int hospitalId = (int) req.getAttribute("hospitalId");
        String pathInfo = req.getPathInfo(); // "/{id}/status"

        if (pathInfo == null || !pathInfo.endsWith("/status")) {
            JsonUtil.writeError(resp, 400, "PUT path must be /api/requests/{id}/status");
            return;
        }

        // Extract request ID from path: "/{id}/status"
        String[] segments = pathInfo.split("/");
        if (segments.length < 3) { JsonUtil.writeError(resp, 400, "Invalid path"); return; }
        long requestId;
        try { requestId = Long.parseLong(segments[1]); }
        catch (NumberFormatException e) { JsonUtil.writeError(resp, 400, "Invalid request ID"); return; }

        Map<?, ?> body;
        try { body = JsonUtil.fromJson(req.getReader().lines().reduce("", String::concat), Map.class); }
        catch (Exception e) { JsonUtil.writeError(resp, 400, "Invalid JSON body"); return; }

        String newStatusStr = (String) body.get("status");
        if (newStatusStr == null) { JsonUtil.writeError(resp, 422, "Required field: status"); return; }

        BloodRequest.Status newStatus;
        try { newStatus = BloodRequest.Status.valueOf(newStatusStr.toUpperCase()); }
        catch (IllegalArgumentException e) {
            JsonUtil.writeError(resp, 400, "Invalid status. Valid: PENDING, MATCHING, FULFILLED, CANCELLED, EXPIRED");
            return;
        }

        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_UPDATE_STATUS)) {
            ps.setString(1, newStatus.name());
            ps.setString(2, newStatus.name()); // for the CASE expression
            ps.setLong  (3, requestId);
            ps.setInt   (4, hospitalId);       // hospital can only update its own requests
            int rows = ps.executeUpdate();

            if (rows == 0) {
                JsonUtil.writeError(resp, 404, "Request " + requestId + " not found or not owned by this hospital");
            } else {
                JsonUtil.writeSuccess(resp, Map.of(
                    "requestId", requestId,
                    "newStatus", newStatus.name(),
                    "message",   "Status updated"
                ));
            }
        } catch (SQLException e) {
            log.error("[RequestServlet] DB error on PUT", e);
            JsonUtil.writeError(resp, 500, "Failed to update status: " + e.getMessage());
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────────
    private List<BloodRequest> fetchRequests(Connection conn, String sql, int hospitalId) throws SQLException {
        List<BloodRequest> result = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, hospitalId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(mapRow(rs));
            }
        }
        return result;
    }

    private List<BloodRequest> fetchAllRequests(Connection conn) throws SQLException {
        List<BloodRequest> result = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(SQL_FIND_ALL_ACTIVE);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) result.add(mapRow(rs));
        }
        return result;
    }

    private BloodRequest fetchById(Connection conn, long requestId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(SQL_FIND_BY_ID)) {
            ps.setLong(1, requestId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapRow(rs) : null;
            }
        }
    }

    private BloodRequest mapRow(ResultSet rs) throws SQLException {
        BloodRequest r = new BloodRequest();
        r.setRequestId(rs.getLong("request_id"));
        r.setHospitalId(rs.getInt("hospital_id"));
        r.setHospitalName(rs.getString("hospital_name"));
        r.setBloodType(rs.getString("blood_type"));
        r.setComponent(rs.getString("component"));
        r.setUnitsNeeded(rs.getInt("units_needed"));
        r.setUrgencyLevel(BloodRequest.UrgencyLevel.valueOf(rs.getString("urgency_level")));
        r.setStatus(BloodRequest.Status.valueOf(rs.getString("status")));
        r.setRadiusKm(rs.getDouble("radius_km"));
        r.setNotes(rs.getString("notes"));
        r.setAgeMinutes(rs.getLong("age_minutes"));
        Timestamp ca = rs.getTimestamp("created_at");
        if (ca != null) r.setCreatedAt(ca.toLocalDateTime());
        Timestamp ua = rs.getTimestamp("updated_at");
        if (ua != null) r.setUpdatedAt(ua.toLocalDateTime());
        return r;
    }
}
