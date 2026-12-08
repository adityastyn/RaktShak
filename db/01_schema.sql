-- =============================================================================
-- RaktShak Blood Bank Management System
-- MySQL Database Schema
-- File: 01_schema.sql
-- =============================================================================
-- TARGET: MySQL 8.0+ with InnoDB engine
-- REQUIREMENTS:
--   - Spatial indexes require: NOT NULL + explicit SRID 4326 (WGS 84)
--   - Optimistic locking via `version` column (CAS updates in Java)
--   - Row-level locking for inventory decrements (SELECT ... FOR UPDATE)
--   - All timestamps in UTC
-- =============================================================================

-- ─── Database Setup ──────────────────────────────────────────────────────────
CREATE DATABASE IF NOT EXISTS raktshak
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE raktshak;

-- Enable strict mode and timezone (run as DB admin if needed)
-- SET GLOBAL time_zone = '+00:00';
-- SET GLOBAL sql_mode = 'STRICT_ALL_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE,ERROR_FOR_DIVISION_BY_ZERO';

-- =============================================================================
-- TABLE 1: hospitals
-- =============================================================================
-- Stores the 50 hospital nodes (blood bank centers).
-- Geospatial column uses POINT SRID 4326 (WGS 84 / GPS standard).
-- SPATIAL INDEX is R-tree and requires: NOT NULL + same SRID on all values.
-- =============================================================================
CREATE TABLE IF NOT EXISTS hospitals (
    id              INT             UNSIGNED NOT NULL AUTO_INCREMENT,
    name            VARCHAR(150)    NOT NULL,
    locality        VARCHAR(100)    NOT NULL DEFAULT '',
    latitude        DECIMAL(10, 6)  NOT NULL,
    longitude       DECIMAL(10, 6)  NOT NULL,
    -- POINT column with explicit SRID 4326 for GPS (WGS 84)
    -- NOT NULL is MANDATORY for SPATIAL INDEX to be used by the optimizer
    location        POINT           NOT NULL SRID 4326
                    COMMENT 'Computed from latitude/longitude. SRID 4326 = WGS 84',
    contact_info    VARCHAR(255)    NOT NULL DEFAULT '',
    password_hash   CHAR(64)        NOT NULL COMMENT 'SHA-256 of plain password. Use BCrypt in prod.',
    is_active       TINYINT(1)      NOT NULL DEFAULT 1,
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,

    PRIMARY KEY (id),
    UNIQUE KEY uk_hospitals_name (name),
    -- SPATIAL INDEX for radius-based hospital proximity queries
    SPATIAL INDEX sidx_hospitals_location (location),
    INDEX idx_hospitals_locality (locality)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='Hospital nodes (blood bank centers). 50 records. Spatial-indexed.';

-- =============================================================================
-- TABLE 2: donors
-- =============================================================================
-- 15,000 donor records with geospatial location for radius matching.
-- is_eligible is a denormalized pre-computed flag for fast filtering.
-- =============================================================================
CREATE TABLE IF NOT EXISTS donors (
    id                  INT             UNSIGNED NOT NULL AUTO_INCREMENT,
    name                VARCHAR(100)    NOT NULL,
    blood_type          ENUM('B+','O+','A+','AB+','O-','B-','A-','AB-') NOT NULL
                        COMMENT 'Mumbai distribution: B+ most common (31.5%)',
    latitude            DECIMAL(10, 6)  NOT NULL,
    longitude           DECIMAL(10, 6)  NOT NULL,
    -- POINT with SRID 4326: mandatory for SPATIAL INDEX utilization
    location            POINT           NOT NULL SRID 4326,
    contact_number      VARCHAR(15)     NOT NULL,
    weight_kg           DECIMAL(5, 1)   NOT NULL DEFAULT 0.0,
    hemoglobin_g_dl     DECIMAL(4, 1)   NOT NULL DEFAULT 0.0,
    last_donated_date   DATE            NULL
                        COMMENT 'NULL = first-time donor, always eligible on this field',
    is_active           TINYINT(1)      NOT NULL DEFAULT 1
                        COMMENT '0 = temporarily deferred/inactive',
    -- Denormalized eligibility: updated by scheduled job or trigger
    -- Criteria: is_active=1 AND weight>=45 AND hb>=12.5 AND (last_donated_date IS NULL OR last_donated_date <= CURDATE()-56)
    is_eligible         TINYINT(1)      NOT NULL DEFAULT 0
                        COMMENT 'Pre-computed NBTC eligibility flag. Recalculated nightly.',
    created_at          DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,

    PRIMARY KEY (id),
    -- SPATIAL INDEX: The key index for the Haversine bounding-box pre-filter
    SPATIAL INDEX sidx_donors_location (location),
    -- Composite index for blood type + eligibility filtering (most common query pattern)
    INDEX idx_donors_blood_eligible (blood_type, is_eligible, is_active),
    -- Index for eligibility refresh jobs
    INDEX idx_donors_last_donated (last_donated_date),
    INDEX idx_donors_active (is_active)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='Donor registry. 15,000 records. Spatially indexed for radius queries.';

-- =============================================================================
-- TABLE 3: inventory
-- =============================================================================
-- Tracks blood unit counts per hospital per blood type per component.
-- Concurrency Strategy:
--   1. Optimistic locking: `version` column incremented on each update.
--      Java service does: UPDATE ... SET units=units-N, version=version+1
--                         WHERE hospital_id=? AND blood_type=? AND component=? AND version=?
--      If 0 rows affected → conflict detected → retry or reject.
--   2. Pessimistic locking (for emergencies): SELECT ... FOR UPDATE
-- =============================================================================
CREATE TABLE IF NOT EXISTS inventory (
    id              BIGINT          UNSIGNED NOT NULL AUTO_INCREMENT,
    hospital_id     INT             UNSIGNED NOT NULL,
    blood_type      ENUM('B+','O+','A+','AB+','O-','B-','A-','AB-') NOT NULL,
    component       ENUM('WB','PRBC','PLT','FFP') NOT NULL
                    COMMENT 'WB=Whole Blood, PRBC=Packed RBC, PLT=Platelets, FFP=Fresh Frozen Plasma',
    units_available SMALLINT        UNSIGNED NOT NULL DEFAULT 0,
    -- version: optimistic locking counter. Start at 0, increment on every write.
    version         INT             UNSIGNED NOT NULL DEFAULT 0,
    last_updated    DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,

    PRIMARY KEY (id),
    -- Unique composite: one row per hospital + blood_type + component
    UNIQUE KEY uk_inventory_slot (hospital_id, blood_type, component),
    -- FK: cascades delete if hospital is removed
    CONSTRAINT fk_inventory_hospital
        FOREIGN KEY (hospital_id) REFERENCES hospitals(id) ON DELETE CASCADE ON UPDATE CASCADE,
    -- Index for critical stock monitoring queries (threshold alerts)
    INDEX idx_inventory_units (hospital_id, units_available),
    -- Index for component-based queries (e.g., "all PLT across all hospitals")
    INDEX idx_inventory_component (component, blood_type, units_available)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='Blood inventory per hospital per type per component. Optimistic locking via version column.';

-- =============================================================================
-- TABLE 4: blood_requests
-- =============================================================================
-- Tracks incoming blood requests from hospitals.
-- urgency_level: CRITICAL (< 2 hours), URGENT (< 24 hours), ROUTINE (> 24 hours)
-- =============================================================================
CREATE TABLE IF NOT EXISTS blood_requests (
    request_id      BIGINT          UNSIGNED NOT NULL AUTO_INCREMENT,
    hospital_id     INT             UNSIGNED NOT NULL,
    blood_type      ENUM('B+','O+','A+','AB+','O-','B-','A-','AB-') NOT NULL,
    component       ENUM('WB','PRBC','PLT','FFP') NOT NULL,
    units_needed    SMALLINT        UNSIGNED NOT NULL DEFAULT 1,
    urgency_level   ENUM('CRITICAL','URGENT','ROUTINE') NOT NULL DEFAULT 'ROUTINE',
    status          ENUM('PENDING','MATCHING','FULFILLED','CANCELLED','EXPIRED')
                    NOT NULL DEFAULT 'PENDING',
    -- radius_km: search radius for donor matching (default 10km)
    radius_km       DECIMAL(5, 1)   NOT NULL DEFAULT 10.0,
    notes           TEXT            NULL,
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    fulfilled_at    DATETIME        NULL,

    PRIMARY KEY (request_id),
    CONSTRAINT fk_requests_hospital
        FOREIGN KEY (hospital_id) REFERENCES hospitals(id) ON DELETE CASCADE ON UPDATE CASCADE,
    -- Dashboard queries: active requests per hospital, sorted by urgency + time
    INDEX idx_requests_hospital_status (hospital_id, status, urgency_level, created_at),
    -- Alert monitoring: find all PENDING/MATCHING requests older than threshold
    INDEX idx_requests_status_created (status, created_at),
    INDEX idx_requests_urgency (urgency_level, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='Blood request log per hospital. Tracks urgency, status, and matching lifecycle.';

-- =============================================================================
-- TABLE 5: match_results
-- =============================================================================
-- Links a blood_request to a set of matched eligible donors.
-- Populated by DonorMatchingService after a match run.
-- =============================================================================
CREATE TABLE IF NOT EXISTS match_results (
    id              BIGINT          UNSIGNED NOT NULL AUTO_INCREMENT,
    request_id      BIGINT          UNSIGNED NOT NULL,
    donor_id        INT             UNSIGNED NOT NULL,
    distance_km     DECIMAL(6, 2)   NOT NULL
                    COMMENT 'Haversine distance from donor to requesting hospital',
    is_contacted    TINYINT(1)      NOT NULL DEFAULT 0,
    is_confirmed    TINYINT(1)      NOT NULL DEFAULT 0,
    matched_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,

    PRIMARY KEY (id),
    UNIQUE KEY uk_match_request_donor (request_id, donor_id),
    CONSTRAINT fk_match_request
        FOREIGN KEY (request_id) REFERENCES blood_requests(request_id) ON DELETE CASCADE,
    CONSTRAINT fk_match_donor
        FOREIGN KEY (donor_id) REFERENCES donors(id) ON DELETE CASCADE,
    INDEX idx_match_distance (request_id, distance_km),
    INDEX idx_match_donor (donor_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='Donor match results per request. Ordered by distance_km ascending.';

-- =============================================================================
-- TABLE 6: hospital_users (Auth)
-- =============================================================================
-- Basic HTTP Auth: one user account per hospital.
-- username = hospital_id (as string), password = SHA-256 hash in CSV seed.
-- =============================================================================
CREATE TABLE IF NOT EXISTS hospital_users (
    id              INT             UNSIGNED NOT NULL AUTO_INCREMENT,
    hospital_id     INT             UNSIGNED NOT NULL,
    username        VARCHAR(50)     NOT NULL,
    password_hash   CHAR(64)        NOT NULL COMMENT 'SHA-256. Upgrade to BCrypt in production.',
    is_active       TINYINT(1)      NOT NULL DEFAULT 1,
    last_login_at   DATETIME        NULL,
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,

    PRIMARY KEY (id),
    UNIQUE KEY uk_users_username (username),
    UNIQUE KEY uk_users_hospital (hospital_id),
    CONSTRAINT fk_users_hospital
        FOREIGN KEY (hospital_id) REFERENCES hospitals(id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='One user account per hospital for Basic HTTP Auth.';

-- =============================================================================
-- SPATIAL INDEX NOTES
-- =============================================================================
-- ST_Distance_Sphere(p1, p2) returns distance in METERS.
-- For bounding box (to trigger SPATIAL INDEX), use MBRContains / ST_Contains.
--
-- EXAMPLE: Find donors within 10km of hospital 1
--
--   -- Get hospital location first
--   SELECT location INTO @h_loc FROM hospitals WHERE id = 1;
--
--   -- Approximate degree offset for 10km at Mumbai latitude (~19°N)
--   -- 1° latitude ≈ 111.32 km, 1° longitude at 19°N ≈ 105.27 km
--   SET @radius_m = 10000;  -- 10km in meters
--
--   -- Stage 1: MBR bounding box (uses SPATIAL INDEX)
--   SELECT d.id, d.name, d.blood_type,
--          ST_Distance_Sphere(d.location, @h_loc) AS dist_m
--   FROM donors d
--   WHERE MBRContains(
--       ST_Buffer(@h_loc, @radius_m / 111320),   -- ~degree offset
--       d.location
--   )
--   AND d.is_eligible = 1
--   -- Stage 2: Precise sphere distance filter (post-index refinement)
--   HAVING dist_m <= @radius_m
--   ORDER BY dist_m ASC;
-- =============================================================================

-- =============================================================================
-- VERIFY SPATIAL INDEX USAGE
-- Run after loading data to confirm index is being used:
-- =============================================================================
-- EXPLAIN SELECT * FROM donors
--   WHERE MBRContains(ST_Buffer(ST_GeomFromText('POINT(72.9 19.1)', 4326), 0.1), location)
--   AND is_eligible = 1;
-- ^ key column should show 'sidx_donors_location', not NULL
-- =============================================================================
