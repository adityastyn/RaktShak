package com.raktshak.auth;

import com.raktshak.config.DatabaseConfig;
import com.raktshak.util.JsonUtil;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

/**
 * BasicAuthFilter — HTTP Basic Authentication for all /api/* and /sse/* routes.
 *
 * Protocol:
 *   Client sends: Authorization: Basic base64(username:password)
 *   Server decodes, hashes the password with SHA-256, compares against DB.
 *
 * Security notes (production upgrades):
 *   - Replace SHA-256 with BCrypt (add spring-security-crypto or jBCrypt)
 *   - Add rate limiting (max 5 failed attempts per hospital in 60s)
 *   - Use HTTPS (TLS) in production — Basic Auth is plaintext over HTTP
 *
 * This filter:
 *   1. Parses the Authorization header
 *   2. Validates credentials against hospital_users table
 *   3. Attaches hospitalId + hospitalUsername as request attributes
 *      so downstream servlets don't need to re-query the DB
 */
public class BasicAuthFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(BasicAuthFilter.class);

    // SQL: look up hospital user by username
    private static final String AUTH_SQL =
        "SELECT hu.hospital_id, hu.password_hash, hu.is_active " +
        "FROM hospital_users hu " +
        "WHERE hu.username = ? AND hu.is_active = 1 " +
        "LIMIT 1";

    // Update last_login_at asynchronously (fire-and-forget, non-critical)
    private static final String UPDATE_LOGIN_SQL =
        "UPDATE hospital_users SET last_login_at = NOW() WHERE username = ?";

    @Override
    public void doFilter(ServletRequest request, ServletResponse response,
                         FilterChain chain) throws IOException, ServletException {

        HttpServletRequest  req  = (HttpServletRequest)  request;
        HttpServletResponse resp = (HttpServletResponse) response;

        // ── 1. Extract Authorization header or query param (for EventSource) ──
        String authHeader = req.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Basic ")) {
            String authParam = req.getParameter("auth");
            if (authParam != null && !authParam.isBlank()) {
                authHeader = "Basic " + authParam;
            } else {
                unauthorized(resp, "Missing or invalid Authorization header. " +
                                   "Use: Authorization: Basic base64(username:password)");
                return;
            }
        }

        // ── 2. Decode Base64 ─────────────────────────────────────────────────
        String[] credentials;
        try {
            String encoded = authHeader.substring(6); // strip "Basic "
            String decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
            credentials = decoded.split(":", 2);
            if (credentials.length != 2) throw new IllegalArgumentException("Malformed credentials");
        } catch (Exception e) {
            unauthorized(resp, "Malformed Basic Auth credentials");
            return;
        }

        String username = credentials[0].trim();
        String password = credentials[1].trim();

        if (username.isEmpty() || password.isEmpty()) {
            unauthorized(resp, "Username and password must not be empty");
            return;
        }

        // ── 3. Hash password (SHA-256) ────────────────────────────────────────
        String providedHash;
        try {
            providedHash = sha256Hex(password);
        } catch (NoSuchAlgorithmException e) {
            log.error("[BasicAuthFilter] SHA-256 not available", e);
            JsonUtil.writeError(resp, 500, "Server configuration error");
            return;
        }

        // ── 4. Validate against DB ────────────────────────────────────────────
        try (Connection conn = DatabaseConfig.getConnection();
             PreparedStatement ps = conn.prepareStatement(AUTH_SQL)) {

            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    log.warn("[BasicAuthFilter] Auth failed — unknown user: '{}'", username);
                    unauthorized(resp, "Invalid credentials");
                    return;
                }

                int     hospitalId   = rs.getInt("hospital_id");
                String  storedHash   = rs.getString("password_hash");
                boolean isActive     = rs.getBoolean("is_active");

                if (!isActive) {
                    unauthorized(resp, "Account is deactivated");
                    return;
                }

                // Constant-time comparison to prevent timing attacks
                if (!MessageDigest.isEqual(
                        providedHash.getBytes(StandardCharsets.UTF_8),
                        storedHash.getBytes(StandardCharsets.UTF_8))) {
                    log.warn("[BasicAuthFilter] Auth failed — wrong password for user: '{}'", username);
                    unauthorized(resp, "Invalid credentials");
                    return;
                }

                // ── 5. Attach identity to request ─────────────────────────────
                req.setAttribute("hospitalId",       hospitalId);
                req.setAttribute("hospitalUsername", username);

                // Update last_login async (best-effort, don't block the request)
                updateLastLogin(username);

                log.debug("[BasicAuthFilter] Auth OK — user='{}', hospitalId={}", username, hospitalId);
            }
        } catch (Exception e) {
            log.error("[BasicAuthFilter] DB error during auth", e);
            JsonUtil.writeError(resp, 503, "Authentication service temporarily unavailable");
            return;
        }

        // ── 6. Pass to next filter/servlet ───────────────────────────────────
        chain.doFilter(request, response);
    }

    @Override
    public void init(FilterConfig filterConfig) {
        log.info("[BasicAuthFilter] Initialised — protecting /api/* and /sse/*");
    }

    @Override
    public void destroy() {
        log.info("[BasicAuthFilter] Destroyed");
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private void unauthorized(HttpServletResponse resp, String message) throws IOException {
        // RFC 7617: WWW-Authenticate header required for 401
        resp.setHeader("WWW-Authenticate", "Basic realm=\"RaktShak\", charset=\"UTF-8\"");
        JsonUtil.writeError(resp, 401, message);
    }

    private static String sha256Hex(String input) throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hashBytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(64);
        for (byte b : hashBytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    /** Fire-and-forget last_login update — runs on a virtual thread (Java 21+) or daemon thread. */
    private void updateLastLogin(String username) {
        Thread.ofVirtual().start(() -> {
            try (Connection conn = DatabaseConfig.getConnection();
                 PreparedStatement ps = conn.prepareStatement(UPDATE_LOGIN_SQL)) {
                ps.setString(1, username);
                ps.executeUpdate();
            } catch (Exception e) {
                // Non-critical — log at trace only
                log.trace("[BasicAuthFilter] Failed to update last_login for '{}'", username);
            }
        });
    }
}
