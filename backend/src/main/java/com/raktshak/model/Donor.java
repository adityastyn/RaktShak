package com.raktshak.model;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * Donor entity — maps 1:1 to the donors table.
 * Includes all NBTC eligibility fields (weight, haemoglobin).
 */
public class Donor {

    private int       id;
    private String    name;
    private String    bloodType;
    private double    latitude;
    private double    longitude;
    private String    contactNumber;
    private double    weightKg;
    private double    haemoglobinGDl;
    private LocalDate lastDonatedDate;   // null = first-time donor
    private boolean   isActive;
    private boolean   isEligible;        // pre-computed NBTC flag
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    // Transient: computed by DonorMatchingService, not stored in DB
    private Double distanceKm;

    // ── Constructors ─────────────────────────────────────────────────────────
    public Donor() {}

    // ── Getters & Setters ────────────────────────────────────────────────────
    public int       getId()                    { return id; }
    public void      setId(int id)              { this.id = id; }

    public String    getName()                  { return name; }
    public void      setName(String n)          { this.name = n; }

    public String    getBloodType()             { return bloodType; }
    public void      setBloodType(String bt)    { this.bloodType = bt; }

    public double    getLatitude()              { return latitude; }
    public void      setLatitude(double lat)    { this.latitude = lat; }

    public double    getLongitude()             { return longitude; }
    public void      setLongitude(double lon)   { this.longitude = lon; }

    public String    getContactNumber()         { return contactNumber; }
    public void      setContactNumber(String c) { this.contactNumber = c; }

    public double    getWeightKg()              { return weightKg; }
    public void      setWeightKg(double w)      { this.weightKg = w; }

    public double    getHaemoglobinGDl()        { return haemoglobinGDl; }
    public void      setHaemoglobinGDl(double h){ this.haemoglobinGDl = h; }

    public LocalDate getLastDonatedDate()       { return lastDonatedDate; }
    public void      setLastDonatedDate(LocalDate d) { this.lastDonatedDate = d; }

    public boolean   isActive()                 { return isActive; }
    public void      setActive(boolean a)       { this.isActive = a; }

    public boolean   isEligible()               { return isEligible; }
    public void      setEligible(boolean e)     { this.isEligible = e; }

    public LocalDateTime getCreatedAt()         { return createdAt; }
    public void      setCreatedAt(LocalDateTime t) { this.createdAt = t; }

    public LocalDateTime getUpdatedAt()         { return updatedAt; }
    public void      setUpdatedAt(LocalDateTime t) { this.updatedAt = t; }

    /** Distance from requesting hospital — populated after matching, not stored. */
    public Double    getDistanceKm()            { return distanceKm; }
    public void      setDistanceKm(Double d)    { this.distanceKm = d; }

    @Override
    public String toString() {
        return "Donor{id=" + id + ", name='" + name + "', bloodType='" + bloodType +
               "', eligible=" + isEligible + ", distKm=" + distanceKm + "}";
    }
}
