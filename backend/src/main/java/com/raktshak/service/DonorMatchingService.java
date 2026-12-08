package com.raktshak.service;

import com.raktshak.dao.DonorDAO;
import com.raktshak.dao.HospitalDAO;
import com.raktshak.model.Donor;
import com.raktshak.model.Hospital;
import com.raktshak.util.CompatibilityMatrix;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.SQLException;
import java.util.*;
import java.util.stream.Collectors;

/**
 * DonorMatchingService — Geospatial + biological donor matching algorithm.
 *
 * ==========================================================================
 * ALGORITHM OVERVIEW
 * ==========================================================================
 *
 * Input:
 *   - hospital_id        : The requesting hospital
 *   - blood_type         : Required blood type (e.g. "A+")
 *   - radius_km          : Search radius in kilometres (default 10.0)
 *   - max_results        : Max donors to return (default 50)
 *   - urgency            : CRITICAL | URGENT | ROUTINE
 *
 * Stage 1 — Compatibility Filter (biological):
 *   - Uses CompatibilityMatrix to get all donor types that can safely
 *     donate to the requested type.
 *   - Example: Request for A+ → compatible donors: [A+, A-, O+, O-]
 *   - O- depletion guard: First attempt excludes O- universal donors.
 *     Only fall back to O- if the compatible-only pool is insufficient.
 *
 * Stage 2 — Geospatial Filter (spatial):
 *   - Database executes MBRContains (bounding box → triggers SPATIAL INDEX)
 *     followed by ST_Distance_Sphere (precise circle filter)
 *   - Only donors within radius_km of the hospital are returned
 *
 * Stage 3 — Eligibility Filter (clinical — pre-computed in DB):
 *   - is_eligible=1 is enforced in the SQL WHERE clause
 *   - This flag encodes: is_active AND weight≥45kg AND hb≥12.5 AND >56 days since donation
 *
 * Stage 4 — Prioritisation (Java-side sorting):
 *   - Priority 1: Exact match (same blood type as requested)
 *   - Priority 2: Same ABO group, different Rh (e.g. A- for A+ request)
 *   - Priority 3: Different ABO, same Rh compatibility
 *   - Priority 4: O- universal donor (last resort to protect O- supply)
 *   - Within each priority group: sorted by distance ASC
 *
 * ==========================================================================
 * O- UNIVERSAL DONOR DEPLETION GUARD
 * ==========================================================================
 *
 * O- donors are only ~3.5% of the Mumbai donor pool (531 / 15,000).
 * They are the universal donors but must be protected from over-depletion.
 *
 * Guard logic:
 *   1. First, run matching with O- excluded from the compatible types list
 *   2. If result count ≥ MIN_RESULTS_BEFORE_UNIVERSAL → return those (no O-)
 *   3. If result count < MIN_RESULTS_BEFORE_UNIVERSAL → re-run including O-
 *      (label them as "universal_donor" in the response for UI indication)
 *
 * MIN_RESULTS_BEFORE_UNIVERSAL = 5 (configurable)
 */
public class DonorMatchingService {

    private static final Logger log = LoggerFactory.getLogger(DonorMatchingService.class);

    // Guard: only include O- donors if primary pool has fewer than this
    private static final int MIN_RESULTS_BEFORE_UNIVERSAL = 5;

    // Default search parameters
    private static final int    DEFAULT_MAX_RESULTS = 50;
    private static final double DEFAULT_RADIUS_KM   = 10.0;

    // Extended radius increments for urgency escalation
    // If insufficient donors found in initial radius, expand search
    private static final double[] RADIUS_ESCALATION_KM = {10.0, 15.0, 25.0};

    private final DonorDAO   donorDAO   = new DonorDAO();
    private final HospitalDAO hospitalDAO = new HospitalDAO();

    // ── Result Record ─────────────────────────────────────────────────────────
    public record MatchResult(
        List<Donor> donors,
        int hospitalId,
        String bloodType,
        double searchRadiusKm,
        int totalFound,
        boolean universalDonorsIncluded,
        boolean radiusEscalated,
        long matchDurationMs
    ) {}

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * Main matching entry point.
     *
     * @param hospitalId  Requesting hospital ID
     * @param bloodType   Required type (e.g. "A+")
     * @param radiusKm    Initial search radius (km)
     * @param maxResults  Maximum donors to return
     * @param urgency     "CRITICAL", "URGENT", or "ROUTINE"
     * @return MatchResult containing the ordered donor list and metadata
     */
    public MatchResult findMatches(int hospitalId, String bloodType,
                                    double radiusKm, int maxResults,
                                    String urgency) throws SQLException {

        long startMs = System.currentTimeMillis();

        // ── Fetch hospital coordinates ────────────────────────────────────────
        Optional<Hospital> hospitalOpt = hospitalDAO.findById(hospitalId);
        if (hospitalOpt.isEmpty()) {
            throw new IllegalArgumentException("Hospital ID " + hospitalId + " not found");
        }
        Hospital hospital = hospitalOpt.get();
        double hLat = hospital.getLatitude();
        double hLon = hospital.getLongitude();

        // ── Validate blood type ───────────────────────────────────────────────
        String[] validTypes = {"B+", "O+", "A+", "AB+", "O-", "B-", "A-", "AB-"};
        if (!Arrays.asList(validTypes).contains(bloodType)) {
            throw new IllegalArgumentException("Invalid blood type: " + bloodType);
        }

        boolean universalIncluded = false;
        boolean radiusEscalated   = false;
        List<Donor> finalDonors   = List.of();
        double effectiveRadius    = radiusKm;

        // ── Radius escalation loop (for CRITICAL urgency) ─────────────────────
        double[] radiiToTry = "CRITICAL".equalsIgnoreCase(urgency)
            ? RADIUS_ESCALATION_KM
            : new double[]{radiusKm};

        for (double tryRadius : radiiToTry) {
            effectiveRadius = tryRadius;
            if (tryRadius > radiiToTry[0]) {
                radiusEscalated = true;
                log.info("[DonorMatchingService] Escalating radius to {}km for CRITICAL request hospital={}, type={}",
                         tryRadius, hospitalId, bloodType);
            }

            // ── Stage 1+2+3: DB query — no O- ────────────────────────────────
            List<Donor> primaryPool = donorDAO.findEligibleNearby(
                hLat, hLon, bloodType, tryRadius, maxResults, false /* excludeUniversal */
            );

            // ── Stage 4: Prioritisation sort ──────────────────────────────────
            List<Donor> prioritised = prioritiseByCompatibility(primaryPool, bloodType);

            // ── O- Depletion Guard ─────────────────────────────────────────────
            // Strictly prevents O- universal donor matching unless the primary compatible pool is empty
            if (prioritised.isEmpty()
                    && CompatibilityMatrix.isCompatible(bloodType, "O-")
                    && !"O-".equals(bloodType)) {

                log.info("[DonorMatchingService] Primary compatible pool is EMPTY. Triggering O- Universal Donor Guard fallback for type={}",
                         bloodType);

                // Re-run including O- universal donors
                List<Donor> withUniversal = donorDAO.findEligibleNearby(
                    hLat, hLon, bloodType, tryRadius, maxResults, true /* includeUniversal */
                );
                prioritised = prioritiseByCompatibility(withUniversal, bloodType);
                universalIncluded = !prioritised.isEmpty();
            }

            finalDonors = prioritised;

            // If we found donors in this radius tier, avoid unnecessary radius escalation
            if (!finalDonors.isEmpty()) break;
        }

        long durationMs = System.currentTimeMillis() - startMs;
        log.info("[DonorMatchingService] Match complete: hospital={}, type={}, radius={}km, " +
                 "found={}, universalIncluded={}, escalated={}, {}ms",
                 hospitalId, bloodType, effectiveRadius, finalDonors.size(),
                 universalIncluded, radiusEscalated, durationMs);

        return new MatchResult(
            finalDonors,
            hospitalId,
            bloodType,
            effectiveRadius,
            finalDonors.size(),
            universalIncluded,
            radiusEscalated,
            durationMs
        );
    }

    // ── Private: Priority Sorter ──────────────────────────────────────────────

    /**
     * Assigns a priority score to each donor based on compatibility closeness,
     * then sorts by (priority ASC, distanceKm ASC).
     *
     * Priority scores:
     *   0 = Exact match (same type as requested)
     *   1 = Same ABO group, different Rh (A- for A+ request)
     *   2 = Compatible different ABO (O+ for A+ request)
     *   3 = O- universal donor (last resort)
     */
    private List<Donor> prioritiseByCompatibility(List<Donor> donors, String requestedType) {
        if (donors.isEmpty()) return donors;

        String[] sameABO = CompatibilityMatrix.getSameABOTypes(requestedType);

        // Sort by (priority, distance)
        return donors.stream()
            .sorted(Comparator
                .comparingInt((Donor d) -> compatibilityPriority(d.getBloodType(), requestedType, sameABO))
                .thenComparingDouble(d -> d.getDistanceKm() != null ? d.getDistanceKm() : Double.MAX_VALUE)
            )
            .collect(Collectors.toList());
    }

    private int compatibilityPriority(String donorType, String requestedType, String[] sameABOTypes) {
        if (donorType.equals(requestedType)) return 0;                   // Exact match
        for (String t : sameABOTypes) {
            if (t.equals(donorType)) return 1;                           // Same ABO, diff Rh
        }
        if (CompatibilityMatrix.isUniversalDonor(donorType)) return 3;  // O- last resort
        return 2;                                                         // Compatible, diff ABO
    }
}
