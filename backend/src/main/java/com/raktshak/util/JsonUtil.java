package com.raktshak.util;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * JsonUtil — Jackson ObjectMapper singleton + servlet response helpers.
 *
 * ObjectMapper is thread-safe after configuration and expensive to create.
 * We configure it once and reuse it across all servlets.
 */
public final class JsonUtil {

    private static final ObjectMapper MAPPER;

    static {
        MAPPER = new ObjectMapper();
        // Handle Java 8+ time types (LocalDate, LocalDateTime)
        MAPPER.registerModule(new JavaTimeModule());
        // Serialize dates as ISO-8601 strings, not timestamps
        MAPPER.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        // Omit null fields from JSON output
        MAPPER.setSerializationInclusion(JsonInclude.Include.NON_NULL);
        // Pretty print in development; remove for production
        // MAPPER.enable(SerializationFeature.INDENT_OUTPUT);
    }

    private JsonUtil() {}

    /** Returns the singleton ObjectMapper. */
    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /** Serialize any object to a JSON string. */
    public static String toJson(Object obj) throws IOException {
        return MAPPER.writeValueAsString(obj);
    }

    /** Deserialize JSON string to the specified class. */
    public static <T> T fromJson(String json, Class<T> clazz) throws IOException {
        return MAPPER.readValue(json, clazz);
    }

    // ── Servlet Response Helpers ─────────────────────────────────────────────

    /**
     * Write a successful JSON response (HTTP 200).
     */
    public static void writeJson(HttpServletResponse resp, Object data) throws IOException {
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.setContentType("application/json;charset=UTF-8");
        MAPPER.writeValue(resp.getWriter(), data);
    }

    /**
     * Write a JSON response with a specific HTTP status code.
     */
    public static void writeJson(HttpServletResponse resp, int status, Object data) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json;charset=UTF-8");
        MAPPER.writeValue(resp.getWriter(), data);
    }

    /**
     * Write a standardised error JSON response.
     * Format: {"error": "Not Found", "message": "...", "status": 404}
     */
    public static void writeError(HttpServletResponse resp, int status, String message) throws IOException {
        resp.setStatus(status);
        resp.setContentType("application/json;charset=UTF-8");
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("status",  status);
        error.put("error",   httpStatusText(status));
        error.put("message", message);
        MAPPER.writeValue(resp.getWriter(), error);
    }

    /**
     * Write a standardised success envelope.
     * Format: {"success": true, "data": {...}}
     */
    public static void writeSuccess(HttpServletResponse resp, Object data) throws IOException {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("success", true);
        envelope.put("data", data);
        writeJson(resp, HttpServletResponse.SC_OK, envelope);
    }

    private static String httpStatusText(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 201 -> "Created";
            case 400 -> "Bad Request";
            case 401 -> "Unauthorized";
            case 403 -> "Forbidden";
            case 404 -> "Not Found";
            case 409 -> "Conflict";
            case 422 -> "Unprocessable Entity";
            case 429 -> "Too Many Requests";
            case 500 -> "Internal Server Error";
            case 503 -> "Service Unavailable";
            default  -> "Unknown";
        };
    }
}
