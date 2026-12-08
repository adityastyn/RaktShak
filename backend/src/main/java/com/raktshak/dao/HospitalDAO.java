package com.raktshak.dao;

import com.raktshak.config.DatabaseConfig;
import com.raktshak.model.Hospital;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** HospitalDAO — reads hospital records from DB. */
public class HospitalDAO {

    private static final Logger log = LoggerFactory.getLogger(HospitalDAO.class);

    private static final String SQL_FIND_ALL =
        "SELECT id, name, locality, latitude, longitude, contact_info, is_active, " +
        "       created_at, updated_at " +
        "FROM hospitals WHERE is_active = 1 ORDER BY name";

    private static final String SQL_FIND_BY_ID =
        "SELECT id, name, locality, latitude, longitude, contact_info, is_active, " +
        "       created_at, updated_at " +
        "FROM hospitals WHERE id = ? LIMIT 1";

    public List<Hospital> findAll() throws SQLException {
        List<Hospital> result = new ArrayList<>();
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_FIND_ALL);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) result.add(mapRow(rs));
        }
        return result;
    }

    public Optional<Hospital> findById(int id) throws SQLException {
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_FIND_BY_ID)) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return Optional.of(mapRow(rs));
            }
        }
        return Optional.empty();
    }

    private Hospital mapRow(ResultSet rs) throws SQLException {
        Hospital h = new Hospital();
        h.setId(rs.getInt("id"));
        h.setName(rs.getString("name"));
        h.setLocality(rs.getString("locality"));
        h.setLatitude(rs.getDouble("latitude"));
        h.setLongitude(rs.getDouble("longitude"));
        h.setContactInfo(rs.getString("contact_info"));
        h.setActive(rs.getBoolean("is_active"));
        Timestamp ca = rs.getTimestamp("created_at");
        if (ca != null) h.setCreatedAt(ca.toLocalDateTime());
        Timestamp ua = rs.getTimestamp("updated_at");
        if (ua != null) h.setUpdatedAt(ua.toLocalDateTime());
        return h;
    }
}
