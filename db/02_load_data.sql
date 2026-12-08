-- =============================================================================
-- RaktShak Blood Bank Management System
-- Data Loading Scripts
-- File: 02_load_data.sql
-- =============================================================================
-- PURPOSE: Bulk-load the 3 generated CSV files into MySQL.
--
-- PREREQUISITES:
--   1. Run 01_schema.sql first.
--   2. The CSV files must be accessible by the MySQL server process.
--      On Windows: Place CSVs in MySQL's secure_file_priv directory.
--      Find the path with: SHOW VARIABLES LIKE 'secure_file_priv';
--   3. If secure_file_priv is empty (""), no restriction (local dev only).
--   4. On production, use 'mysqlimport' CLI or application-layer bulk insert.
--
-- ALTERNATIVE (if LOAD DATA INFILE is restricted):
--   Use the Python bulk insert script: load_data_python.py (see below)
-- =============================================================================

USE raktshak;

-- Check your secure_file_priv path first:
-- SHOW VARIABLES LIKE 'secure_file_priv';

-- IMPORTANT: Update the file paths below to match your directory where CSV files are saved.
-- On Linux / Production: typically '/var/lib/mysql-files/'
-- Example: 'hospitals.csv' or '/path/to/raktshak/hospitals.csv'

-- =============================================================================
-- STEP 1: Load hospitals (50 rows)
-- =============================================================================
-- CSV fields: id, name, latitude, longitude, contact_info, locality, password_hash
-- We compute the POINT(longitude, latitude) geometry on INSERT.
-- SRID 4326: note the argument order is POINT(longitude, latitude) in WKT
-- =============================================================================
LOAD DATA LOCAL INFILE 'hospitals.csv'
INTO TABLE hospitals
FIELDS TERMINATED BY ','
OPTIONALLY ENCLOSED BY '"'
LINES TERMINATED BY '\r\n'
IGNORE 1 ROWS
(id, name, latitude, longitude, contact_info, locality, password_hash)
SET
    -- ST_GeomFromText('POINT(lon lat)', srid) — WKT format is X Y = lon lat
    location = ST_GeomFromText(CONCAT('POINT(', longitude, ' ', latitude, ')'), 4326),
    is_active = 1,
    created_at = NOW(),
    updated_at = NOW();

SELECT ROW_COUNT() AS hospitals_loaded;

-- =============================================================================
-- STEP 2: Create hospital_users from hospitals table
-- =============================================================================
-- Username = 'hospital_' + id, password_hash already in hospitals table
-- =============================================================================
INSERT IGNORE INTO hospital_users (hospital_id, username, password_hash)
SELECT id,
       CONCAT('hospital_', id) AS username,
       password_hash
FROM hospitals;

SELECT ROW_COUNT() AS hospital_users_created;

-- =============================================================================
-- STEP 3: Load donors (15,000 rows)
-- =============================================================================
-- CSV fields: id, name, blood_type, latitude, longitude, contact_number,
--             weight_kg, hemoglobin_g_dl, last_donated_date, is_active, is_eligible
-- NULL handling: empty string → NULL for last_donated_date
-- =============================================================================
LOAD DATA LOCAL INFILE 'donors.csv'
INTO TABLE donors
FIELDS TERMINATED BY ','
OPTIONALLY ENCLOSED BY '"'
LINES TERMINATED BY '\r\n'
IGNORE 1 ROWS
(id, name, blood_type, latitude, longitude, contact_number,
 weight_kg, hemoglobin_g_dl, @last_donated_raw, is_active, is_eligible)
SET
    location = ST_GeomFromText(CONCAT('POINT(', longitude, ' ', latitude, ')'), 4326),
    last_donated_date = NULLIF(TRIM(@last_donated_raw), ''),
    created_at = NOW(),
    updated_at = NOW();

SELECT ROW_COUNT() AS donors_loaded;

-- =============================================================================
-- STEP 4: Load inventory (1,600 rows)
-- =============================================================================
-- CSV fields: hospital_id, blood_type, component, units_available, version, last_updated
-- =============================================================================
LOAD DATA LOCAL INFILE 'inventory.csv'
INTO TABLE inventory
FIELDS TERMINATED BY ','
OPTIONALLY ENCLOSED BY '"'
LINES TERMINATED BY '\r\n'
IGNORE 1 ROWS
(hospital_id, blood_type, component, units_available, version, last_updated);

SELECT ROW_COUNT() AS inventory_rows_loaded;

-- =============================================================================
-- STEP 5: Verification Queries
-- =============================================================================
SELECT 'hospitals'      AS table_name, COUNT(*) AS row_count FROM hospitals
UNION ALL
SELECT 'donors'         AS table_name, COUNT(*) AS row_count FROM donors
UNION ALL
SELECT 'inventory'      AS table_name, COUNT(*) AS row_count FROM inventory
UNION ALL
SELECT 'hospital_users' AS table_name, COUNT(*) AS row_count FROM hospital_users;

-- Verify blood type distribution
SELECT blood_type,
       COUNT(*) AS count,
       ROUND(COUNT(*) * 100.0 / (SELECT COUNT(*) FROM donors), 1) AS pct
FROM donors
GROUP BY blood_type
ORDER BY count DESC;

-- Verify critical stock alerts (inventory < threshold)
SELECT component,
       COUNT(*) AS critical_slots,
       ROUND(COUNT(*) * 100.0 / (SELECT COUNT(*) FROM inventory WHERE inventory.component = i.component), 1) AS pct
FROM inventory i
WHERE (component = 'WB'   AND units_available < 5)
   OR (component = 'PRBC' AND units_available < 5)
   OR (component = 'PLT'  AND units_available < 3)
   OR (component = 'FFP'  AND units_available < 8)
GROUP BY component;

-- Verify spatial index on donors (should show sidx_donors_location in 'key' column)
-- EXPLAIN SELECT id, name FROM donors
-- WHERE MBRContains(
--     ST_Buffer(ST_GeomFromText('POINT(72.9 19.1)', 4326), 0.09),
--     location
-- );

-- =============================================================================
-- ELIGIBILITY REFRESH PROCEDURE
-- =============================================================================
-- Run this stored procedure nightly (via MySQL Event Scheduler or cron)
-- to refresh the is_eligible denormalized column as donation windows expire.
-- =============================================================================
DELIMITER //

CREATE PROCEDURE IF NOT EXISTS refresh_donor_eligibility()
BEGIN
    UPDATE donors
    SET
        is_eligible = (
            is_active = 1
            AND weight_kg >= 45.0
            AND hemoglobin_g_dl >= 12.5
            AND (
                last_donated_date IS NULL
                OR DATEDIFF(CURDATE(), last_donated_date) >= 56
            )
        ),
        updated_at = NOW()
    WHERE 1 = 1;

    SELECT ROW_COUNT() AS donors_refreshed, NOW() AS refreshed_at;
END //

DELIMITER ;

-- Execute eligibility refresh immediately after data load
CALL refresh_donor_eligibility();

-- =============================================================================
-- OPTIONAL: MySQL Event Scheduler — Nightly Eligibility Refresh
-- =============================================================================
-- Enable the event scheduler (run as root):
-- SET GLOBAL event_scheduler = ON;
--
-- CREATE EVENT IF NOT EXISTS evt_refresh_eligibility
--     ON SCHEDULE EVERY 1 DAY
--     STARTS (TIMESTAMP(CURDATE()) + INTERVAL 1 DAY + INTERVAL 2 HOUR)  -- 02:00 AM daily
--     DO CALL refresh_donor_eligibility();
