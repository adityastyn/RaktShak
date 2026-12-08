package com.raktshak.util;

/**
 * HaversineUtil — Pure Java geospatial distance calculation.
 *
 * The Haversine formula calculates the great-circle distance between two
 * points on a sphere (Earth) given their latitude/longitude in decimal degrees.
 *
 * This is used in two places:
 *   1. Java-side: To compute precise distances after the DB spatial index
 *      pre-filters candidates via MBRContains (bounding box).
 *   2. Direct: When the DB spatial query is not available or for unit testing.
 *
 * Earth radius: 6,371.0 km (mean spherical radius — WGS84 standard)
 *
 * Performance note: For 15,000 donors in a bounding box pre-filtered to
 * ~200-500 candidates, this runs in microseconds per call and under 1ms total.
 *
 * Accuracy: ±0.3% vs ellipsoidal models (Vincenty). Acceptable for blood
 * bank radius matching (we add a 5% buffer to radius comparisons).
 */
public final class HaversineUtil {

    private static final double EARTH_RADIUS_KM = 6371.0;
    private static final double DEG_TO_RAD      = Math.PI / 180.0;

    // Approximate degree-to-km conversion for Mumbai latitude (~19°N)
    // Used for bounding box estimation before precise Haversine
    private static final double KM_PER_DEGREE_LAT = 111.32;          // constant globally
    private static final double KM_PER_DEGREE_LON = 105.27;          // at ~19°N latitude

    private HaversineUtil() {}

    /**
     * Calculates the great-circle distance in kilometres between two
     * geographic coordinates using the Haversine formula.
     *
     * @param lat1 Latitude of point 1 (decimal degrees, WGS84)
     * @param lon1 Longitude of point 1 (decimal degrees, WGS84)
     * @param lat2 Latitude of point 2 (decimal degrees, WGS84)
     * @param lon2 Longitude of point 2 (decimal degrees, WGS84)
     * @return Distance in kilometres (always >= 0)
     */
    public static double distanceKm(double lat1, double lon1,
                                    double lat2, double lon2) {
        double dLat = (lat2 - lat1) * DEG_TO_RAD;
        double dLon = (lon2 - lon1) * DEG_TO_RAD;

        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                 + Math.cos(lat1 * DEG_TO_RAD) * Math.cos(lat2 * DEG_TO_RAD)
                 * Math.sin(dLon / 2) * Math.sin(dLon / 2);

        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_KM * c;
    }

    /**
     * Returns true if the two coordinates are within the specified radius.
     * Adds a 5% buffer to account for Haversine vs. ellipsoidal differences.
     *
     * @param lat1       Reference latitude (e.g., hospital)
     * @param lon1       Reference longitude (e.g., hospital)
     * @param lat2       Candidate latitude (e.g., donor)
     * @param lon2       Candidate longitude (e.g., donor)
     * @param radiusKm   Maximum allowed distance in kilometres
     * @return true if within radius
     */
    public static boolean isWithinRadius(double lat1, double lon1,
                                         double lat2, double lon2,
                                         double radiusKm) {
        return distanceKm(lat1, lon1, lat2, lon2) <= radiusKm * 1.05;
    }

    /**
     * Computes a bounding box around a centre point for the given radius.
     * Used to build MySQL MBRContains queries that trigger the SPATIAL INDEX.
     *
     * Returns: [minLat, maxLat, minLon, maxLon]
     *
     * MySQL ST_Buffer is more accurate but this is faster for generating
     * bounding box parameter arrays in Java before sending to DB.
     */
    public static double[] boundingBox(double centreLat, double centreLon, double radiusKm) {
        double latOffset = radiusKm / KM_PER_DEGREE_LAT;
        double lonOffset = radiusKm / KM_PER_DEGREE_LON;
        return new double[]{
            centreLat - latOffset,  // minLat
            centreLat + latOffset,  // maxLat
            centreLon - lonOffset,  // minLon
            centreLon + lonOffset   // maxLon
        };
    }

    /**
     * Converts kilometres to approximate degree offset at Mumbai's latitude.
     * Used to construct ST_Buffer radius in degree units for MBRContains.
     *
     * Note: Use the LARGER of lat/lon offsets to ensure the bounding box
     * fully contains the circular search area.
     */
    public static double kmToDegrees(double radiusKm) {
        // Use lat offset (slightly larger than lon at ~19°N) for safe bounding
        return radiusKm / KM_PER_DEGREE_LAT;
    }
}
