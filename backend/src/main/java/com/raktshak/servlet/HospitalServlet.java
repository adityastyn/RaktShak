package com.raktshak.servlet;

import com.raktshak.dao.HospitalDAO;
import com.raktshak.model.Hospital;
import com.raktshak.util.JsonUtil;
import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;

/**
 * HospitalServlet — REST endpoints for hospital data.
 *
 * Routes:
 *   GET /api/hospitals              → List all active hospitals
 *   GET /api/hospitals/{id}         → Get hospital by ID
 */
public class HospitalServlet extends HttpServlet {

    private static final Logger log = LoggerFactory.getLogger(HospitalServlet.class);
    private final HospitalDAO hospitalDAO = new HospitalDAO();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        String pathInfo = req.getPathInfo(); // null or "/{id}"

        try {
            if (pathInfo == null || pathInfo.equals("/")) {
                // GET /api/hospitals → all hospitals
                List<Hospital> hospitals = hospitalDAO.findAll();
                JsonUtil.writeSuccess(resp, hospitals);

            } else {
                // GET /api/hospitals/{id}
                String idStr = pathInfo.substring(1); // strip leading "/"
                try {
                    int id = Integer.parseInt(idStr);
                    Optional<Hospital> hospital = hospitalDAO.findById(id);
                    if (hospital.isEmpty()) {
                        JsonUtil.writeError(resp, 404, "Hospital ID " + id + " not found");
                    } else {
                        JsonUtil.writeSuccess(resp, hospital.get());
                    }
                } catch (NumberFormatException e) {
                    JsonUtil.writeError(resp, 400, "Invalid hospital ID: " + idStr);
                }
            }
        } catch (SQLException e) {
            log.error("[HospitalServlet] DB error", e);
            JsonUtil.writeError(resp, 500, "Database error: " + e.getMessage());
        }
    }
}
