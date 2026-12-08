-- =============================================================================
-- RaktShak Blood Bank Management System
-- Analytical & Dashboard Views
-- File: 03_views.sql
-- =============================================================================
-- These views encode complex query logic into reusable, named objects.
-- The Java DAO layer can SELECT from views for common dashboard queries.
-- =============================================================================

USE raktshak;

-- =============================================================================
-- VIEW 1: v_critical_inventory
-- =============================================================================
-- Returns all inventory slots currently below their critical threshold.
-- Used by AlertService to determine which hospitals/types to alert.
-- Thresholds:
--   WB   < 5  units
--   PRBC < 5  units
--   PLT  < 3  units
--   FFP  < 8  units
-- =============================================================================
CREATE OR REPLACE VIEW v_critical_inventory AS
SELECT
    i.id,
    i.hospital_id,
    h.name          AS hospital_name,
    h.locality,
    h.location      AS hospital_location,
    i.blood_type,
    i.component,
    i.units_available,
    CASE i.component
        WHEN 'PLT'  THEN 3
        WHEN 'FFP'  THEN 8
        ELSE 5
    END             AS critical_threshold,
    i.last_updated
FROM inventory i
INNER JOIN hospitals h ON h.id = i.hospital_id
WHERE h.is_active = 1
  AND (
      (i.component IN ('WB', 'PRBC') AND i.units_available < 5)
   OR (i.component = 'PLT'           AND i.units_available < 3)
   OR (i.component = 'FFP'           AND i.units_available < 8)
  )
ORDER BY i.units_available ASC, h.name ASC;

-- =============================================================================
-- VIEW 2: v_eligible_donors
-- =============================================================================
-- Returns all donors currently eligible to donate (pre-filtered for speed).
-- The is_eligible flag is refreshed nightly by the stored procedure.
-- =============================================================================
CREATE OR REPLACE VIEW v_eligible_donors AS
SELECT
    d.id,
    d.name,
    d.blood_type,
    d.latitude,
    d.longitude,
    d.location,
    d.contact_number,
    d.weight_kg,
    d.hemoglobin_g_dl,
    d.last_donated_date,
    COALESCE(DATEDIFF(CURDATE(), d.last_donated_date), 9999) AS days_since_donation
FROM donors d
WHERE d.is_active = 1
  AND d.is_eligible = 1;

-- =============================================================================
-- VIEW 3: v_hospital_inventory_summary
-- =============================================================================
-- Per-hospital inventory summary with health status for the dashboard grid.
-- Status: CRITICAL | LOW | MODERATE | HEALTHY
-- =============================================================================
CREATE OR REPLACE VIEW v_hospital_inventory_summary AS
SELECT
    h.id            AS hospital_id,
    h.name          AS hospital_name,
    h.locality,
    i.blood_type,
    i.component,
    i.units_available,
    i.version,
    i.last_updated,
    CASE
        WHEN i.component IN ('WB', 'PRBC') AND i.units_available = 0  THEN 'EMPTY'
        WHEN i.component IN ('WB', 'PRBC') AND i.units_available < 5  THEN 'CRITICAL'
        WHEN i.component IN ('WB', 'PRBC') AND i.units_available < 15 THEN 'LOW'
        WHEN i.component IN ('WB', 'PRBC') AND i.units_available < 30 THEN 'MODERATE'
        WHEN i.component = 'PLT'           AND i.units_available = 0  THEN 'EMPTY'
        WHEN i.component = 'PLT'           AND i.units_available < 3  THEN 'CRITICAL'
        WHEN i.component = 'PLT'           AND i.units_available < 7  THEN 'LOW'
        WHEN i.component = 'PLT'           AND i.units_available < 12 THEN 'MODERATE'
        WHEN i.component = 'FFP'           AND i.units_available = 0  THEN 'EMPTY'
        WHEN i.component = 'FFP'           AND i.units_available < 8  THEN 'CRITICAL'
        WHEN i.component = 'FFP'           AND i.units_available < 25 THEN 'LOW'
        WHEN i.component = 'FFP'           AND i.units_available < 50 THEN 'MODERATE'
        ELSE 'HEALTHY'
    END             AS stock_status
FROM hospitals h
INNER JOIN inventory i ON i.hospital_id = h.id
WHERE h.is_active = 1
ORDER BY h.id, i.blood_type, i.component;

-- =============================================================================
-- VIEW 4: v_active_requests
-- =============================================================================
-- All pending or in-matching blood requests, enriched with hospital info.
-- Used by the dashboard active requests panel.
-- =============================================================================
CREATE OR REPLACE VIEW v_active_requests AS
SELECT
    r.request_id,
    r.hospital_id,
    h.name          AS hospital_name,
    h.locality,
    r.blood_type,
    r.component,
    r.units_needed,
    r.urgency_level,
    r.status,
    r.radius_km,
    r.notes,
    r.created_at,
    TIMESTAMPDIFF(MINUTE, r.created_at, NOW()) AS age_minutes
FROM blood_requests r
INNER JOIN hospitals h ON h.id = r.hospital_id
WHERE r.status IN ('PENDING', 'MATCHING')
ORDER BY
    FIELD(r.urgency_level, 'CRITICAL', 'URGENT', 'ROUTINE'),
    r.created_at ASC;

-- =============================================================================
-- VIEW 5: v_inventory_dashboard
-- =============================================================================
-- Aggregated counts per hospital: total critical slots, total healthy slots.
-- Used for the dashboard summary cards.
-- =============================================================================
CREATE OR REPLACE VIEW v_inventory_dashboard AS
SELECT
    h.id            AS hospital_id,
    h.name          AS hospital_name,
    h.locality,
    COUNT(*)        AS total_slots,
    SUM(CASE
        WHEN (i.component IN ('WB','PRBC') AND i.units_available < 5)
          OR (i.component = 'PLT'          AND i.units_available < 3)
          OR (i.component = 'FFP'          AND i.units_available < 8)
        THEN 1 ELSE 0
    END)            AS critical_slots,
    SUM(CASE
        WHEN (i.component IN ('WB','PRBC') AND i.units_available >= 30)
          OR (i.component = 'PLT'          AND i.units_available >= 12)
          OR (i.component = 'FFP'          AND i.units_available >= 50)
        THEN 1 ELSE 0
    END)            AS healthy_slots,
    SUM(i.units_available) AS total_units
FROM hospitals h
INNER JOIN inventory i ON i.hospital_id = h.id
WHERE h.is_active = 1
GROUP BY h.id, h.name, h.locality
ORDER BY critical_slots DESC, h.name ASC;
