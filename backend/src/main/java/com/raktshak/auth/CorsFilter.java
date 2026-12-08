package com.raktshak.auth;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;

/**
 * CorsFilter — adds Cross-Origin Resource Sharing headers.
 * Required so the Vanilla JS frontend (served on a different port) can
 * call the Java backend API without browser CORS errors.
 *
 * Development: allowedOrigin = http://localhost:3000 (or file://)
 * Production:  set allowedOrigin to the deployed frontend domain.
 */
public class CorsFilter implements Filter {

    private static final Logger log = LoggerFactory.getLogger(CorsFilter.class);
    private String allowedOrigin;

    @Override
    public void init(FilterConfig config) {
        allowedOrigin = config.getInitParameter("allowedOrigin");
        if (allowedOrigin == null || allowedOrigin.isBlank()) {
            allowedOrigin = "*";  // Development permissive fallback
        }
        log.info("[CorsFilter] Allowing origin: {}", allowedOrigin);
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response,
                         FilterChain chain) throws IOException, ServletException {

        HttpServletRequest  req  = (HttpServletRequest)  request;
        HttpServletResponse resp = (HttpServletResponse) response;

        resp.setHeader("Access-Control-Allow-Origin",      allowedOrigin);
        resp.setHeader("Access-Control-Allow-Methods",     "GET, POST, PUT, PATCH, DELETE, OPTIONS");
        resp.setHeader("Access-Control-Allow-Headers",     "Authorization, Content-Type, Accept, Cache-Control");
        resp.setHeader("Access-Control-Allow-Credentials", "true");
        resp.setHeader("Access-Control-Max-Age",           "3600");

        // Handle pre-flight OPTIONS request — return 200 immediately
        if ("OPTIONS".equalsIgnoreCase(req.getMethod())) {
            resp.setStatus(HttpServletResponse.SC_OK);
            return;
        }

        chain.doFilter(request, response);
    }

    @Override
    public void destroy() {}
}
