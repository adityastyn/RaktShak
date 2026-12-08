#!/usr/bin/env python3
"""
=============================================================================
RaktShak Dataset Generator (Mumbai Regional Network)
=============================================================================
SPECIFICATION:
  - Blood type distribution aligned with Mumbai clinical data (B+ at 31.5%)
  - Rh-negative prevalence aligned with regional norms (~3.5-5%)
  - 4 blood components: Whole Blood (WB), Packed RBC (PRBC),
    Platelets (PLT), Fresh Frozen Plasma (FFP)
  - inventory.csv: 1,600 rows (50 hospitals x 8 types x 4 components)
  - Platelet shelf-life simulation: PLT has higher critical-stock probability
    (5-day shelf life means realistic near-zero or zero stock is common)
  - Added hospital password_hash field for Basic HTTP Auth
  - Added donor weight_kg, hemoglobin_g_dl for eligibility screening
    (India eligibility: Hb >= 12.5 g/dL, weight >= 45 kg)

OUTPUTS:
  1. hospitals.csv      — 50 hospital nodes (with Basic Auth credentials)
  2. donors.csv         — 15,000 donor records
  3. inventory.csv      — 1,600 normalized inventory rows
=============================================================================
"""

import csv
import random
import hashlib
import math
from datetime import datetime, timedelta

# --- Configuration ------------------------------------------------------------
RANDOM_SEED = 2024
random.seed(RANDOM_SEED)

TOTAL_DONORS    = 15000
TOTAL_HOSPITALS = 50

# Metropolitan Bounding Box — Greater Mumbai (MMR)
# Includes: South Mumbai, Bandra, Andheri, Thane, Navi Mumbai, Mira-Bhayandar
# Lat: 18.8900° N to 19.3000° N  |  Lon: 72.7700° E to 73.1000° E
LAT_MIN, LAT_MAX = 18.8900, 19.3000
LON_MIN, LON_MAX = 72.7700, 73.1000

# --- Blood Types --------------------------------------------------------------
BLOOD_TYPES = ["B+", "O+", "A+", "AB+", "O-", "B-", "A-", "AB-"]

# Mumbai-specific clinical distribution (ResearchGate 2023 retrospective study)
# Source: Multicentric donor registry, Mumbai tertiary care center
# B+ is the most prevalent in the Mumbai donor pool
BLOOD_TYPE_WEIGHTS = [
    0.315,  # B+  — most common in Mumbai
    0.300,  # O+
    0.225,  # A+
    0.075,  # AB+
    0.035,  # O-  ← Universal donor, protect from over-depletion
    0.020,  # B-
    0.020,  # A-
    0.010,  # AB-
]

# --- Blood Components ---------------------------------------------------------
# Each component has its own inventory row per hospital per blood type
COMPONENTS = ["WB", "PRBC", "PLT", "FFP"]
# Note: FFP is type-specific (not universal) — all 8 types tracked
# Whole Blood + PRBC: shelf life 35/42 days  -> moderate stock expected
# Platelets: shelf life 5 days -> naturally lower/critical stock
# FFP: shelf life 365 days -> generally healthy stock

# --- Critical Stock Thresholds ------------------------------------------------
# < 5 units of WB/PRBC = CRITICAL
# < 3 units of PLT     = CRITICAL (shorter shelf life)
# < 8 units of FFP     = CRITICAL (FFP used in surgeries)
CRITICAL_THRESHOLD = {"WB": 5, "PRBC": 5, "PLT": 3, "FFP": 8}

# Stock range per component (realistic for a Mumbai blood bank)
STOCK_RANGE = {
    "WB":   (0, 40),    # Whole blood: 0-40 units
    "PRBC": (0, 60),    # Packed RBC: higher volume, longer shelf life
    "PLT":  (0, 15),    # Platelets: very low range, 5-day shelf life
    "FFP":  (0, 80),    # FFP: large volume, long shelf life
}

# Probability that a given component/type slot is at critical stock (simulating real scarcity)
CRITICAL_PROBABILITY = {
    "WB":   0.20,   # 20% of WB slots will be critical
    "PRBC": 0.20,   # 20% of PRBC slots
    "PLT":  0.45,   # 45% of PLT slots (high because 5-day shelf life, constant depletion)
    "FFP":  0.12,   # 12% of FFP slots
}

# --- Name Data ----------------------------------------------------------------
FIRST_NAMES = [
    # Male names
    "Aarav", "Vivaan", "Aditya", "Vihaan", "Arjun", "Sai", "Reyansh", "Ayaan", "Krishna", "Ishaan",
    "Shaurya", "Atharva", "Advik", "Pranav", "Advaith", "Aaryan", "Dhruv", "Kabir", "Ritvik", "Darsh",
    "Rohan", "Vikram", "Siddharth", "Rahul", "Karan", "Nikhil", "Amit", "Manish", "Deepak", "Suresh",
    "Varun", "Sachin", "Ajay", "Gaurav", "Rajesh", "Sandeep", "Vishal", "Mayur", "Piyush", "Sumit",
    # Female names
    "Ananya", "Diya", "Gauri", "Kavya", "Navya", "Sara", "Anika", "Isha", "Pooja", "Priya",
    "Rhea", "Sneha", "Tanvi", "Tara", "Vanya", "Meera", "Aditi", "Khushi", "Kiara", "Myra",
    "Shruti", "Pallavi", "Neha", "Sunita", "Rekha", "Anjali", "Swati", "Divya", "Nisha", "Geeta",
    "Smita", "Jyoti", "Shweta", "Ashwini", "Madhuri", "Lalita", "Sudha", "Usha", "Poonam", "Seema",
]

LAST_NAMES = [
    "Sharma", "Verma", "Patel", "Mehta", "Deshmukh", "Kulkarni", "Joshi", "Iyer", "Nair", "Reddy",
    "Rao", "Gupta", "Malhotra", "Kapoor", "Chopra", "Bhatia", "Saxena", "Pandey", "Mishra", "Tiwari",
    "Singh", "Chauhan", "Yadav", "Ghosh", "Banerjee", "Chatterjee", "Sen", "Das", "Bose", "Mukherjee",
    "Pawar", "Shinde", "Patil", "Bhide", "Gore", "Sawant", "Thakur", "Rane", "Gokhale", "Sane",
    "More", "Jadhav", "Dalvi", "Kadam", "Kale", "Mane", "Naik", "Gaikwad", "Deshpande", "Wagh",
]

# Mumbai-specific hospital name components
HOSPITAL_PREFIXES = [
    "Apex", "Metro", "CareFirst", "LifeLine", "City", "Apollo", "Fortis", "Lilavati",
    "Hinduja", "Kokilaben", "Nanavati", "Jupiter", "Wockhardt", "Global", "SevenHills",
    "Hiranandani", "Breach Candy", "KEM", "Sion", "Cooper", "Holy Family", "Surana",
    "Reliance", "Tata Memorial", "Sanjeevani", "Saifee", "Bombay", "Bai Jerbai",
]

HOSPITAL_SUFFIXES = [
    "Hospital & Research Centre", "Super Speciality Hospital", "Medical Institute",
    "Memorial Hospital", "Healthcare Centre", "Blood Bank & Trauma Centre",
    "General Hospital", "Charitable Hospital", "Multi Speciality Hospital",
]

# Mumbai sub-localities for realistic hospital names
LOCALITIES = [
    "Andheri", "Bandra", "Borivali", "Chembur", "Colaba", "Dadar", "Dharavi",
    "Fort", "Goregaon", "Juhu", "Kandivali", "Kurla", "Mahim", "Malad",
    "Mulund", "Powai", "Santacruz", "Thane", "Vashi", "Worli", "Vikhroli",
    "Ghatkopar", "Kharghar", "Belapur", "Panvel", "Mira Road", "Bhayander",
]

# --- Utility Functions --------------------------------------------------------
def rand_coord(lat_min, lat_max, lon_min, lon_max):
    return round(random.uniform(lat_min, lat_max), 6), round(random.uniform(lon_min, lon_max), 6)

def gen_phone():
    # Indian mobile numbers: starts with 6-9, 10 digits
    prefix = random.choice(["98", "99", "97", "96", "95", "93", "91", "88", "87",
                             "86", "85", "84", "83", "82", "79", "78", "77", "76", "70"])
    suffix = "".join([str(random.randint(0, 9)) for _ in range(8)])
    return f"+91{prefix}{suffix}"

def gen_password_hash(hospital_id: int, hospital_name: str) -> str:
    """
    Generates a deterministic password hash for demo purposes.
    Plain-text password: raktshak_{hospital_id}
    Hash: SHA-256 (in production, use BCrypt)
    """
    plain = f"raktshak_{hospital_id}"
    return hashlib.sha256(plain.encode()).hexdigest()

def gen_hemoglobin():
    """
    Real distribution: Indian adult Hb levels
    Eligible donors need Hb >= 12.5 g/dL (female) / 13.0 g/dL (male)
    Simulate with a skewed normal centered at 13.5 g/dL
    """
    hb = random.gauss(13.5, 1.8)
    return round(max(8.0, min(18.0, hb)), 1)

def gen_weight():
    """
    India minimum donation weight: 45 kg
    Typical adult range: 45–100 kg
    """
    w = random.gauss(65, 12)
    return round(max(38.0, min(110.0, w)), 1)

def haversine_check(lat1, lon1, lat2, lon2, radius_km):
    """Verify two points are within radius — for validation only."""
    R = 6371.0
    dlat = math.radians(lat2 - lat1)
    dlon = math.radians(lon2 - lon1)
    a = math.sin(dlat/2)**2 + math.cos(math.radians(lat1)) * math.cos(math.radians(lat2)) * math.sin(dlon/2)**2
    return 2 * R * math.asin(math.sqrt(a)) <= radius_km

# --- Hospital Generator -------------------------------------------------------
def generate_hospitals():
    hospitals = []
    inventory_records = []

    # Build name list with locality identifiers to avoid duplicates
    base_names = []
    for locality in LOCALITIES:
        for suffix in HOSPITAL_SUFFIXES:
            base_names.append((f"{locality} {suffix}", locality))
    for prefix in HOSPITAL_PREFIXES:
        for suffix in HOSPITAL_SUFFIXES:
            if (f"{prefix} {suffix}", None) not in [(b, None) for b, _ in base_names]:
                base_names.append((f"{prefix} {suffix}", None))

    random.shuffle(base_names)
    ts = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    critical_counts = {comp: 0 for comp in COMPONENTS}

    for i in range(1, TOTAL_HOSPITALS + 1):
        name, locality = base_names[i - 1]
        lat, lon = rand_coord(LAT_MIN, LAT_MAX, LON_MIN, LON_MAX)
        phone = gen_phone()
        slug = name.lower().replace(" ", "_").replace("&", "and")[:30]
        email = f"bb.{slug}@raktshak.org"
        contact_info = f"Phone: {phone} | Email: {email}"
        password_hash = gen_password_hash(i, name)

        hospital_record = {
            "id": i,
            "name": name,
            "latitude": lat,
            "longitude": lon,
            "contact_info": contact_info,
            "locality": locality or name.split()[0],
            "password_hash": password_hash,
        }
        hospitals.append(hospital_record)

        # Generate inventory for each blood type x component
        for bt in BLOOD_TYPES:
            for comp in COMPONENTS:
                crit_prob = CRITICAL_PROBABILITY[comp]
                lo, hi = STOCK_RANGE[comp]
                thresh = CRITICAL_THRESHOLD[comp]

                if random.random() < crit_prob:
                    units = random.randint(0, thresh - 1)
                    critical_counts[comp] += 1
                else:
                    units = random.randint(thresh, hi)

                inventory_records.append({
                    "hospital_id": i,
                    "blood_type": bt,
                    "component": comp,
                    "units_available": units,
                    "version": 0,           # Optimistic locking version counter
                    "last_updated": ts,
                })

    return hospitals, inventory_records, critical_counts

# --- Donor Generator ----------------------------------------------------------
def generate_donors():
    donors = []
    ref_date = datetime.now()
    stats = {bt: 0 for bt in BLOOD_TYPES}
    eligible_count = 0

    for i in range(1, TOTAL_DONORS + 1):
        first = random.choice(FIRST_NAMES)
        last  = random.choice(LAST_NAMES)
        name  = f"{first} {last}"

        blood_type = random.choices(BLOOD_TYPES, weights=BLOOD_TYPE_WEIGHTS, k=1)[0]
        stats[blood_type] += 1

        lat, lon = rand_coord(LAT_MIN, LAT_MAX, LON_MIN, LON_MAX)
        phone = gen_phone()
        hb    = gen_hemoglobin()
        weight = gen_weight()

        # Donation history simulation:
        # 15% — first-time / never donated  -> eligible (no date)
        # 55% — last donated 57-730 days ago -> eligible
        # 30% — last donated 1-55 days ago   -> ineligible (within deferral period)
        roll = random.random()
        if roll < 0.15:
            last_donated_date = ""
        elif roll < 0.70:
            days_ago = random.randint(57, 730)
            last_donated_date = (ref_date - timedelta(days=days_ago)).strftime("%Y-%m-%d")
        else:
            days_ago = random.randint(1, 55)
            last_donated_date = (ref_date - timedelta(days=days_ago)).strftime("%Y-%m-%d")

        # India eligibility criteria (NBTC guidelines):
        # 1. Weight >= 45 kg
        # 2. Hemoglobin >= 12.5 g/dL
        # 3. Age 18-65 (simulated via is_active flag)
        # 4. Last donation > 56 days ago (3 months between whole blood donations)
        weight_ok = weight >= 45.0
        hb_ok     = hb >= 12.5
        date_ok   = (last_donated_date == "" or
                     (ref_date - datetime.strptime(last_donated_date, "%Y-%m-%d")).days >= 56)

        # 96% are active (age 18-65), 4% inactive (temporary deferral, illness, etc.)
        is_active = 1 if random.random() < 0.96 else 0
        is_eligible = 1 if (is_active and weight_ok and hb_ok and date_ok) else 0

        if is_eligible:
            eligible_count += 1

        donors.append({
            "id":               i,
            "name":             name,
            "blood_type":       blood_type,
            "latitude":         lat,
            "longitude":        lon,
            "contact_number":   phone,
            "weight_kg":        weight,
            "hemoglobin_g_dl":  hb,
            "last_donated_date": last_donated_date,
            "is_active":        is_active,
            "is_eligible":      is_eligible,   # Pre-computed for dashboard query speed
        })

    return donors, stats, eligible_count

# --- Export -------------------------------------------------------------------
def export_all():
    print("=" * 65)
    print("  RaktShak Dataset Generator — Mumbai Regional Network")
    print("=" * 65)

    print("\n[1/3] Generating 50 hospital nodes + inventory (1,600 rows)...")
    hospitals, inventory, crit_counts = generate_hospitals()

    print("[2/3] Generating 15,000 donor records (India blood distribution)...")
    donors, bt_stats, eligible_count = generate_donors()

    print("[3/3] Writing CSV files...\n")

    # hospitals.csv
    hosp_fields = ["id", "name", "latitude", "longitude", "contact_info", "locality", "password_hash"]
    with open("hospitals.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=hosp_fields)
        w.writeheader()
        w.writerows(hospitals)
    print(f"  [OK] hospitals.csv          -> {len(hospitals):>6} rows")

    # donors.csv
    donor_fields = ["id", "name", "blood_type", "latitude", "longitude", "contact_number",
                    "weight_kg", "hemoglobin_g_dl", "last_donated_date", "is_active", "is_eligible"]
    with open("donors.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=donor_fields)
        w.writeheader()
        w.writerows(donors)
    print(f"  [OK] donors.csv             -> {len(donors):>6} rows")

    # inventory.csv
    inv_fields = ["hospital_id", "blood_type", "component", "units_available", "version", "last_updated"]
    with open("inventory.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=inv_fields)
        w.writeheader()
        w.writerows(inventory)
    print(f"  [OK] inventory.csv          -> {len(inventory):>6} rows  (50 x 8 types x 4 components)")

    # -- Verification Report --------------------------------------------------
    print("\n" + "-" * 65)
    print("  VERIFICATION REPORT")
    print("-" * 65)

    print(f"\n  Hospitals Generated     : {len(hospitals)}")
    print(f"  Donors Generated        : {len(donors)}")
    print(f"  Inventory Rows          : {len(inventory)}")

    print("\n  Blood Type Distribution (Actual vs. Target):")
    print(f"  {'Type':<8} {'Count':>7}  {'Actual%':>8}  {'Target%':>8}")
    print(f"  {'-'*40}")
    for bt, target in zip(BLOOD_TYPES, BLOOD_TYPE_WEIGHTS):
        count = bt_stats[bt]
        actual_pct = count / len(donors) * 100
        print(f"  {bt:<8} {count:>7}   {actual_pct:>6.1f}%   {target*100:>6.1f}%")

    print(f"\n  Eligible Donors         : {eligible_count:>6} ({eligible_count/len(donors)*100:.1f}%)")
    print(f"  Ineligible Donors       : {len(donors)-eligible_count:>6} ({(len(donors)-eligible_count)/len(donors)*100:.1f}%)")

    print(f"\n  Critical Stock Inventory Slots (< threshold):")
    for comp in COMPONENTS:
        total_slots = len(hospitals) * len(BLOOD_TYPES)  # 50 x 8 = 400 per component
        pct = crit_counts[comp] / total_slots * 100
        thresh = CRITICAL_THRESHOLD[comp]
        print(f"  {comp:<6} threshold={thresh:>2}u : {crit_counts[comp]:>4}/{total_slots} slots critical ({pct:.1f}%)")

    total_crit = sum(crit_counts.values())
    print(f"\n  Total Critical Alerts   : {total_crit} / {len(inventory)} inventory slots")
    print("\n" + "=" * 65)
    print("  Dataset generation complete. Ready for MySQL import.")
    print("=" * 65 + "\n")

if __name__ == "__main__":
    export_all()
