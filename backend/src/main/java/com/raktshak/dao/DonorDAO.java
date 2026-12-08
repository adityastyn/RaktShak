package com.raktshak.dao;

import com.raktshak.config.DatabaseConfig;
import com.raktshak.model.Donor;
import com.raktshak.util.CompatibilityMatrix;
import com.raktshak.util.HaversineUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * DonorDAO — JDBC data access for the donors table.
 *
 * The key query is findEligibleNearby() which uses a two-stage spatial filter:
 *
 *   Stage 1 (DB): MBRContains with bounding box → triggers SPATIAL INDEX (R-tree)
 *                 Reduces 15,000 donors to ~200-600 candidates in the bbox
 *   Stage 2 (DB): ST_Distance_Sphere ≤ radius_meters → precise circular filter
 *
 * Blood type filtering uses the CompatibilityMatrix to build a dynamic IN (?,?,...)
 * clause so only compatible donor types are returned.
 *
 * Eligibility filtering is done via the pre-computed is_eligible=1 column
 * (refreshed nightly), which makes this query index-friendly.
 */
public class DonorDAO {

    private static final Logger log = LoggerFactory.getLogger(DonorDAO.class);

    // NBTC minimum donation interval
    private static final int MIN_DAYS_SINCE_DONATION = 56;

    // ── SQL Templates ────────────────────────────────────────────────────────
    // The blood_type IN clause is built dynamically.
    // %s is replaced with the correct number of ? placeholders.

    /**
     * Two-stage spatial query:
     *   Stage 1: MBRContains bounding box (uses SPATIAL INDEX)
     *   Stage 2: ST_Distance_Sphere precise filter
     *
     * @param bloodTypePlaceholders e.g. "?,?,?,?" for 4 compatible types
     */
    private static String buildMatchQuery(String bloodTypePlaceholders) {
        return
            "SELECT d.id, d.name, d.blood_type, d.latitude, d.longitude, " +
            "       d.contact_number, d.weight_kg, d.hemoglobin_g_dl, " +
            "       d.last_donated_date, d.is_active, d.is_eligible, " +
            "       d.created_at, d.updated_at, " +
            // Compute exact distance in metres using MySQL spherical function
            "       ST_Distance_Sphere(d.location, ST_GeomFromText(?, 4326)) AS dist_m " +
            "FROM donors d " +
            "WHERE d.is_active  = 1 " +
            "  AND d.is_eligible = 1 " +
            "  AND d.blood_type IN (" + bloodTypePlaceholders + ") " +
            // Stage 1: Bounding box pre-filter using SPATIAL INDEX
            // ST_GeomFromText(POLYGON...) creates an envelope that MBR can use
            "  AND MBRContains( " +
            "      ST_GeomFromText(?, 4326), " +          // ? = bounding polygon WKT
            "      d.location " +
            "  ) " +
            // Stage 2: Precise circle filter — must be ≤ radius in metres
            "  AND ST_Distance_Sphere(d.location, ST_GeomFromText(?, 4326)) <= ? " +
            "ORDER BY dist_m ASC " +
            "LIMIT ?";
    }

    // ── Simple lookup queries ─────────────────────────────────────────────────
    private static final String SQL_FIND_BY_ID =
        "SELECT id, name, blood_type, latitude, longitude, contact_number, " +
        "       weight_kg, hemoglobin_g_dl, last_donated_date, is_active, is_eligible, " +
        "       created_at, updated_at " +
        "FROM donors WHERE id = ? LIMIT 1";

    private static final String SQL_COUNT_ELIGIBLE =
        "SELECT COUNT(*) FROM donors WHERE is_eligible = 1 AND is_active = 1";

    // ── Public Methods ───────────────────────────────────────────────────────

    /**
     * Core matching query: finds eligible donors near a hospital location
     * who have a compatible blood type.
     *
     * @param hospitalLat      Hospital latitude (WGS84)
     * @param hospitalLon      Hospital longitude (WGS84)
     * @param requestedType    Blood type requested (e.g. "A+")
     * @param radiusKm         Search radius in km
     * @param maxResults       Max donors to return (default 50)
     * @param includeUniversal Whether to include O- universal donors
     *                         (set false when invoking the O- depletion guard)
     * @return List of matching donors ordered by distance ASC
     */
    public List<Donor> findEligibleNearby(double hospitalLat, double hospitalLon,
                                           String requestedType, double radiusKm,
                                           int maxResults, boolean includeUniversal)
            throws SQLException {

        // Build compatible type list, optionally excluding O- universal donors
        String[] compatibleTypes = CompatibilityMatrix.getCompatibleDonorTypes(requestedType);
        if (!includeUniversal) {
            compatibleTypes = java.util.Arrays.stream(compatibleTypes)
                .filter(t -> !CompatibilityMatrix.isUniversalDonor(t))
                .toArray(String[]::new);
        }

        if (compatibleTypes.length == 0) {
            log.warn("[DonorDAO] No compatible types for '{}' (universal guard removed all)", requestedType);
            return List.of();
        }

        String placeholders = CompatibilityMatrix.getSqlPlaceholders(requestedType);
        // Rebuild placeholders for potentially filtered type list
        placeholders = "?,".repeat(compatibleTypes.length).replaceAll(",$", "");

        String sql = buildMatchQuery(placeholders);

        // Bounding box coordinates for ST_GeomFromText polygon (MBR)
        double[] bbox = HaversineUtil.boundingBox(hospitalLat, hospitalLon, radiusKm);
        double minLat = bbox[0], maxLat = bbox[1], minLon = bbox[2], maxLon = bbox[3];

        // WKT POINT for the hospital (lon lat order in WKT)
        String hospitalPointWkt = String.format("POINT(%f %f)", hospitalLon, hospitalLat);

        // WKT POLYGON for bounding box (closed ring, lon lat order)
        String bboxPolygonWkt = String.format(
            "POLYGON((%f %f, %f %f, %f %f, %f %f, %f %f))",
            minLon, minLat,   // bottom-left
            maxLon, minLat,   // bottom-right
            maxLon, maxLat,   // top-right
            minLon, maxLat,   // top-left
            minLon, minLat    // close ring
        );

        double radiusMetres = radiusKm * 1000.0;

        List<Donor> donors = new ArrayList<>();
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {

            int paramIdx = 1;
            // hospital POINT (for distance calculation in SELECT)
            ps.setString(paramIdx++, hospitalPointWkt);

            // blood_type IN (?, ?, ...)
            for (String type : compatibleTypes) {
                ps.setString(paramIdx++, type);
            }

            // Stage 1: bounding polygon for MBRContains
            ps.setString(paramIdx++, bboxPolygonWkt);

            // Stage 2: hospital POINT for ST_Distance_Sphere
            ps.setString(paramIdx++, hospitalPointWkt);

            // radius in metres
            ps.setDouble(paramIdx++, radiusMetres);

            // LIMIT
            ps.setInt(paramIdx, maxResults);

            log.debug("[DonorDAO] Matching {} compatible types within {}km of ({},{})",
                      compatibleTypes.length, radiusKm, hospitalLat, hospitalLon);

            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Donor d = mapRow(rs);
                    double distM = rs.getDouble("dist_m");
                    d.setDistanceKm(Math.round(distM / 10.0) / 100.0); // round to 2 decimals
                    donors.add(d);
                }
            }
        }

        log.debug("[DonorDAO] Found {} matching donors", donors.size());
        return donors;
    }

    /** Find a donor by primary key. */
    public Optional<Donor> findById(int donorId) throws SQLException {
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_FIND_BY_ID)) {
            ps.setInt(1, donorId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return Optional.of(mapRow(rs));
            }
        }
        return Optional.empty();
    }

    /** Returns total count of currently eligible + active donors. */
    public int countEligible() throws SQLException {
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(SQL_COUNT_ELIGIBLE);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) return rs.getInt(1);
        }
        return 0;
    }

    // ── Row Mapper ───────────────────────────────────────────────────────────
    private Donor mapRow(ResultSet rs) throws SQLException {
        Donor d = new Donor();
        d.setId(rs.getInt("id"));
        d.setName(rs.getString("name"));
        d.setBloodType(rs.getString("blood_type"));
        d.setLatitude(rs.getDouble("latitude"));
        d.setLongitude(rs.getDouble("longitude"));
        d.setContactNumber(rs.getString("contact_number"));
        d.setWeightKg(rs.getDouble("weight_kg"));
        d.setHaemoglobinGDl(rs.getDouble("hemoglobin_g_dl"));
        Date donated = rs.getDate("last_donated_date");
        if (donated != null) d.setLastDonatedDate(donated.toLocalDate());
        d.setActive(rs.getBoolean("is_active"));
        d.setEligible(rs.getBoolean("is_eligible"));
        Timestamp created = rs.getTimestamp("created_at");
        if (created != null) d.setCreatedAt(created.toLocalDateTime());
        Timestamp updated = rs.getTimestamp("updated_at");
        if (updated != null) d.setUpdatedAt(updated.toLocalDateTime());
        return d;
    }
}
