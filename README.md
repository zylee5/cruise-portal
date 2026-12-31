# Cruise Portal - Moon Voyager

[![CI](https://github.com/zylee5/cruise-portal/actions/workflows/ci.yml/badge.svg)](https://github.com/zylee5/cruise-portal/actions/workflows/ci.yml)

A full-stack cruise ship platform (**Moon Voyager**) for passengers and crew, built with **Java 25 / Spring Boot 4 / Spring Modulith**, **PostgreSQL 18**, **React 19 / TypeScript**, and **Terraform on AWS**, using a **spec-driven multi-agent workflow** (**Codex**, **Claude Code**, and **Antigravity**).

[Live Demo](#try-the-demo) · [Architecture](#architecture) · [Engineering Highlights](#engineering-highlights) · [AI Workflow](#built-with-ai-agents) · [Run Locally](#run-locally)

| Passenger Portal: Dining (mobile) | Staff Portal: Sessions & menus | Staff Portal: Admin & RBAC |
| :---: | :---: | :---: |
| <img src="docs/images/passenger-dining.png" alt="Passenger Portal mobile dining view" width="160" /> | <img src="docs/images/staff-dining-sessions.png" alt="Staff Portal dining sessions" width="350" /> | <img src="docs/images/staff-accounts.png" alt="Staff Portal admin accounts" width="350" /> |

*Selected screens from both portals. See [Overview](#overview) and [Try the demo](#try-the-demo) for all features.*

---

## Overview

Passenger services and crew operations for one cruise ship across multiple voyages.

| Area | What is built: Phase 1, fictional data |
|---|---|
| **Passenger Portal** | • Sign in with booking reference and personal PIN<br>• View live menus and dining times for today and the next two days<br>• Book solo or group dining seats; children can attend, while adults manage bookings<br>• Transfer booking management, edit, or cancel reservations<br>• View itinerary, managed bookings, and voyage summary |
| **Staff Portal** | • **All staff:** Sign in, change passwords, and see only the venues and actions allowed by their role<br>• **Admin staff & access:** Create and manage staff accounts, issue temporary passwords, view identity history, configure shared venue roles with impact previews, and assign staff to restaurants and activity venues<br>• **Admin venues & audit:** Set up restaurants and query the protected central audit API<br>• **Restaurant managers:** Schedule dining sessions with repeat and copy-day tools, view reservation lists for each sitting, and manage a reusable menu library with text menus, PDF or image uploads, daily rotation plans, and session overrides<br>• **Entry hosts:** Check in reserved guests by cruise card, admit walk-ins and late arrivals, handle post-cutoff exceptions, and manually release unclaimed seats after a no-show |
| **Planned Next** | • Activity bookings<br>• Notifications and reminders<br>• Manual payment records |
| **Project Docs** | [PRD](docs/PRD_v1.2.md) · [TDD](docs/TDD_v0.17.md) · [Phase 1 Plan](docs/IMPLEMENTATION_PLAN_Phase1.md) · [Feature Contracts](docs/contracts/) · [DESIGN.md](DESIGN.md) |

---

## Try the demo

> **Note:** The live demo server is currently paused and started on demand (automatic weekday startup is temporarily disabled).

The live demo simulates ship **Royal Mariner** with **fictional data only**. When scheduled, it runs weekdays **08:30–20:00 Malaysia time (UTC+8)** and powers down automatically via AWS EventBridge outside those hours to stay within a $15/month AWS budget. Automated resets restore a clean shared baseline at **08:35, 12:35, and 16:35 UTC+8**.

| Site | Address |
|---|---|
| Passenger portal | <https://passenger.moonvoyager.dev> |
| Staff portal | <https://staff.moonvoyager.dev> |

### Staff accounts

*All published credentials below are fictional demo accounts. Switch to Set 2 if Set 1 hits login-rate limits.*

| Role | Set 1 (Staff ID / Password) | Set 2 (Staff ID / Password) |
|---|---|---|
| Administrator | `STAFF-000001` / `RoyalMariner-Admin-1` | `STAFF-000004` / `RoyalMariner-Admin-2` |
| Restaurant manager | `STAFF-000002` / `RoyalMariner-Manager-1`<br>Rasa Dining Room | `STAFF-000005` / `RoyalMariner-Manager-2`<br>Tide & Grill |
| Entry host | `STAFF-000003` / `RoyalMariner-Host-1`<br>Rasa Dining Room | `STAFF-000006` / `RoyalMariner-Host-2`<br>Tide & Grill |

- **Protected accounts:** Published accounts cannot be disabled or have their passwords reset (enforced in the database).
- **Practice accounts:** Use `Arjun Nair`, `Siti Hajar binti Osman`, `Ong Kok Leong`, `Rachel Yeoh Pei Shan`, or `Sarah Mitchell` in the staff list to test those actions.

### Passenger accounts

| Booking reference | Passenger | PIN | Cruise card |
|---|---|---|---|
| `RM-7K2Q4M` | Kenneth Wong Chee Keong | `472915` | `CC-RM00000000000101` |
| `RM-7K2Q4M` | Siew Lan Chan | `836204` | `CC-RM00000000000102` |
| `RM-7K2Q4M` | Jun Hao Wong (child) | `591738` | `CC-RM00000000000103` |
| `RM-4P8V2T` | Ahmad Faizal bin Yusof | `628401` | `CC-RM00000000000201` |
| `RM-4P8V2T` | Farah Nadia binti Kamal | `905317` | `CC-RM00000000000202` |
| `RM-4P8V2T` | Aiman bin Ahmad Faizal (child) | `314862` | `CC-RM00000000000203` |
| `RM-9D3H6W` | Rajesh Kumar a/l Muthu | `270593` | None |

### Things to try

| Scenario | Portal & account | Steps & what to notice |
|---|---|---|
| **1. Group booking & minor rules** | **Passenger portal**<br>Kenneth (`RM-7K2Q4M` / `472915`) | Book a later group sitting, check **My plans** (Itinerary vs. Managed), or transfer management to Siew Lan. Sign in as Jun Hao (`591738`) to see a child can view plans but cannot manage bookings. |
| **2. Dining entry & seat release** | **Staff portal**<br>Entry host (`STAFF-000003`) | Open the current Rasa Dining Room sitting and check in Kenneth (`CC-RM00000000000101`), admit a walk-in, or release an unclaimed seat. |
| **3. Sessions & menu planning** | **Staff portal**<br>Restaurant manager (`STAFF-000002`) | Add a repeating session, copy a day, or edit the menu plan, then check the live change on the passenger portal. |
| **4. Roles, impact preview & accounts** | **Staff portal**<br>Administrator (`STAFF-000001`) | Edit a shared role to see its affected-staff impact preview, or update venue access, status, and temporary passwords on a practice account. |
| **5. Inactive-voyage login refusal** | **Passenger portal**<br>Rajesh (`RM-9D3H6W` / `270593`) | Attempt sign-in. Access is denied because his voyage is inactive, without revealing account details. |

---

## Architecture

- **App setup:** One Spring Modulith backend serves two React/TypeScript web apps behind separate Nginx proxies.
- **Cloud network:** Zero open inbound ports and no SSH on EC2. Public traffic enters through Cloudflare Tunnel, and server ops run over AWS Systems Manager (SSM).

```mermaid
flowchart TD
    Users(["Passengers & Staff<br/>web browser"]) ==>|HTTPS| CF["Cloudflare<br/>DNS · HTTPS · tunnel"]

    subgraph EC2["AWS EC2 · Docker Compose"]
        direction TB
        Tunnel["cloudflared<br/>tunnel connector"]
        PWeb["Passenger SPA<br/>React · Nginx"]
        SWeb["Staff SPA<br/>React · Nginx"]
        API["Backend API<br/>Spring Boot · Modulith"]
        DB[("PostgreSQL 18<br/>data + sessions")]

        Tunnel ==>|passenger.*| PWeb
        Tunnel ==>|staff.*| SWeb
        PWeb ==>|/api/v1/passenger/*| API
        SWeb ==>|/api/v1/staff/*| API
        API ==>|JDBC| DB
    end

    S3M[("AWS S3<br/>menu files")]
    S3B[("AWS S3<br/>backups")]
    Ops["AWS ECR · SSM<br/>CloudWatch"]
    CI(["GitHub Actions<br/>OIDC"])

    CF ==>|via Cloudflare Tunnel| EC2
    EC2 -->|store files| S3M
    EC2 -.->|daily pg_dump| S3B
    EC2 -.->|pull deploy jobs · images<br/>secrets · send metrics| Ops
    CI -.->|push images<br/>trigger deploy| Ops

    classDef live stroke:#2f81f7,stroke-width:2px
    class CF,Tunnel,PWeb,SWeb,API,DB live
```

### Tech stack

| Layer | Technology |
|---|---|
| **Backend** | • Java 25, Spring Boot 4.1, Spring Modulith 2.1<br>• Spring Security, Spring Session JDBC<br>• Apache PDFBox, BouncyCastle |
| **Database** | • PostgreSQL 18<br>• Flyway |
| **Frontend & Testing** | • Two React 19 / TypeScript / Vite SPAs (Passenger & Staff)<br>• Vitest + Testing Library<br>• Playwright E2E |
| **Storage & Scanning** | • Private AWS S3 (cloud) / SeaweedFS S3 gateway (local)<br>• ClamAV virus scanning (local) |
| **Infra & CI/CD** | • Terraform (`infra/bootstrap/`, `infra/demo/`), Docker Compose<br>• AWS (EC2 ARM64, ECR, S3, SSM, EventBridge, CloudWatch, Budgets)<br>• Cloudflare Tunnel<br>• GitHub Actions (OIDC, Gitleaks, Trivy, Checkstyle, ESLint) |

---

## Engineering highlights

### Backend & data safety

| Area | How it is built |
|---|---|
| **Modular monolith** | • Domain modules (`dining`, `staffaccess`, `passenger`, `passengerplans`, `voyage`, `audit`, plus reserved Phase 1 modules) keep internal packages private to each module<br>• Only explicit `api` packages are exposed across modules<br>• All 10 module boundaries verified automatically in [ModuleArchitectureTests.java](backend/src/test/java/com/cruiseportal/ModuleArchitectureTests.java) |
| **Safe concurrent bookings** | • Dining writes lock the session row (`SELECT ... FOR UPDATE`) so concurrent bookings, edits, walk-ins, and no-show seat releases cannot exceed seat capacity<br>• PostgreSQL unique indexes and triggers prevent double-booking or duplicate entry for the same guest and block cancelling after check-in<br>• Verified under concurrent load in [DiningReservationConcurrencyTests.java](backend/src/test/java/com/cruiseportal/dining/DiningReservationConcurrencyTests.java) |
| **One transaction per request** | • Protected requests run in one PostgreSQL transaction (`lock session row` → `CSRF` → `business op` → `session renewal` → `commit` → `write response`)<br>• Rejected writes roll back business changes while still committing session renewal and denial audit logs |
| **Safe menu uploads** | • Validates file size, type, and PDF structure with Apache PDFBox<br>• Runs local ClamAV virus scans (tested with EICAR samples) and saves to private S3/SeaweedFS<br>• Runs a background job to remove abandoned or replaced menu files in S3, retrying automatically if deletion fails |

### Security & CI checks

| Area | How it is built |
|---|---|
| **Revocable sessions & hashing** | • Server-side sessions in PostgreSQL (`Spring Session JDBC`), so disabling an account or resetting a password logs out all active sessions immediately<br>• Argon2id password and PIN hashing (`64 MiB`, 3 iterations) and CSRF protection on write requests<br>• Host-only `HttpOnly`/`Secure`/`SameSite=Lax` cookies with 30-min idle timeout |
| **Encrypted data & login limits** | • Staff personal data encrypted with AES-GCM, using a separate HMAC key for duplicate checks<br>• Keyed `HMAC-SHA256` passenger PIN lookup per booking group to keep PINs unique without storing plaintext<br>• Rising lockout delays (`5 → 15 → 60 min`) safe for shared Wi-Fi |
| **Portal & proxy isolation** | • Separate passenger and staff Nginx proxies: each forwards only its own API prefix and returns `404` on the other portal's paths<br>• Security headers enforce HTTPS (`HSTS`), restrict script and resource sources (strict `CSP`), and block iframe embedding<br>• OpenAPI 3.1 generated from controllers for local/test and disabled in cloud demo |
| **Strict CI security scans** | • Gitleaks scans source and full git history (`--redact=100`)<br>• Zero-CVE Trivy rule on all app dependencies (`backend.jar`, fixture libs, 5 `npm` lockfiles incl. devDeps) + OS package scans on built images ([security.sh](tests/ci/security.sh))<br>• Digest-pinned Docker base images and commit-pinned GitHub Actions<br>• Failure probes verify linters and scanners reject broken inputs ([quality.sh](tests/ci/quality.sh), [security-checks.sh](tests/ci/security-checks.sh)) |

### Cloud & operations

| Area | How it is built |
|---|---|
| **Zero-inbound AWS Terraform** | • Full AWS infrastructure defined in Terraform (`infra/bootstrap/` and `infra/demo/terraform/`) on a low-cost ARM64 EC2 server (`t4g.small`)<br>• Firewall blocks all incoming internet traffic (no open ports, no SSH); public requests enter through an outbound Cloudflare Tunnel<br>• Deploys and demo resets run through locked-down, pre-approved AWS Systems Manager (SSM) commands instead of open remote shell access |
| **Keyless ARM64 deploys** | • GitHub Actions signs in to AWS with short-lived OIDC tokens instead of stored long-lived AWS access keys<br>• Builds native `linux/arm64` Docker images and pushes them to Amazon ECR tagged with the full 40-character commit SHA<br>• Verifies live health checks on both portals after deploy and updates a `deployed/demo` git tag to track what is running<br>• Supports rolling back to any earlier deployed commit SHA by entering that SHA in the workflow ([deploy.yml](.github/workflows/deploy.yml)) |
| **Cost & ops automation** | • EventBridge weekday on/off schedule and $15/month AWS Budget alert<br>• 3x/day demo resets and daily encrypted `pg_dump` backups to versioned S3 (7-day retention)<br>• CloudWatch alarms and runtime `staff-cli.sh` for first-admin setup and emergency admin recovery |

---

## Built with AI agents

This project was built and deployed with **Codex**, **Claude Code**, and **Antigravity** under explicit rules and automated checks:

| Rule | How it works |
|---|---|
| **Specs first** | • Human-approved [PRD](docs/PRD_v1.2.md) → [TDD](docs/TDD_v0.17.md) → [Phase 1 plan](docs/IMPLEMENTATION_PLAN_Phase1.md) → [feature contracts](docs/contracts/)<br>• Agents cannot invent business rules and stop at explicit approval gates<br>• Contracts, instructions, and runbooks follow ASD-STE100 technical writing rules |
| **Agent roles ([AGENTS.md](AGENTS.md))** | • One writer at a time on `task/<id>` branches (no direct commits to `main`)<br>• **Claude Code** and **Antigravity** work full-stack across frontend, backend, infra, and integration<br>• **Codex** works on backend only (no frontend files or browser tests) |
| **Checks over trust** | • Every code PR runs Checkstyle, ESLint, ShellCheck, Actionlint, Terraform validate, Spring Modulith checks, DB/concurrency tests, Playwright E2E, and Trivy/Gitleaks<br>• Results are logged in per-task [completion reports](docs/reviews/) requiring developer approval |

### Project scale & verified tests

Latest full verification run ([hardening report, 2026-12-02](docs/reviews/SEC-10.md)): **729 automated tests passing** (`0` Gitleaks findings, `0` app-dependency CVEs).

| Item | Count | Location |
|---|---|---|
| Backend tests (incl. architecture & concurrency) | 340 tests (49 suites) | [`backend/src/test/java/com/cruiseportal/`](backend/src/test/java/com/cruiseportal/) |
| Frontend component tests (Passenger + Staff) | 257 tests (81 passenger, 176 staff · 32 suites) | [`frontend/passenger/`](frontend/passenger/), [`frontend/staff/`](frontend/staff/) |
| Playwright end-to-end browser tests | 90 tests (5 suites) | [`tests/e2e/`](tests/e2e/) |
| Nginx proxy, deploy script & security-policy tests | 42 tests (15 proxy, 11 deploy, 16 policy) | [`tests/proxy/`](tests/proxy/), [`tests/deploy/`](tests/deploy/), [`tests/ci/`](tests/ci/) |
| Flyway SQL migrations | 22 | [`backend/src/main/resources/db/migration/`](backend/src/main/resources/db/migration/) |
| Feature contracts & dated task review reports | 24 contracts · 77 reports | [`docs/contracts/`](docs/contracts/), [`docs/reviews/`](docs/reviews/) |

### Known limitations (Phase 1)

- **Fictional data only:** No real passenger records, real payment processing, or online payment gateway integration ([PRODUCT.md](PRODUCT.md)).
- **Single-instance cloud demo:** Runs on one EC2 host for portfolio cost control; high-availability clustering is out of Phase 1 scope.
- **Offline ship deployment planned for Phase 2:** Core onboard features avoid external internet dependencies, but deploying on an actual ship network and syncing data between cloud and ship are not built yet.

---

## Run locally

Java, Maven, and Node run inside Docker containers. You need Docker Desktop (Compose v2), Python 3, OpenSSL, and internet access for initial downloads.

1. Copy `.env.example` to `.env` and set:
   - Local credentials: `POSTGRES_USER`, `POSTGRES_PASSWORD`, `MENU_STORAGE_ACCESS_KEY`, `MENU_STORAGE_SECRET_KEY`
   - Host IDs & timezone: `LOCAL_UID` (`id -u`), `LOCAL_GID` (`id -g`), `STAFF_IDENTITY_ZONE=Asia/Kuala_Lumpur`
2. Generate local encryption keys and development TLS files once:

   ```sh
   bash tools/local/prepare-staff-secrets.sh
   bash tools/local/prepare-passenger-secret.sh
   bash tools/local/prepare-staff-tls.sh
   ```

3. Start the stack and load the fictional demo dataset:

   ```sh
   docker compose up --build -d
   bash tools/local/load-demo-data.sh
   ```

| Service | Local URL |
|---|---|
| Passenger portal | <https://passenger.localhost:5173> |
| Staff portal | <https://localhost:5174> |
| Local Swagger UI (staff / passenger) | <https://localhost:5174/docs/> · <https://passenger.localhost:5173/docs/> |
| Local Dev Panel (opt-in) | <https://localhost:5174/dev/> (`docker compose up -d dev-panel`) |

See [docs/local-development.md](docs/local-development.md) for key retention, browser TLS trust, menu upload samples, `staff-cli.sh`, and everyday Docker commands.

---

## Run checks locally

Run the applicable Docker-based checks sequentially from the repository root. Do not run concurrent copies.

| Command | Purpose |
|---|---|
| `bash tests/ci/quality.sh` | Lint, Terraform format and validation, and lint-rejection checks |
| `bash tests/ci/verify.sh --local` | Backend, database, and frontend component tests |
| `bash tests/ci/verify.sh` | Full verification, including runtime builds, browser, proxy, fixtures, and CI failure probes |
| `bash tests/ci/security-checks.sh` | Security-policy, scanner-error, and redaction tests |
| `bash tests/ci/security.sh` | Secret, dependency, and container OS scans |

- Verification uses disposable databases and fictional credentials, separate from `.env` and the application database volume.
- See [docs/local-development.md](docs/local-development.md#run-checks-locally) for report locations and [GitHub CI workflow](.github/workflows/ci.yml) details, and [AGENTS.md](AGENTS.md) for verification and merge policy.

---

## Project structure

| Path | Purpose |
|---|---|
| `backend/` | Spring Boot / Spring Modulith modules, Flyway SQL migrations, and backend tests |
| `frontend/passenger/` | Passenger React/TypeScript app and component tests |
| `frontend/staff/` | Staff React/TypeScript app and component tests |
| `frontend/Dockerfile`, `frontend/nginx/` | Shared multi-stage frontend build and separate Nginx configs (`local/`, `demo/`) |
| `tools/local/`, `tools/swagger-ui/` | Local setup scripts, demo loader, menu samples, Dev Panel, `staff-cli.sh`, and local Swagger UI |
| `tests/` | Playwright E2E (`e2e/`), verification stack (`verify/`), Nginx proxy (`proxy/`), deploy (`deploy/`), ESLint (`quality/`), and CI scripts (`ci/`) |
| `.github/workflows/` | CI, keyless OIDC ARM64 deploy, scheduled demo reset, and server power workflows |
| `infra/bootstrap/`, `infra/demo/` | Terraform stacks, cloud Compose file, secret setup, and demo server scripts |
| [docs/](docs/) | PRD, TDD, Phase 1 plan, [local development guide](docs/local-development.md), [contracts](docs/contracts/), [UI mockups & designs](docs/design/), and [reviews](docs/reviews/) |
| `compose.yaml`, `.env.example` | Local Docker Compose stack and config template |
| [PRODUCT.md](PRODUCT.md), [DESIGN.md](DESIGN.md), [AGENTS.md](AGENTS.md) | Product context, approved visual design decisions, and multi-agent rules |
