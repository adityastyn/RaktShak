package com.raktshak.dao;

import com.raktshak.config.DatabaseConfig;
import com.raktshak.model.AlertEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

/**
 * AlertDAO — Persists and retrieves AlertEvents from the alert_log table.
 *
 * All writes are called asynchronously (virtual thread) from AlertService,
 * so they never block the SSE broadcast path.
 *
 * This gives the system durable alert history that survives restarts,
 * and allows new SSE clients to load recent alerts from DB instead of
 * relying solely on the in-memory Deque.
 */
public class AlertDAO {

    private static final Logger log = LoggerFactory.getLogger(AlertDAO.class);

    private static final String SQL_INSERT =
        "INSERT INTO alert_log " +
        "(alert_type, hospital_id, hospital_name, blood_type, component, " +
        " units_available, threshold, message, triggered_at) " +
        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String SQL_RECENT_BY_HOSPITAL =
        "SELECT id, alert_type, hospital_id, hospital_name, blood_type, component, " +
        "       units_available, threshold, message, is_acknowledged, triggered_at " +
        "FROM alert_log " +
        "WHERE hospital_id = ? " +
        "ORDER BY triggered_at DESC " +
        "LIMIT ?";

    private static final String SQL_RECENT_ALL =
        "SELECT id, alert_type, hospital_id, hospital_name, blood_type, component, " +
        "       units_available, threshold, message, is_acknowledged, triggered_at " +
        "FROM alert_log " +
        "ORDER BY triggered_at DESC " +
        "LIMIT ?";

    private static final String SQL_UNACKNOWLEDGED =
        "SELECT id, alert_type, hospital_id, hospital_name, blood_type, component, " +
        "       units_available, threshold, message, is_acknowledged, triggered_at " +
        "FROM alert_log " +
        "WHERE hospital_id = ? AND is_acknowledged = 0 " +
        "ORDER BY triggered_at DESC";

    private static final String SQL_ACKNOWLEDGE =
        "UPDATE alert_log " +
        "SET is_acknowledged = 1, acknowledged_at = NOW() " +
        "WHERE id = ? AND hospital_id = ? AND is_acknowledged = 0";

    // ── Write ─────────────────────────────────────────────────────────────────

    /**
     * Persists an alert event to the DB.
     * Called from AlertService on a virtual thread — non-blocking to the broadcast path.
     *
     * @param alert The AlertEvent to persist
     * @return The generated alert_log row ID, or -1 on failure
     */
    public long insert(AlertEvent alert) {
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_INSERT, Statement.RETURN_GENERATED_KEYS)) {

            ps.setString(1, alert.getAlertType().name());
            ps.setInt   (2, alert.getHospitalId());
            ps.setString(3, alert.getHospitalName() != null ? alert.getHospitalName() : "Unknown");
            ps.setString(4, alert.getBloodType());
            ps.setString(5, alert.getComponent() != null ? alert.getComponent() : "");

            if (alert.getUnitsAvailable() >= 0) {
                ps.setInt(6, alert.getUnitsAvailable());
            } else {
                ps.setNull(6, Types.SMALLINT);
            }

            if (alert.getThreshold() >= 0) {
                ps.setInt(7, alert.getThreshold());
            } else {
                ps.setNull(7, Types.SMALLINT);
            }

            ps.setString(8, alert.getMessage());
            ps.setTimestamp(9, alert.getTriggeredAt() != null
                ? Timestamp.valueOf(alert.getTriggeredAt())
                : new Timestamp(System.currentTimeMillis()));

            ps.executeUpdate();

            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) return keys.getLong(1);
            }

        } catch (SQLException e) {
            log.error("[AlertDAO] Failed to persist alert: type={}, hospital={}, type={}/{}",
                alert.getAlertType(), alert.getHospitalId(), alert.getBloodType(), alert.getComponent(), e);
        }
        return -1L;
    }

    // ── Read ──────────────────────────────────────────────────────────────────

    /**
     * Returns the N most recent alerts for a specific hospital.
     * Used by the dashboard to populate the notification feed.
     */
    public List<AlertEvent> findRecentByHospital(int hospitalId, int limit) {
        List<AlertEvent> result = new ArrayList<>();
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_RECENT_BY_HOSPITAL)) {
            ps.setInt(1, hospitalId);
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(mapRow(rs));
            }
        } catch (SQLException e) {
            log.error("[AlertDAO] Failed to fetch recent alerts for hospital {}", hospitalId, e);
        }
        return result;
    }

    /**
     * Returns the N most recent alerts across all hospitals.
     * Used for the global admin view.
     */
    public List<AlertEvent> findRecentAll(int limit) {
        List<AlertEvent> result = new ArrayList<>();
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_RECENT_ALL)) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(mapRow(rs));
            }
        } catch (SQLException e) {
            log.error("[AlertDAO] Failed to fetch recent alerts (all)", e);
        }
        return result;
    }

    /**
     * Returns all unacknowledged alerts for a hospital.
     * Used to show the badge count on the dashboard notification icon.
     */
    public List<AlertEvent> findUnacknowledged(int hospitalId) {
        List<AlertEvent> result = new ArrayList<>();
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_UNACKNOWLEDGED)) {
            ps.setInt(1, hospitalId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(mapRow(rs));
            }
        } catch (SQLException e) {
            log.error("[AlertDAO] Failed to fetch unacknowledged alerts for hospital {}", hospitalId, e);
        }
        return result;
    }

    /**
     * Marks an alert as acknowledged by the hospital user.
     * A hospital can only acknowledge its own alerts.
     *
     * @return true if acknowledgement succeeded
     */
    public boolean acknowledge(long alertId, int hospitalId) {
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_ACKNOWLEDGE)) {
            ps.setLong(1, alertId);
            ps.setInt (2, hospitalId);
            return ps.executeUpdate() > 0;
        } catch (SQLException e) {
            log.error("[AlertDAO] Failed to acknowledge alert {} for hospital {}", alertId, hospitalId, e);
            return false;
        }
    }

    // ── Row Mapper ─────────────────────────────────────────────────────────────
    private AlertEvent mapRow(ResultSet rs) throws SQLException {
        AlertEvent a = new AlertEvent();
        a.setAlertId(rs.getLong("id"));
        a.setAlertType(AlertEvent.AlertType.valueOf(rs.getString("alert_type")));
        a.setHospitalId(rs.getInt("hospital_id"));
        a.setHospitalName(rs.getString("hospital_name"));
        a.setBloodType(rs.getString("blood_type"));
        a.setComponent(rs.getString("component"));
        int units = rs.getInt("units_available");
        a.setUnitsAvailable(rs.wasNull() ? -1 : units);
        int thresh = rs.getInt("threshold");
        a.setThreshold(rs.wasNull() ? -1 : thresh);
        a.setMessage(rs.getString("message"));
        Timestamp ts = rs.getTimestamp("triggered_at");
        if (ts != null) a.setTriggeredAt(ts.toLocalDateTime());
        return a;
    }
}
