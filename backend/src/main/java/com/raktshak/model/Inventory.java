package com.raktshak.model;

import java.time.LocalDateTime;

/**
 * Inventory entity — one row per hospital × blood_type × component.
 * Total: 50 hospitals × 8 blood types × 4 components = 1,600 rows.
 *
 * Concurrency strategy:
 *   - version: optimistic locking counter (CAS in InventoryService)
 *   - stockStatus: computed from units_available threshold, NOT stored in DB
 */
public class Inventory {

    // ── Enums ────────────────────────────────────────────────────────────────
    public enum Component { WB, PRBC, PLT, FFP }

    public enum StockStatus { EMPTY, CRITICAL, LOW, MODERATE, HEALTHY }

    // ── Fields ───────────────────────────────────────────────────────────────
    private long          id;
    private int           hospitalId;
    private String        hospitalName;   // joined from hospitals table in some queries
    private String        bloodType;
    private Component     component;
    private int           unitsAvailable;
    private int           version;        // optimistic lock counter
    private LocalDateTime lastUpdated;

    // Transient: computed in service layer
    private StockStatus   stockStatus;
    private int           criticalThreshold;

    // ── Constructors ─────────────────────────────────────────────────────────
    public Inventory() {}

    // ── Getters & Setters ────────────────────────────────────────────────────
    public long          getId()                     { return id; }
    public void          setId(long id)              { this.id = id; }

    public int           getHospitalId()             { return hospitalId; }
    public void          setHospitalId(int hid)      { this.hospitalId = hid; }

    public String        getHospitalName()           { return hospitalName; }
    public void          setHospitalName(String hn)  { this.hospitalName = hn; }

    public String        getBloodType()              { return bloodType; }
    public void          setBloodType(String bt)     { this.bloodType = bt; }

    public Component     getComponent()              { return component; }
    public void          setComponent(Component c)   { this.component = c; }

    public int           getUnitsAvailable()         { return unitsAvailable; }
    public void          setUnitsAvailable(int u)    { this.unitsAvailable = u; }

    public int           getVersion()                { return version; }
    public void          setVersion(int v)           { this.version = v; }

    public LocalDateTime getLastUpdated()            { return lastUpdated; }
    public void          setLastUpdated(LocalDateTime t) { this.lastUpdated = t; }

    public StockStatus   getStockStatus()            { return stockStatus; }
    public void          setStockStatus(StockStatus s) { this.stockStatus = s; }

    public int           getCriticalThreshold()      { return criticalThreshold; }
    public void          setCriticalThreshold(int t) { this.criticalThreshold = t; }

    /**
     * Compute the stock status for this inventory slot.
     * Called after loading from DB to populate the transient stockStatus field.
     */
    public StockStatus computeStatus() {
        if (component == null) return StockStatus.HEALTHY;
        return switch (component) {
            case WB, PRBC -> {
                if (unitsAvailable == 0)  yield StockStatus.EMPTY;
                if (unitsAvailable < 5)   yield StockStatus.CRITICAL;
                if (unitsAvailable < 15)  yield StockStatus.LOW;
                if (unitsAvailable < 30)  yield StockStatus.MODERATE;
                yield StockStatus.HEALTHY;
            }
            case PLT -> {
                if (unitsAvailable == 0)  yield StockStatus.EMPTY;
                if (unitsAvailable < 3)   yield StockStatus.CRITICAL;
                if (unitsAvailable < 7)   yield StockStatus.LOW;
                if (unitsAvailable < 12)  yield StockStatus.MODERATE;
                yield StockStatus.HEALTHY;
            }
            case FFP -> {
                if (unitsAvailable == 0)  yield StockStatus.EMPTY;
                if (unitsAvailable < 8)   yield StockStatus.CRITICAL;
                if (unitsAvailable < 25)  yield StockStatus.LOW;
                if (unitsAvailable < 50)  yield StockStatus.MODERATE;
                yield StockStatus.HEALTHY;
            }
        };
    }

    /** True if this slot is currently below its critical threshold. */
    public boolean isCritical() {
        StockStatus s = computeStatus();
        return s == StockStatus.CRITICAL || s == StockStatus.EMPTY;
    }

    @Override
    public String toString() {
        return "Inventory{hospitalId=" + hospitalId + ", type=" + bloodType +
               ", comp=" + component + ", units=" + unitsAvailable + ", v=" + version + "}";
    }
}
