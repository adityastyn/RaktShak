package com.raktshak;

import com.raktshak.config.DatabaseConfig;
import com.raktshak.service.AlertService;
import jakarta.servlet.ServletContextEvent;
import jakarta.servlet.ServletContextListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * AppLifecycleListener — Jakarta EE context listener.
 *
 * Handles application startup and shutdown events:
 *   - contextInitialized: warmup HikariCP pool, start AlertService scheduler
 *   - contextDestroyed:   stop AlertService scheduler, shutdown HikariCP pool
 *
 * Registered in web.xml as a <listener>.
 */
public class AppLifecycleListener implements ServletContextListener {

    private static final Logger log = LoggerFactory.getLogger(AppLifecycleListener.class);

    @Override
    public void contextInitialized(ServletContextEvent sce) {
        log.info("╔══════════════════════════════════════════════════════╗");
        log.info("║     RaktShak Blood Bank Management System v1.0       ║");
        log.info("║     Starting up...                                   ║");
        log.info("╚══════════════════════════════════════════════════════╝");

        // 1. Initialise HikariCP connection pool (warms up MIN_IDLE connections)
        try {
            DatabaseConfig.getDataSource();
            log.info("[AppLifecycleListener] HikariCP pool initialised.");
        } catch (Exception e) {
            log.error("[AppLifecycleListener] FATAL: Failed to initialise DB pool. " +
                      "Check MySQL is running and credentials are correct.", e);
            // Don't throw — servlet container will handle gracefully
        }

        // 2. Start the AlertService inventory poller + SSE broadcaster
        AlertService.getInstance().start();
        log.info("[AppLifecycleListener] AlertService started.");

        log.info("[AppLifecycleListener] Startup complete.");
    }

    @Override
    public void contextDestroyed(ServletContextEvent sce) {
        log.info("[AppLifecycleListener] Shutting down RaktShak...");

        // 1. Stop AlertService (stops the poller thread, frees SSE clients)
        AlertService.getInstance().stop();

        // 2. Close HikariCP pool (waits for active connections to complete)
        DatabaseConfig.shutdown();

        log.info("[AppLifecycleListener] Shutdown complete. Goodbye.");
    }
}
