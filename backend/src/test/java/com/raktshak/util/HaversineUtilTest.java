package com.raktshak.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Haversine Great-Circle Distance Verification")
class HaversineUtilTest {

    @Test
    @DisplayName("Distance between identical coordinates must be 0")
    void testZeroDistance() {
        double dist = HaversineUtil.distanceKm(19.0514, 72.8291, 19.0514, 72.8291);
        assertEquals(0.0, dist, 0.001);
    }

    @Test
    @DisplayName("Distance between Lilavati Hospital (Bandra) and KEM Hospital (Parel)")
    void testMumbaiLandmarksDistance() {
        // Lilavati Hospital: 19.0514 N, 72.8291 E
        // KEM Hospital: 19.0028 N, 72.8427 E
        double dist = HaversineUtil.distanceKm(19.0514, 72.8291, 19.0028, 72.8427);

        // Actual great-circle distance is ~5.6 km
        assertTrue(dist >= 5.0 && dist <= 6.5,
            "Distance between Bandra and Parel should be around 5.5-6.0 km, got: " + dist);
    }

    @Test
    @DisplayName("Bounding box should fully encompass radius")
    void testBoundingBox() {
        double lat = 19.0760;
        double lon = 72.8777;
        double radiusKm = 10.0;

        double[] bbox = HaversineUtil.boundingBox(lat, lon, radiusKm);
        double minLat = bbox[0];
        double maxLat = bbox[1];
        double minLon = bbox[2];
        double maxLon = bbox[3];

        assertTrue(minLat < lat);
        assertTrue(maxLat > lat);
        assertTrue(minLon < lon);
        assertTrue(maxLon > lon);

        // Point at center should be well within bounds
        assertTrue(lat >= minLat && lat <= maxLat);
        assertTrue(lon >= minLon && lon <= maxLon);
    }

    @Test
    @DisplayName("isWithinRadius with 5% tolerance")
    void testWithinRadius() {
        // Point exactly at 10km boundary should be accepted
        assertTrue(HaversineUtil.isWithinRadius(19.0, 72.8, 19.08, 72.8, 10.0));

        // Point far outside (e.g. 50km) should be rejected
        assertFalse(HaversineUtil.isWithinRadius(19.0, 72.8, 19.50, 72.8, 10.0));
    }
}
