-- =============================================================================
-- RaktShak Blood Bank Management System
-- Database Triggers & Audit Logging
-- File: 04_triggers.sql
-- =============================================================================
-- PURPOSE: Two audit/automation triggers.
--   1. AFTER UPDATE on inventory → insert into inventory_audit_log
--   2. AFTER UPDATE on inventory → auto-mark blood_requests as FULFILLED
--      when units become sufficient (optional automation, disable if doing
--      this in Java service layer instead)
-- =============================================================================

USE raktshak;

-- =============================================================================
-- TABLE: inventory_audit_log
-- =============================================================================
-- Immutable audit trail of every inventory change.
-- Used for: historical trends, debugging, compliance (NBTC reporting).
-- =============================================================================
CREATE TABLE IF NOT EXISTS inventory_audit_log (
    log_id          BIGINT          UNSIGNED NOT NULL AUTO_INCREMENT,
    inventory_id    BIGINT          UNSIGNED NOT NULL,
    hospital_id     INT             UNSIGNED NOT NULL,
    blood_type      VARCHAR(4)      NOT NULL,
    component       VARCHAR(6)      NOT NULL,
    old_units       SMALLINT        NOT NULL,
    new_units       SMALLINT        NOT NULL,
    delta           SMALLINT        NOT NULL COMMENT 'new_units - old_units',
    changed_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP,
    changed_by      VARCHAR(50)     NULL     COMMENT 'hospital username or system process',

    PRIMARY KEY (log_id),
    INDEX idx_audit_hospital_time (hospital_id, changed_at),
    INDEX idx_audit_inventory (inventory_id, changed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='Immutable audit log for all inventory changes.';

-- =============================================================================
-- TRIGGER 1: trg_inventory_audit
-- =============================================================================
-- After any inventory row update, record the change in audit log.
-- NOTE: `changed_by` is set from @current_user session variable.
--       Java service should: SET @current_user = 'hospital_3'; before UPDATE.
-- =============================================================================
DROP TRIGGER IF EXISTS trg_inventory_audit;
DELIMITER //
CREATE TRIGGER trg_inventory_audit
    AFTER UPDATE ON inventory
    FOR EACH ROW
BEGIN
    -- Only log if units_available actually changed
    IF OLD.units_available != NEW.units_available THEN
        INSERT INTO inventory_audit_log (
            inventory_id,
            hospital_id,
            blood_type,
            component,
            old_units,
            new_units,
            delta,
            changed_at,
            changed_by
        ) VALUES (
            NEW.id,
            NEW.hospital_id,
            NEW.blood_type,
            NEW.component,
            OLD.units_available,
            NEW.units_available,
            NEW.units_available - OLD.units_available,
            NOW(),
            @current_hospital_user  -- Set this session variable before UPDATE in Java
        );
    END IF;
END //
DELIMITER ;

-- =============================================================================
-- TRIGGER 2: trg_inventory_insert_audit
-- =============================================================================
-- When initial inventory is inserted (e.g., new blood delivery), log it too.
-- =============================================================================
DROP TRIGGER IF EXISTS trg_inventory_insert_audit;
DELIMITER //
CREATE TRIGGER trg_inventory_insert_audit
    AFTER INSERT ON inventory
    FOR EACH ROW
BEGIN
    INSERT INTO inventory_audit_log (
        inventory_id,
        hospital_id,
        blood_type,
        component,
        old_units,
        new_units,
        delta,
        changed_at,
        changed_by
    ) VALUES (
        NEW.id,
        NEW.hospital_id,
        NEW.blood_type,
        NEW.component,
        0,                  -- No prior value on insert
        NEW.units_available,
        NEW.units_available,
        NOW(),
        COALESCE(@current_hospital_user, 'DATA_LOAD')
    );
END //
DELIMITER ;

-- =============================================================================
-- VERIFICATION
-- =============================================================================
SHOW TRIGGERS FROM raktshak;

-- After running load_data.sql, verify audit log captured the INSERTs:
-- SELECT COUNT(*) FROM inventory_audit_log;  -- Should be 1600 (from bulk load)
