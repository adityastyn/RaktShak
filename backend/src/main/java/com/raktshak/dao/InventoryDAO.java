package com.raktshak.dao;

import com.raktshak.config.DatabaseConfig;
import com.raktshak.model.Inventory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * InventoryDAO — JDBC data access for the inventory table.
 *
 * Concurrency safety:
 *   - findForUpdate()  → SELECT ... FOR UPDATE (pessimistic lock)
 *   - updateWithCAS()  → UPDATE WHERE version=? (optimistic CAS)
 * Both patterns are used by InventoryService depending on urgency.
 */
public class InventoryDAO {

    private static final Logger log = LoggerFactory.getLogger(InventoryDAO.class);

    // ── SQL Queries ──────────────────────────────────────────────────────────
    private static final String SQL_FIND_BY_HOSPITAL =
        "SELECT id, hospital_id, blood_type, component, units_available, version, last_updated " +
        "FROM inventory WHERE hospital_id = ? ORDER BY blood_type, component";

    private static final String SQL_FIND_SLOT =
        "SELECT id, hospital_id, blood_type, component, units_available, version, last_updated " +
        "FROM inventory WHERE hospital_id = ? AND blood_type = ? AND component = ? LIMIT 1";

    // SELECT FOR UPDATE — pessimistic row lock for emergency decrement
    private static final String SQL_FIND_SLOT_FOR_UPDATE =
        "SELECT id, hospital_id, blood_type, component, units_available, version, last_updated " +
        "FROM inventory WHERE hospital_id = ? AND blood_type = ? AND component = ? LIMIT 1 FOR UPDATE";

    // CAS update: only succeeds if version hasn't changed since we read the row
    private static final String SQL_UPDATE_CAS =
        "UPDATE inventory " +
        "SET units_available = ?, version = version + 1, last_updated = NOW() " +
        "WHERE hospital_id = ? AND blood_type = ? AND component = ? AND version = ?";

    // Decrement with floor at 0 (prevents negative stock)
    private static final String SQL_DECREMENT =
        "UPDATE inventory " +
        "SET units_available = GREATEST(0, units_available - ?), " +
        "    version = version + 1, last_updated = NOW() " +
        "WHERE hospital_id = ? AND blood_type = ? AND component = ? AND units_available >= ?";

    private static final String SQL_CRITICAL_STOCK =
        "SELECT i.id, i.hospital_id, h.name AS hospital_name, " +
        "       i.blood_type, i.component, i.units_available, i.version, i.last_updated " +
        "FROM inventory i " +
        "INNER JOIN hospitals h ON h.id = i.hospital_id " +
        "WHERE h.is_active = 1 " +
        "  AND ( (i.component IN ('WB','PRBC') AND i.units_available < 5) " +
        "     OR (i.component = 'PLT'           AND i.units_available < 3) " +
        "     OR (i.component = 'FFP'           AND i.units_available < 8) ) " +
        "ORDER BY i.units_available ASC";

    private static final String SQL_ALL_WITH_STATUS =
        "SELECT i.id, i.hospital_id, h.name AS hospital_name, " +
        "       i.blood_type, i.component, i.units_available, i.version, i.last_updated " +
        "FROM inventory i " +
        "INNER JOIN hospitals h ON h.id = i.hospital_id " +
        "WHERE h.is_active = 1 " +
        "ORDER BY h.id, i.blood_type, i.component";

    // ── Public Methods ───────────────────────────────────────────────────────

    /** Returns all inventory rows for a given hospital (32 rows per hospital). */
    public List<Inventory> findByHospital(int hospitalId) throws SQLException {
        List<Inventory> result = new ArrayList<>();
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_FIND_BY_HOSPITAL)) {
            ps.setInt(1, hospitalId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(mapRow(rs));
            }
        }
        return result;
    }

    /** Returns a single inventory slot (no lock). */
    public Optional<Inventory> findSlot(int hospitalId, String bloodType,
                                        String component) throws SQLException {
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_FIND_SLOT)) {
            ps.setInt(1, hospitalId);
            ps.setString(2, bloodType);
            ps.setString(3, component);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return Optional.of(mapRow(rs));
            }
        }
        return Optional.empty();
    }

    /**
     * Acquires a pessimistic row lock (FOR UPDATE) on a specific inventory slot.
     * MUST be called inside an active transaction (conn.setAutoCommit(false)).
     * Used by InventoryService for CRITICAL urgency requests.
     */
    public Optional<Inventory> findSlotForUpdate(Connection conn,
                                                  int hospitalId,
                                                  String bloodType,
                                                  String component) throws SQLException {
        PreparedStatement ps = conn.prepareStatement(SQL_FIND_SLOT_FOR_UPDATE);
        ps.setInt(1, hospitalId);
        ps.setString(2, bloodType);
        ps.setString(3, component);
        ResultSet rs = ps.executeQuery();
        if (rs.next()) return Optional.of(mapRow(rs));
        return Optional.empty();
    }

    /**
     * Optimistic CAS update — sets units to a new value only if version matches.
     *
     * @return true if update succeeded (no concurrent modification), false if conflict
     */
    public boolean updateWithCAS(int hospitalId, String bloodType, String component,
                                  int newUnits, int expectedVersion) throws SQLException {
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_UPDATE_CAS)) {
            ps.setInt(1, newUnits);
            ps.setInt(2, hospitalId);
            ps.setString(3, bloodType);
            ps.setString(4, component);
            ps.setInt(5, expectedVersion);
            int updated = ps.executeUpdate();
            if (updated == 0) {
                log.warn("[InventoryDAO] CAS conflict: hospital={}, type={}, comp={}, expectedVersion={}",
                         hospitalId, bloodType, component, expectedVersion);
                return false;
            }
            return true;
        }
    }

    /**
     * Atomic decrement using GREATEST(0, units - N) guard.
     * Ensures units never go negative.
     * Only decrements if current stock >= units requested.
     *
     * @param unitsToDecrement Number of units to consume
     * @return true if decrement succeeded (sufficient stock existed)
     */
    public boolean decrementUnits(Connection conn, int hospitalId, String bloodType,
                                   String component, int unitsToDecrement) throws SQLException {
        PreparedStatement ps = conn.prepareStatement(SQL_DECREMENT);
        ps.setInt(1, unitsToDecrement);
        ps.setInt(2, hospitalId);
        ps.setString(3, bloodType);
        ps.setString(4, component);
        ps.setInt(5, unitsToDecrement);  // WHERE units_available >= ? (ensures we have enough)
        int rows = ps.executeUpdate();
        return rows > 0;
    }

    /** Returns all inventory slots currently at critical stock levels. */
    public List<Inventory> findCriticalStock() throws SQLException {
        List<Inventory> result = new ArrayList<>();
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_CRITICAL_STOCK);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Inventory inv = mapRow(rs);
                // hospital_name is in this result
                try { inv.setHospitalName(rs.getString("hospital_name")); } catch (SQLException ignored) {}
                result.add(inv);
            }
        }
        return result;
    }

    /** Returns ALL inventory rows with hospital name joined. Used for dashboard. */
    public List<Inventory> findAll() throws SQLException {
        List<Inventory> result = new ArrayList<>();
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_ALL_WITH_STATUS);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Inventory inv = mapRow(rs);
                try { inv.setHospitalName(rs.getString("hospital_name")); } catch (SQLException ignored) {}
                inv.setStockStatus(inv.computeStatus());
                result.add(inv);
            }
        }
        return result;
    }

    // ── Row Mapper ───────────────────────────────────────────────────────────
    private Inventory mapRow(ResultSet rs) throws SQLException {
        Inventory inv = new Inventory();
        inv.setId(rs.getLong("id"));
        inv.setHospitalId(rs.getInt("hospital_id"));
        inv.setBloodType(rs.getString("blood_type"));
        inv.setComponent(Inventory.Component.valueOf(rs.getString("component")));
        inv.setUnitsAvailable(rs.getInt("units_available"));
        inv.setVersion(rs.getInt("version"));
        Timestamp ts = rs.getTimestamp("last_updated");
        if (ts != null) inv.setLastUpdated(ts.toLocalDateTime());
        inv.setStockStatus(inv.computeStatus());
        return inv;
    }
}
