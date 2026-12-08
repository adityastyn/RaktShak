<p align="center">
  <a href="https://adityastyn-portfolio.vercel.app/#/projects"><img src=".github/assets/banner.svg" alt="RaktShak" width="100%"></a>
</p>

<p align="center">
  <img src=".github/assets/stack.svg" alt="Java · MySQL · JDBC · SQL" height="36">
</p>

<p align="center">
  <b>RaktShak</b> — Blood-bank management system linking donors, stock and hospital requests. Java + MySQL.
  <br><br>
  <a href="https://adityastyn-portfolio.vercel.app"><b>Portfolio</b></a> &nbsp;·&nbsp; <a href="https://github.com/adityastyn"><b>GitHub</b></a> &nbsp;·&nbsp; <a href="https://linkedin.com/in/aditya-satyanarayanan"><b>LinkedIn</b></a>
</p>

---

<!-- body -->
## Overview

RaktShak is a blood-bank management system that keeps **donors**, **blood stock** and **hospital requests** in one place, so a request can be matched to available units (or eligible donors) quickly. Built in **Java 21 (Jakarta EE Servlets)** with a **MySQL 8.0+** database and a **Vanilla JS** dashboard, it synchronises concurrent stock across **50 hospital nodes** and supports geospatial matching across **15,000+ donors**. It took **1st place** at an advanced programming showcase.

## Features

- **Donor registry & NBTC eligibility** — tracks blood group, contact details, weight, haemoglobin level and 56-day donation cooldown across 15,000+ donors
- **8×4 component stock matrix** — tracks Whole Blood (`WB`), Packed RBC (`PRBC`), Platelets (`PLT`) and Fresh Frozen Plasma (`FFP`) across all 8 ABO/Rh blood groups per hospital
- **Dual-mode concurrency control** — optimistic locking (`CAS` via row `version` with 3-retry exponential backoff) for routine/urgent claims, and pessimistic row-level locking (`SELECT ... FOR UPDATE`) for critical emergencies
- **Two-stage geospatial & biological donor matching** — MySQL R-Tree `SPATIAL INDEX` bounding-box pre-filter (`MBRContains`) followed by exact spherical distance (`ST_Distance_Sphere`), ABO/Rh transfusion compatibility, an O- universal donor depletion guard, and automatic radius escalation (`10 km → 15 km → 25 km`) for critical requests
- **Real-time stock-out alerts** — Server-Sent Events (`SSE`) backed by Jakarta EE `AsyncContext` and Java 21 virtual threads, pushing instant stock-transition and request notifications to connected hospital clients
- **SQL-backed persistence with JDBC & HikariCP** — fixed-size 30-connection pool, analytical views, audit triggers and a stored procedure for eligibility refresh

## Architecture

- **Backend (`backend/`)** — Pure Jakarta EE 10 Servlets (no Spring), HikariCP connection pool, Jackson JSON serialisation, HTTP Basic Auth filter (`SHA-256`), CORS filter, and Cargo Maven plugin for Apache Tomcat 10.x
- **Database (`db/`)** — MySQL 8.0+ InnoDB schema with `POINT NOT NULL SRID 4326` spatial columns, R-Tree spatial indexes, inventory audit triggers (`trg_inventory_audit`), dashboard views, and persistent alert logging (`alert_log`)
- **Frontend (`frontend/`)** — Zero-dependency Single Page Application built with HTML5, CSS3 custom properties and ES6 JavaScript modules (`fetch` with Basic Auth + native `EventSource` SSE client)
- **Dataset (`generate_data.py`)** — Mumbai regional network dataset generator producing `hospitals.csv` (50 nodes), `donors.csv` (15,000 records) and `inventory.csv` (1,600 component slots)

## Project Structure

```text
raktshak/
├── backend/
│   ├── pom.xml                                  # Java 21, Jakarta EE 10, Cargo Tomcat 10
│   └── src/
│       ├── main/
│       │   ├── java/com/raktshak/
│       │   │   ├── AppLifecycleListener.java    # Pool & alert scheduler lifecycle
│       │   │   ├── auth/                        # BasicAuthFilter, CorsFilter
│       │   │   ├── config/                      # DatabaseConfig (HikariCP pool)
│       │   │   ├── dao/                         # Hospital, Donor, Inventory, Alert DAOs
│       │   │   ├── model/                       # Domain models & stock status rules
│       │   │   ├── service/                     # Inventory, DonorMatching, Alert services
│       │   │   ├── servlet/                     # REST & async SSE servlets
│       │   │   └── util/                        # CompatibilityMatrix, Haversine, JSON
│       │   ├── resources/                       # application.properties, logback.xml
│       │   └── webapp/WEB-INF/web.xml           # Filter & servlet mappings
│       └── test/java/com/raktshak/              # JUnit 5 tests (compatibility, Haversine, stock)
├── db/
│   ├── 01_schema.sql                            # Core tables, spatial indexes & FKs
│   ├── 02_load_data.sql                         # Bulk CSV import & eligibility procedure
│   ├── 03_views.sql                             # Dashboard & critical-stock views
│   ├── 04_triggers.sql                          # Inventory audit log triggers
│   └── 05_alert_log.sql                         # Alert persistence table
├── frontend/
│   ├── index.html                               # SPA dashboard shell
│   ├── css/                                     # variables.css, dashboard.css
│   └── js/                                      # api, state, sse, app & UI components
├── generate_data.py                             # Dataset generator
├── hospitals.csv                                # 50 hospital nodes
├── donors.csv                                   # 15,000 donor records
└── inventory.csv                                # 1,600 inventory slots
```

## API Endpoints

All `/api/*` and `/sse/*` endpoints require HTTP Basic Auth (`Authorization: Basic <base64>` or `?auth=<base64>` for `EventSource`).

| Method | Endpoint | Description |
|---|---|---|
| `GET` | `/api/hospitals` | List active hospital nodes |
| `GET` | `/api/inventory/{hospitalId}` | Fetch a hospital's 32 blood-component slots |
| `GET` | `/api/inventory/critical` | Fetch critical/empty slots across the network |
| `PUT` | `/api/inventory/claim` | Claim blood units (optimistic CAS or pessimistic lock) |
| `POST` | `/api/match` | Match eligible donors by blood type, radius and urgency |
| `GET` / `POST` / `PUT` | `/api/requests` | List, raise and update blood requests |
| `GET` / `PUT` | `/api/alerts` | Fetch alert history and acknowledge alerts |
| `GET` | `/sse/alerts` | Real-time Server-Sent Events alert stream |

## Stock Thresholds

| Component | Shelf Life | Critical | Moderate | Healthy |
|---|---|---|---|---|
| **Whole Blood (`WB`)** | 35 days | `< 5` units | `15–29` units | `>= 30` units |
| **Packed RBC (`PRBC`)** | 42 days | `< 5` units | `15–29` units | `>= 30` units |
| **Platelets (`PLT`)** | 5 days | `< 3` units | `7–11` units | `>= 12` units |
| **Fresh Frozen Plasma (`FFP`)** | 365 days | `< 8` units | `25–49` units | `>= 50` units |

## Getting Started

### Prerequisites

- **JDK 21+**
- **MySQL 8.0+**
- **Apache Maven 3.8+**
- **Python 3.8+** (for serving the frontend or regenerating CSV datasets)

### 1. Database Setup

Enable `local_infile` in MySQL, create the `raktshak` schema, and run the SQL scripts in order from the repository root:

```bash
mysql -u root -p -e "SET GLOBAL local_infile = 1;"
mysql -u root -p < db/01_schema.sql
mysql -u root -p --local-infile=1 raktshak < db/02_load_data.sql
mysql -u root -p raktshak < db/03_views.sql
mysql -u root -p raktshak < db/04_triggers.sql
mysql -u root -p raktshak < db/05_alert_log.sql
```

### 2. Backend Build & Run

Configure database credentials in `backend/src/main/resources/application.properties` (or via `RAKTSHAK_DB_USER` / `RAKTSHAK_DB_PASSWORD`), then test, package and start Tomcat 10 via Cargo:

```bash
cd backend
mvn clean test
mvn package -DskipTests
mvn cargo:run
```

The backend API and SSE endpoints will listen at `http://localhost:8080/raktshak`.

### 3. Frontend Launch

Serve the static dashboard from `frontend/`:

```bash
cd frontend
python -m http.server 3000
```

Open `http://localhost:3000` and sign in with any provisioned hospital node (for example `hospital_1` / `raktshak_1`, through `hospital_50` / `raktshak_50`).
<!-- /body -->

---

<p align="center">
  <a href="https://adityastyn-portfolio.vercel.app"><img src=".github/assets/footer.svg" alt="Aditya Satyanarayanan · portfolio" width="100%"></a>
</p>
