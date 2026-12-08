package com.raktshak.model;

import java.time.LocalDateTime;

/** Blood request raised by a hospital. Maps to blood_requests table. */
public class BloodRequest {

    public enum UrgencyLevel { CRITICAL, URGENT, ROUTINE }
    public enum Status       { PENDING, MATCHING, FULFILLED, CANCELLED, EXPIRED }

    private long          requestId;
    private int           hospitalId;
    private String        hospitalName;   // Joined field for display
    private String        bloodType;
    private String        component;
    private int           unitsNeeded;
    private UrgencyLevel  urgencyLevel;
    private Status        status;
    private double        radiusKm;
    private String        notes;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime fulfilledAt;

    // Transient: age in minutes, computed from createdAt
    private long          ageMinutes;

    public BloodRequest() {}

    // ── Getters & Setters ────────────────────────────────────────────────────
    public long          getRequestId()               { return requestId; }
    public void          setRequestId(long id)        { this.requestId = id; }

    public int           getHospitalId()              { return hospitalId; }
    public void          setHospitalId(int hid)       { this.hospitalId = hid; }

    public String        getHospitalName()            { return hospitalName; }
    public void          setHospitalName(String hn)   { this.hospitalName = hn; }

    public String        getBloodType()               { return bloodType; }
    public void          setBloodType(String bt)      { this.bloodType = bt; }

    public String        getComponent()               { return component; }
    public void          setComponent(String c)       { this.component = c; }

    public int           getUnitsNeeded()             { return unitsNeeded; }
    public void          setUnitsNeeded(int u)        { this.unitsNeeded = u; }

    public UrgencyLevel  getUrgencyLevel()            { return urgencyLevel; }
    public void          setUrgencyLevel(UrgencyLevel u) { this.urgencyLevel = u; }

    public Status        getStatus()                  { return status; }
    public void          setStatus(Status s)          { this.status = s; }

    public double        getRadiusKm()                { return radiusKm; }
    public void          setRadiusKm(double r)        { this.radiusKm = r; }

    public String        getNotes()                   { return notes; }
    public void          setNotes(String n)           { this.notes = n; }

    public LocalDateTime getCreatedAt()               { return createdAt; }
    public void          setCreatedAt(LocalDateTime t){ this.createdAt = t; }

    public LocalDateTime getUpdatedAt()               { return updatedAt; }
    public void          setUpdatedAt(LocalDateTime t){ this.updatedAt = t; }

    public LocalDateTime getFulfilledAt()             { return fulfilledAt; }
    public void          setFulfilledAt(LocalDateTime t){ this.fulfilledAt = t; }

    public long          getAgeMinutes()              { return ageMinutes; }
    public void          setAgeMinutes(long m)        { this.ageMinutes = m; }
}
