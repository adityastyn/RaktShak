package com.raktshak.model;

import java.time.LocalDateTime;

/**
 * Hospital entity — maps 1:1 to the hospitals table.
 * location (POINT SRID 4326) is stored as lat/lon doubles;
 * geometry serialization is handled in the DAO layer.
 */
public class Hospital {

    private int           id;
    private String        name;
    private String        locality;
    private double        latitude;
    private double        longitude;
    private String        contactInfo;
    private boolean       isActive;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    // ── Constructors ─────────────────────────────────────────────────────────
    public Hospital() {}

    public Hospital(int id, String name, String locality,
                    double latitude, double longitude,
                    String contactInfo, boolean isActive) {
        this.id          = id;
        this.name        = name;
        this.locality    = locality;
        this.latitude    = latitude;
        this.longitude   = longitude;
        this.contactInfo = contactInfo;
        this.isActive    = isActive;
    }

    // ── Getters & Setters ────────────────────────────────────────────────────
    public int           getId()          { return id; }
    public void          setId(int id)    { this.id = id; }

    public String        getName()                  { return name; }
    public void          setName(String name)       { this.name = name; }

    public String        getLocality()              { return locality; }
    public void          setLocality(String l)      { this.locality = l; }

    public double        getLatitude()              { return latitude; }
    public void          setLatitude(double lat)    { this.latitude = lat; }

    public double        getLongitude()             { return longitude; }
    public void          setLongitude(double lon)   { this.longitude = lon; }

    public String        getContactInfo()           { return contactInfo; }
    public void          setContactInfo(String c)   { this.contactInfo = c; }

    public boolean       isActive()                 { return isActive; }
    public void          setActive(boolean a)       { this.isActive = a; }

    public LocalDateTime getCreatedAt()             { return createdAt; }
    public void          setCreatedAt(LocalDateTime t) { this.createdAt = t; }

    public LocalDateTime getUpdatedAt()             { return updatedAt; }
    public void          setUpdatedAt(LocalDateTime t) { this.updatedAt = t; }

    @Override
    public String toString() {
        return "Hospital{id=" + id + ", name='" + name + "', locality='" + locality + "'}";
    }
}
