package com.raktshak.servlet;

import com.raktshak.service.DonorMatchingService;
import com.raktshak.util.JsonUtil;
import jakarta.servlet.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;

/**
 * MatchingServlet — Triggers the donor matching algorithm.
 *
 * POST /api/match
 * Body (JSON):
 * {
 *   "bloodType":  "A+",
 *   "radiusKm":   10.0,
 *   "maxResults": 50,
 *   "urgency":    "URGENT"
 * }
 *
 * hospitalId is taken from the authenticated request attribute (not body).
 * Response includes ranked donor list + match metadata.
 */
public class MatchingServlet extends HttpServlet {

    private static final Logger log = LoggerFactory.getLogger(MatchingServlet.class);
    private final DonorMatchingService matchingService = new DonorMatchingService();

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        int hospitalId = (int) req.getAttribute("hospitalId");

        Map<?, ?> body;
        try {
            body = JsonUtil.fromJson(req.getReader().lines().reduce("", String::concat), Map.class);
        } catch (Exception e) {
            JsonUtil.writeError(resp, 400, "Invalid JSON body");
            return;
        }

        String bloodType = (String) body.get("bloodType");
        if (bloodType == null || bloodType.isBlank()) {
            JsonUtil.writeError(resp, 422, "Required field: bloodType");
            return;
        }

        double radiusKm   = body.containsKey("radiusKm")
            ? ((Number) body.get("radiusKm")).doubleValue() : 10.0;
        int maxResults    = body.containsKey("maxResults")
            ? ((Number) body.get("maxResults")).intValue() : 50;
        String urgency    = body.get("urgency") != null ? body.get("urgency").toString() : "ROUTINE";

        if (radiusKm <= 0 || radiusKm > 100) {
            JsonUtil.writeError(resp, 400, "radiusKm must be between 0.1 and 100");
            return;
        }
        if (maxResults < 1 || maxResults > 200) {
            JsonUtil.writeError(resp, 400, "maxResults must be between 1 and 200");
            return;
        }

        try {
            DonorMatchingService.MatchResult result =
                matchingService.findMatches(hospitalId, bloodType, radiusKm, maxResults, urgency);

            JsonUtil.writeSuccess(resp, Map.of(
                "hospitalId",             result.hospitalId(),
                "bloodType",              result.bloodType(),
                "searchRadiusKm",         result.searchRadiusKm(),
                "totalFound",             result.totalFound(),
                "universalDonorsIncluded", result.universalDonorsIncluded(),
                "radiusEscalated",        result.radiusEscalated(),
                "matchDurationMs",        result.matchDurationMs(),
                "donors",                 result.donors()
            ));

        } catch (IllegalArgumentException e) {
            JsonUtil.writeError(resp, 400, e.getMessage());
        } catch (SQLException e) {
            log.error("[MatchingServlet] DB error", e);
            JsonUtil.writeError(resp, 500, "Matching engine error: " + e.getMessage());
        }
    }
}
