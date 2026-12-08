package com.raktshak.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * DatabaseConfig — singleton HikariCP connection pool.
 *
 * Design decisions (based on HikariCP author recommendations):
 *   - Fixed-size pool: minimum-idle == maximum-pool-size == 30
 *     Prevents connection creation latency spikes under load.
 *   - connection-timeout: 3000ms — fail fast, prevent thread pile-up
 *   - max-lifetime: 1,800,000ms (30 min) — shorter than MySQL's
 *     default wait_timeout (8 hours) to prevent stale-connection errors
 *   - leak-detection-threshold: 30,000ms — log stack trace if connection
 *     held > 30s (catches unclosed ResultSets in development)
 *
 * Configuration source priority:
 *   1. System properties (-Draktshak.db.url=...)
 *   2. Environment variables (RAKTSHAK_DB_URL=...)
 *   3. Hard-coded defaults (local dev)
 */
public final class DatabaseConfig {

    private static final Logger log = LoggerFactory.getLogger(DatabaseConfig.class);

    // Singleton — volatile for double-checked locking
    private static volatile HikariDataSource dataSource;
    private static final Object LOCK = new Object();

    // ── Configuration Constants ──────────────────────────────────────────────
    private static final int    MAX_POOL_SIZE           = 30;
    private static final int    MIN_IDLE                = 30;    // Fixed-size pool
    private static final long   CONNECTION_TIMEOUT_MS   = 3_000L;
    private static final long   MAX_LIFETIME_MS         = 1_800_000L; // 30 min
    private static final long   IDLE_TIMEOUT_MS         = 600_000L;   // 10 min
    private static final long   LEAK_DETECTION_MS       = 30_000L;    // 30 sec
    private static final long   KEEPALIVE_TIME_MS       = 60_000L;    // 1 min
    private static final String POOL_NAME               = "RaktShak-Pool";

    // ── Default Connection Parameters (override via system/env) ─────────────
    private static final String DEFAULT_JDBC_URL =
        "jdbc:mysql://localhost:3306/raktshak" +
        "?useSSL=false" +
        "&allowLocalInfile=true" +       // Required for LOAD DATA LOCAL INFILE
        "&serverTimezone=UTC" +
        "&useUnicode=true" +
        "&characterEncoding=UTF-8" +
        "&rewriteBatchedStatements=true"+ // Significant perf gain for batch INSERTs
        "&cachePrepStmts=true" +
        "&prepStmtCacheSize=500" +        // Cache 500 prepared statements per connection
        "&prepStmtCacheSqlLimit=4096" +   // Max SQL length to cache
        "&useServerPrepStmts=true" +      // Use server-side prepared statements
        "&autoReconnect=false";           // Never auto-reconnect — let pool handle it

    private static final String DEFAULT_USER     = "raktshak_user";
    private static final String DEFAULT_PASSWORD = "password";

    // Private constructor — static utility class
    private DatabaseConfig() {}

    /**
     * Returns the singleton DataSource. Thread-safe via double-checked locking.
     * Initialises the pool on first call.
     */
    public static DataSource getDataSource() {
        if (dataSource == null) {
            synchronized (LOCK) {
                if (dataSource == null) {
                    dataSource = buildPool();
                }
            }
        }
        return dataSource;
    }

    /**
     * Convenience method: get a connection from the pool.
     * IMPORTANT: Always use try-with-resources to ensure the connection
     * is returned to the pool after use.
     *
     * Usage:
     *   try (Connection conn = DatabaseConfig.getConnection()) {
     *       // ... JDBC operations
     *   }  // conn.close() here returns it to HikariCP pool, not actual close
     */
    public static Connection getConnection() throws SQLException {
        return getDataSource().getConnection();
    }

    /**
     * Gracefully shuts down the pool. Called by AppLifecycleListener on undeploy.
     */
    public static void shutdown() {
        if (dataSource != null && !dataSource.isClosed()) {
            log.info("[DatabaseConfig] Shutting down HikariCP pool '{}'...", POOL_NAME);
            dataSource.close();
            dataSource = null;
            log.info("[DatabaseConfig] Pool shut down successfully.");
        }
    }

    // ── Private pool builder ─────────────────────────────────────────────────
    private static HikariDataSource buildPool() {
        String jdbcUrl  = resolveConfig("raktshak.db.url",      "RAKTSHAK_DB_URL",      DEFAULT_JDBC_URL);
        String user     = resolveConfig("raktshak.db.user",     "RAKTSHAK_DB_USER",     DEFAULT_USER);
        String password = resolveConfig("raktshak.db.password", "RAKTSHAK_DB_PASSWORD", DEFAULT_PASSWORD);

        HikariConfig cfg = new HikariConfig();
        cfg.setPoolName(POOL_NAME);
        cfg.setJdbcUrl(jdbcUrl);
        cfg.setUsername(user);
        cfg.setPassword(password);
        cfg.setDriverClassName("com.mysql.cj.jdbc.Driver");

        // Pool sizing — fixed size for predictable latency
        cfg.setMaximumPoolSize(MAX_POOL_SIZE);
        cfg.setMinimumIdle(MIN_IDLE);

        // Timeout settings
        cfg.setConnectionTimeout(CONNECTION_TIMEOUT_MS);
        cfg.setIdleTimeout(IDLE_TIMEOUT_MS);
        cfg.setMaxLifetime(MAX_LIFETIME_MS);
        cfg.setKeepaliveTime(KEEPALIVE_TIME_MS);

        // Development safety: log leaked connections
        cfg.setLeakDetectionThreshold(LEAK_DETECTION_MS);

        // Connection test query (lightweight, avoids full ping)
        cfg.setConnectionTestQuery("SELECT 1");
        cfg.setValidationTimeout(2_000L);

        // MySQL performance properties
        cfg.addDataSourceProperty("cachePrepStmts",          "true");
        cfg.addDataSourceProperty("prepStmtCacheSize",       "500");
        cfg.addDataSourceProperty("prepStmtCacheSqlLimit",   "4096");
        cfg.addDataSourceProperty("useServerPrepStmts",      "true");
        cfg.addDataSourceProperty("rewriteBatchedStatements","true");

        log.info("[DatabaseConfig] Initialising HikariCP pool '{}' → {} (pool size: {}/{})",
            POOL_NAME, jdbcUrl, MIN_IDLE, MAX_POOL_SIZE);

        HikariDataSource ds = new HikariDataSource(cfg);
        log.info("[DatabaseConfig] Pool ready. Active connections: {}", ds.getHikariPoolMXBean().getActiveConnections());
        return ds;
    }

    /**
     * Config resolution: system property → environment variable → default.
     */
    private static String resolveConfig(String sysProp, String envVar, String defaultValue) {
        String val = System.getProperty(sysProp);
        if (val != null && !val.isBlank()) return val;
        val = System.getenv(envVar);
        if (val != null && !val.isBlank()) return val;
        return defaultValue;
    }
}
