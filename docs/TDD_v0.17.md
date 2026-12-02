# Cruise Passenger and Crew Operations Portal
## Technical Design Document — v0.17

**Date:** 31 October 2026  
**Language:** ASD-STE100 Simplified Technical English style  
**Scope:** Phase 1 implementation with fictional data. Include later-phase constraints only when they affect current architecture.

Read this technical design together with PRD v1.2. The PRD is authoritative for product behavior, business rules and phase scope. This TDD is authoritative for approved technical choices, system boundaries, consistency rules and implementation constraints. An example or unfinished feature contract must not introduce new product behavior. Final implementation-level contracts are defined with the applicable feature.

---

## 1. Architecture and technology

### 1.1 Selected technology and application design

| Part | Selected technology |
|---|---|
| Backend | Java **25 LTS**, Spring Boot **4.1.2** |
| Module boundaries | Spring Modulith **2.1.2** |
| Database | PostgreSQL **18.6**, one `public` schema |
| Database migrations | Flyway with versioned SQL files |
| Persistence access | Spring JDBC. Do not use JPA or Spring Data JPA in Phase 1. |
| Frontends | Two separate React + TypeScript + Vite single-page applications (SPAs) |
| Files | Private S3-compatible object storage |
| Backend design | One modular monolith with the modules in §2.1 |

Test patch updates before using them. Deploy the two SPAs separately. Both use one shared Spring Boot application and one logical database. Modules communicate through approved Java public interfaces, not internal HTTP microservice calls. Use direct Java calls for operations that need an immediate answer. Persist reminder and notification jobs in PostgreSQL; do not add a message broker or Spring Modulith event-publication registry for Phase 1.

Group frontend files by user workflow within each app. Keep component tests beside the components they cover.

### 1.2 Deployment architecture

```text
Passenger SPA               Staff SPA
    |                           |
Same-origin API proxy    Same-origin API proxy
    |                           |
    +--------- Spring Boot -----+
                   |
               PostgreSQL
                   |
          Private object storage

Image registry and backups are separate services.
```

Phase 1 uses the cloud deployment detailed in Section 8, with fictional data and simulated scans. Each SPA proxies its same-origin `/api/v1` requests to the backend. Preserve the correct host-only cookie behavior and CSRF protection when forwarding requests. Use a configurable S3-compatible storage endpoint and credentials; do not bind application code to a particular object-storage provider.

### 1.3 Ship-local offline constraint

**Core onboard functions must operate over the ship's local network without external internet access.** The ship-local deployment must provide local frontend hosting, backend, database, file storage, authentication and background processing. No core onboard function may require a cloud identity provider, remote database, external CDN, cloud message broker or cloud-only file storage.

Passengers must be able to use the ship-local portal through onboard Wi-Fi without purchasing external internet access. Ship-local deployment and validation belong to Phase 2. The cloud-to-ship exchange mechanism remains to be designed; see Section 10.

---

## 2. Backend modules

Each module owns its data and private implementation. Other modules use only the owner's public API, including where a relational foreign key connects tables from different modules.

### 2.1 Module ownership

| Module | Owns | Public responsibilities |
|---|---|---|
| **Voyage** | Ship, voyage, status, ship-day settings and permanent cabins | Voyage status, dates and ship time |
| **Passenger** | Booking groups, voyage-specific passengers, credentials, cabin assignments, participation and movement | Eligibility, adult status, group membership and onboard state |
| **Staff & Access** | Staff identities, credentials, independent sessions, roles, venue assignments, administrator rights and staff identity history | Authenticated actor, permissions and resource-access checks |
| **Dining** | Restaurants, sessions, menus, reservations, attendees, attendance and dining state history | Discovery, reservation queries/commands and attendance results |
| **Activity** | Venues, voyage-specific sessions, saved items, reservations, attendance and activity corrections/history | Discovery, reservation queries/commands and attendance results |
| **Notification** | Announcements, recipients, dismissals, reminders and jobs | Message commands and passenger message queries |
| **Payment** | External manual payments, charges, refunds, allocations and payment change history | Authorized payment-record operations |
| **Passenger Plans** | Combined passenger views without copied reservation records | Itinerary, saved and managed-reservation queries |
| **Dashboard** | Calculated current-voyage results, not additional source records | Operational queries |
| **Audit** | Central security, administrative and cross-cutting audit events | Authorized immutable audit write/read operations |

**History ownership:** Business modules own their operational state and correction history. The Audit module owns the central audit trail. When an operation requires both, the responsible business module preserves its domain history and records the required central audit event through the Audit public API. Central audit events do not replace required domain histories; a history record does not replace a required audit event. Do not give the Audit module direct ownership of another module's private tables.

### 2.2 Encapsulation and public interfaces

Organize Java modules by business responsibility. Update this TDD in the same pull request when the module list, ownership, or allowed dependencies change. Use feature-first Java packages. Each module has a public API area for interfaces and immutable `record` DTOs. Exchange UUIDv7 identifiers and immutable DTOs; map DTOs manually initially. Never import another module's private classes or use its repository.

**Feature structure decision, 28 November 2026:** Each database-backed HTTP feature has a controller, a service and a repository in the module that owns its data. The controller handles HTTP only. The service owns the business rules, the current authorization and the lock order, and it joins the request transaction (§4.3). The repository runs the SQL for tables of its own module. A service can be thin.

These features are exceptions:

1. Portal authentication routes and two-phase file uploads stay in the portal request handling. The data decision below does not apply to them.
2. A module that owns no tables, such as Passenger Plans or Dashboard, has no repository. Its service calls other modules' public APIs.
3. Object storage and malware scanning use adapters, not repositories.

The portal request handling owns the commit boundary of each protected request. The owning module owns the business rules inside that transaction.

Inside a module, put each capability in its own package with its controller, service and repository. Do not add application-wide controller, service or repository packages. The `api` package is the only part of a module that other modules use. Put portal request handling in the `portal` package of `passenger` and `staffaccess`. Put code that several modules share in the root package `com.cruiseportal`. A new direct subpackage of `com.cruiseportal` is a new module and needs a §2.1 change.

**Naming decision, 28 November 2026:** Name the classes of a capability as follows:

- **Controller:** `<Capability>Controller`. When both portals use a capability, use one controller for each portal: `Passenger<Capability>Controller` and `Staff<Capability>Controller`.
- **Service:** `<Capability>Service`. When the reads and the writes of a capability have different rules, use two services: `<Capability>CommandService` for the writes and `<Capability>QueryService` for the reads.
- **Repository:** `<TableGroup>Repository`.

**Data decision, 28 November 2026:** Use these records for a capability. Put them in the capability package. Do not add `dto` or `domain` packages.

- **HTTP records:** Name request records `<Action><Capability>Request`. Name response records `<Capability>Response` or `<Capability><View>Response`. A controller returns a response record. It never returns a `Map` or an `Object`. Put JSON annotations only on HTTP records and the shared error body.
- **Validation:** Validate request records with Bean Validation. Use manual validation where Bean Validation cannot give the required error response.
- **Services:** A service accepts and returns domain records or simple values. It never accepts or returns an HTTP record or the raw request body. The controller maps HTTP records to domain records, and domain records to HTTP records.
- **Domain records:** Use immutable records without framework annotations. A domain record can contain rules without side effects. Read projections are domain records.
- **Errors:** All modules use one shared error body. It can contain additional top-level detail fields.

Use Spring Modulith `@ApplicationModule(allowedDependencies = ...)`, `@NamedInterface` and `ApplicationModules.verify()`. Fail CI when modules have forbidden dependencies or cycles. Final interface names and method signatures are defined in feature contracts, not in this document.

### 2.3 Allowed direct dependencies

| Calling module | May call |
|---|---|
| Voyage | Audit |
| Passenger | Voyage, Audit |
| Staff & Access | Audit |
| Dining | Voyage, Passenger, Staff & Access, Payment, Notification, Audit |
| Activity | Voyage, Passenger, Staff & Access, Payment, Notification, Audit |
| Notification | Passenger, Audit |
| Payment | Audit |
| Passenger Plans | Passenger, Dining, Activity, Notification |
| Dashboard | Voyage, Passenger, Dining, Activity |
| Audit | None |

Payment must not call Dining or Activity. The owning reservation module validates reservation context before calling Payment. A shared security adapter may use the Staff & Access public API without exposing its private repository.

**Later-phase coordination:** The dependency table is the approved Phase 1 baseline. Phase 2 early disembarkation will change passenger participation and can also require releasing future Dining/Activity allocations, replacing reservation managers, sending messages and auditing the changes. Define a coordination strategy before that workflow is built; do not add forbidden direct module calls merely to implement it. Pre-check-in, OCR, terminal, card issue, gangway, reconciliation and cloud–ship exchange must also receive explicit ownership and integration contracts in Phase 2.

---

## 3. Data architecture

The tables below are **conceptual record groups, not final SQL table names or signatures**. Final table names, columns, keys, indexes, constraints and migration order are established in feature contracts. Preserve the relationships and data ownership described here.

Use PostgreSQL `uuidv7()` for application primary keys. Keep passenger-facing booking references and immutable Staff IDs separate from internal primary keys. Use one `public` schema with module-owned tables; add selected cross-module foreign keys where they protect valid relationships without changing Java ownership. Use versioned Flyway SQL migrations and test them against PostgreSQL 18.

**Developer-selected clarification, 3 November 2026:** Spring Session JDBC tables use the framework's supported keys and timestamp representation.
This exception covers only framework session records and attributes. Application business records continue to use PostgreSQL UUIDv7 primary keys.
Session credentials remain opaque, unpredictable, and separate from Staff IDs. Flyway manages the framework tables alongside application migrations.

Store absolute event times with `timestamptz` and keep the ship-local scheduling context separately. Index booking references, session/date lookups, allocations, notification recipients and role lookups as required by implemented queries. Review retention, audit and legal-hold effects before using cross-record `ON DELETE CASCADE`.

### 3.1 Voyages, passengers and cabins

| Record group | Data and relationships |
|---|---|
| Ships and voyages (**Voyage**) | One ship, multiple voyages; voyage dates, status and ship-day settings |
| Booking groups (**Passenger**) | Voyage link, **globally unique booking reference**, primary passenger |
| Passengers (**Passenger**) | Booking-group link; passenger is voyage-specific, not a reusable global identity |
| Passenger credentials (**Passenger**) | Individual PIN hash and temporary-PIN state |
| Cabins (**Voyage**) | Permanent ship cabins |
| Cabin assignment history (**Passenger**) | Voyage-specific passenger/cabin links, including active and earlier assignments |

The relationship is one voyage to many booking groups to many passengers. Do not store a redundant direct voyage link on each passenger when it follows from the booking group.

Enforce that a group's primary passenger belongs to that same group, using a composite foreign key or equivalent database protection. The circular reference needs an explicit insert order, temporary null handling or deferred constraint checks within a transaction.

Each passenger has zero or one active cabin assignment at a time. Multiple passengers can share a cabin; one booking group can span cabins. Prevent overlapping active assignments, retain history and validate ship/voyage/passenger/cabin consistency. Do not introduce a cabin-capacity or automatic cabin-transfer rule. Select current voyage/cabin occupants for cabin-targeted notifications.

Represent voyage participation separately from physical onboard/ashore location. Define detailed Phase 2 states and transitions with that feature.

### 3.2 Dining records and invariants

| Record group | Data |
|---|---|
| Restaurants and dining sessions | Permanent restaurant; voyage-specific interval, capacity and booking settings |
| Reservation headers | Session, original creator, current manager, reservation status (PRD 8.4: no staff-managed state) |
| Reservation attendees | Per-passenger allocation and current state |
| Dining attendance | Reserved/walk-in admission in one model, with optional attendee association |
| Dining state history | Prior reservation/attendee states |
| Menus, items and files | Base structured menu data and published files |
| Session menu overrides | Complete-menu, individual-item, file and addendum changes |

Calculate allocated capacity from active reservation-attendee places and admitted walk-ins. **Do not store an allocated-place counter.** Do not count an admitted reserved attendee again as a walk-in. One passenger must not have multiple active reserved places in the same session, including across reservation headers. Enforce that invariant through application validation and race-safe database protection. Keep reservation status separate from attendee status and preserve required state history.

The locking and atomic-write procedure is defined in Section 4.1. The exact database constraint for overlapping dining sessions remains open. A PostgreSQL range exclusion constraint with half-open intervals is a candidate; do not assume the Activity rule for excluding cancelled sessions applies to Dining.

Dining entry scans cannot establish live restaurant occupancy.

### 3.3 Reservation time calculations

Implement the approved booking windows, grace periods, late-admission cutoffs, attendee changes and manager succession using effective session settings and the applicable ship-local time context. Keep these calculations distinct; booking closure does not by itself define a cancellation or attendee-change cutoff. A ship-local timezone change must not silently shift existing schedules or reminders while its effect remains an open product decision.

### 3.4 Activity records and state

| Record group | Data |
|---|---|
| Venues and activity sessions | Permanent venue; voyage-specific name/type/details, schedule, actual times, capacity and cutoffs |
| Reservation headers and attendees | Per-session reservations and individual allocations |
| Attendance state and events | Present state plus entry, exit and correction records |
| Saved activities | Passenger/session association |
| Actual-time corrections | Previous/new time, reason, actor and server timestamp |

Store activity details in voyage-specific sessions, not a global reusable activity catalog. Activity owns reservations and attendees. A current-state table plus history/events is a candidate attendance implementation, not a finalized storage contract. Preserve required correction history immutably; full event sourcing is not required.

For venue scheduling, consider a conditional PostgreSQL range exclusion constraint over **uncancelled** sessions, with half-open intervals to allow back-to-back sessions. Final constraint syntax is deferred. Validate both venue assignments for transfers. Do not derive published schedules or reminder changes from actual-time corrections.

Keep four independent aspects of activity session state:

| Aspect | Representation |
|---|---|
| Cancellation | Scheduled or cancelled |
| Actual start | Nullable, staff-confirmed server timestamp |
| Actual end | Nullable, staff-confirmed server timestamp |
| Attendance closure | Open or closed |

Do not infer actual times or closure from scheduled times. Apply the PRD's separate scan and supervision rules according to activity type. For ordinary reservable sessions, retain a per-session optional exit-scan setting. Cancellation and restoration must preserve the required reservation/history and notification effects. Supervised-child activity workflows remain Phase 3.

### 3.5 Staff and access records

| Record group | Data |
|---|---|
| Staff accounts and identity versions | Stable Staff ID, account state and protected identity history |
| Staff credentials | Password hash and temporary recovery credentials |
| Staff sessions | Independent session state and last qualifying foreground action time |
| Shared venue roles and permissions | Configurable roles, their permissions and assignment relationships |
| Restaurant and activity assignments | A staff member's role at each assigned venue, effective across voyages |
| Administrative permissions | Permissions separate from ordinary venue roles |
| Later document warnings | Expiration notices and acknowledgment history |
| Later CSV import | Import jobs, row outcomes and preview/errors |

Use the account states `PENDING_ACTIVATION`, `ACTIVE`, `DISABLED` and `ARCHIVED`. Preserve historical Staff ID and identity attribution. Account disabling and password resets revoke applicable active sessions; temporary recovery credentials expire after **24 hours** and require change at the next login.

Phase 1 needs manual account handling, authentication, independent sessions, essential protected identity data, shared roles, venue assignments, impact previews and audit. CSV import, advanced duplicate handling, rehire/restoration and document-warning workflows belong to later work; their records must fit the same ownership model.

### 3.6 Notifications, payments, derived views and audit

| Owner | Conceptual data or strategy |
|---|---|
| Notification | Announcements, targeting, recipients, dismissal history, passenger notifications, reminder preferences and durable jobs |
| Payment | Individual attendee charges, manual external payments, allocations, refunds, adjustments and change history |
| Passenger Plans | Compose queries from source-owning modules; do not copy reservation records |
| Dashboard | Query current operational sources; no warehouse or summary tables initially |
| Audit | Central immutable audit events; domain-specific histories stay with their owning modules |

Model charges per reservation attendee, separately from external payments, allocations, refunds, adjustments and their histories. Preserve the agreed amount and currency with each charge, calculate reservation totals from individual charges and expose attendee-level settlement results for admission checks.

Use Java `BigDecimal`, PostgreSQL `NUMERIC(19,2)` and ISO 4217 currency codes. Apply the approved rounding rule to final attendee charges before summation. The Payment module records external transactions; it does not process them.

Persist announcement targeting, recipient delivery/history and passenger-specific dismissals. Derive recipients from the appropriate voyage, group, cabin or session relationship. Central audit events must capture applicable actor/Staff ID, time, action, target, outcome and required reasons or old/new values without copying entire confidential documents.

---

## 4. Backend transactions and workflows

### 4.1 Dining reservation consistency

For a dining reservation creation or capacity-changing operation:

1. Resolve the authenticated passenger from the server session. Check attendee eligibility, booking-group membership and effective ship-local reservation rules; do not trust client-supplied identities.
2. Check duplicate active attendee allocations and other applicable session rules.
3. Lock the affected dining-session row with `SELECT ... FOR UPDATE`. Re-read allocated places under the lock.
4. Verify remaining capacity. Save the reservation, attendee allocations and required history in **one PostgreSQL transaction**.
5. Return the reservation identifier, per-attendee results and consistent passenger view.

Use the same session lock for reservation changes, individual manual no-show releases and permitted walk-ins. Concurrent requests for the last available places cannot both commit if doing so exceeds capacity. A successful reservation does not count as admission. Preserve the unique-active-place database invariant described in Section 3.2.

### 4.2 Other domain operations

- **Activity reservations:** Use Activity-owned transactions and its applicable eligibility and capacity rules. Do not assume that every Dining-specific rule also applies to Activity.
- **Payments and admission:** Keep payment allocations separate from reservation confirmation. The owning Dining/Activity module evaluates attendee-level settlement when applying the approved admission rules.
- **Activity transfers:** Check permissions at source and destination venues; validate schedule, venue/reservation capacity and attendance constraints. Lock affected records in a consistent order to reduce deadlocks. Do not automatically cancel reservations to enable a transfer.
- **Activity changes:** Record explicit actual-time confirmations and corrections with actor, reason, prior/new values and server time. Update published schedules, cutoffs and reminders only for the corresponding authorized schedule change, not an actual-time correction.
- **Notifications:** Persist required jobs together with the relevant domain change where possible. Use duplicate-safe job processing; Section 7 describes the worker.
- **File changes:** Use the staged-upload and partial-failure strategy in Section 7. Database and object storage do not share a transaction.

### 4.3 Request transaction boundary

**Developer decision, 28 November 2026.** These rules apply to each protected request in both portals. F-05, F-06 §4 and F-07 define the session, CSRF, lock-order and renewal details.

1. The portal request handling opens one PostgreSQL transaction for the request and commits it. It holds the session row lock until commit.
2. Do not send response bytes or cookies before the transaction commits.
3. A service joins the request transaction. It does not open its own transaction, unless a feature contract defines a separate one.
4. A rejected business write leaves no partial change. The session renewal and the required denial audit of that request still commit.

---

## 5. REST API design

Passenger and staff APIs have separate, binding namespaces: `/api/v1/passenger` and `/api/v1/staff`. Use JSON DTOs, appropriate HTTP methods, pagination where needed, stable machine-readable error codes, request IDs and generated OpenAPI documentation. Final operation paths, DTO fields, pagination contracts and error bodies are feature-level contracts, not examples in this TDD.

Resolve passenger identity from the server session and verify each attendee in group operations. Staff APIs must enforce both the effective permission and applicable restaurant/activity assignment; frontend visibility is never authorization. Apply CSRF protection to state-changing requests. Define retry identifiers and idempotent results for duplicate writes in the relevant feature contract. Generate OpenAPI from the implemented Spring Boot backend; generating frontend types from it is optional. Do not expose test-only endpoints or seed data in production.

---

## 6. Authentication and security

### 6.1 Authentication, sessions and rate limits

Use Spring Security and revocable database-backed server sessions, such as Spring Session JDBC. Do not use independent long-lived JWTs that cannot be revoked immediately.

Passenger login uses **booking reference + individual PIN** and must identify exactly one passenger. The backend permits minors to sign in but prevents them from managing reservations. The PIN generation and collision-resolution design must preserve the existing two-field login.

**Phase 1 fictional credentials:** Seed fictional passengers with individual, already-activated PINs. These records represent passengers who have completed the first-login PIN change. Store PINs as approved hashes and apply the normal authentication security rules. Do not implement temporary-PIN issue or mandatory first-login PIN change in Phase 1.

**Phase 2 credential issue:** Each passenger receives an individual temporary PIN and must change it at first login. Implement the temporary-PIN issue and mandatory change workflows in Phase 2.

For passenger PINs and staff passwords, use Argon2id with the following settings:

| Parameter | Value |
|---|---|
| Memory | **64 MiB** |
| Iterations | **3** |
| Parallelism | **1** |
| Random salt | **16 bytes** per credential |
| Hash output | **32 bytes** |

Benchmark on the actual server. Do not reveal which credential was incorrect. Avoid blocking the shared onboard Wi-Fi IP address.

| Login protection | Staff | Passenger |
|---|---|---|
| Failed attempts | **5** per Staff ID in **15 minutes** | **10** per individual passenger in **15 minutes** |
| Temporary restriction | **15 minutes** | **5 minutes** |

**A failed PIN does not necessarily identify a passenger.** Finalize the safe attribution and abuse-limiting design before implementing per-passenger lockouts. Do not change the login fields or silently fall back to booking-group-wide lockouts. Passenger session inactivity duration is also undecided; do not assume the staff duration applies.

**Passenger credential decision, 7 November 2026:** The developer approved these rules. The [F-09 contract](contracts/F-09-passenger-login.md) defines their details.
- A PIN is exactly 6 ASCII digits. Two passengers in one booking group must not have the same PIN. A group-bound keyed lookup value (`HMAC-SHA256(key, "passenger-pin:" + bookingGroupId + ":" + pin)`, amended 2 December 2026 by [SEC-08](contracts/SEC-08-passenger-login-hardening.md)) with a database unique constraint enforces this rule.
- Failed attempts count against one guard per canonical booking reference. Amended 2 December 2026 by [SEC-08](contracts/SEC-08-passenger-login-hardening.md): the limit is uniformly 10 failed attempts in 15 minutes regardless of booking-group size or existence, with progressive restriction backoff (`5 min -> 15 min -> 60 min`) resetting after 24 hours without restrictions. A successful login does not clear the guard.
- A passenger session ends after **30 minutes** without a qualifying foreground action.

### 6.2 Staff sessions and authorization

Staff login uses immutable Staff ID and password. Multiple independent sessions are allowed. Track each session's last qualifying foreground action. End it after **30 minutes** without such an action. Polling, background requests and downloads do not reset the timer, except the requests that PRD §15.8 lists as exceptions. Define qualifying actions in the staff-session feature contract.

Preserve current-session logout and account-wide session revocation after account disabling or password reset.
Changes to roles and permissions affect subsequent authorization checks.

**Session scope decision, 6 November 2026:** PRD Section 15.8 defers session viewing and individual revocation indefinitely.
Do not add their APIs or screens in Phase 1. Retain the database-backed session architecture and independent inactivity timers.
When the deferred functions are implemented, support individual revocation. Record the reason and audit when an administrator revokes another staff member's session.

Store fine-grained permissions and shared configurable venue roles in PostgreSQL. Validate resource assignment and permission for every protected operation. Keep administrative permissions distinct and deny access unless authorized; a role at one venue grants no access at another. Support an audited impact preview before shared-role changes. Exact permission identifiers and the complete matrix—including external payment records and restricted corrections—belong to feature contracts.

**Framework authorization decision, 28 November 2026:** Each portal declares its public routes explicitly. Every other route of a portal requires the principal of that portal. Deny every path that no portal declares. Check resource permissions and venue assignments in the service, against current, locked state.

### 6.3 Cookies, private objects and logging

| Cookie property | Setting |
|---|---|
| Scope | Host-only, `Path=/` |
| `Secure` | Enabled |
| `HttpOnly` | Enabled |
| `SameSite` | `Lax` |
| Lifetime | Browser-session cookie; expiration is server-controlled |

Rotate session IDs after login. Use HTTPS and CSRF protection on state-changing requests. Keep passenger and staff authorization separate.

Protect private objects through backend authorization. Validate uploaded type, size and content; apply appropriate malware scanning, safe names, MIME types and content-disposition headers. The fictional-data cloud deployment can disable only the malware scan of menu files; see the [F-10 contract](contracts/F-10-cloud-deployment.md) Decision 6 and [D-01-D-02 contract](contracts/D-01-D-02-dining-menus.md) Decision 9. Never publish identity-document images publicly. Do not log PINs, cruise-card credentials, protected personal information, document contents or other secrets. Apply least-privilege service credentials and protect audit history from ordinary edits.

---

## 7. Background processing, files and composed views

### 7.1 Durable notification jobs

Use a PostgreSQL-backed job table and Spring Boot worker, without a message broker.

| Worker behavior | Setting |
|---|---|
| Poll interval | **30 seconds** |
| Batch size | **100** jobs |
| Maximum attempts | **5** |
| Retry delays | **1, 2, 5 and 15 minutes** |
| Multiple workers | Claim jobs with PostgreSQL row locking |
| Duplicate protection | Idempotent processing |
| Due time | UTC with preserved ship-local context |
| Exhausted retries | Retain failure for review or authorized retry |

Persist jobs when the domain operation requires a message. When a published schedule changes, update its affected reminder jobs; an actual-time correction does not change published schedule reminders. A ship-local timezone change must not silently reschedule existing jobs while its product effect is undecided. Notification delivery in Phase 1 does not introduce SMS, push or passenger email without an additional requirement. The later pre-check-in correction workflow includes its required email delivery.

### 7.2 Object storage lifecycle

Stage uploads, validate them and store metadata in PostgreSQL before publishing. If a replacement fails, keep the previous published object available. Retire unused objects through retryable deletion records and orphan detection; storage operations cannot share the database transaction.

| Cleanup action | Setting |
|---|---|
| Abandon inactive temporary upload | **60 minutes** after last activity |
| Background cleanup interval | **15 minutes** |
| Failed deletion | Retry and retain failure information |
| Active or referenced file | Do not delete while a valid operation needs it |

Future restricted-export files have stronger lifecycle constraints than ordinary temporary uploads: access revocation and approved disposal may require immediate invalidation, interruption and deletion. They must not be managed solely by ordinary temporary-file expiry. Deletion of historical object backups remains a separate production blocker described in Section 8.5.

### 7.3 Passenger and dashboard queries

Compose **My Itinerary**, **Saved Activities** and **Managed Reservations** through queries to the source-owning modules; do not duplicate reservation data. Apply each view's passenger identity and ownership filters. An item saved and reserved must not appear twice in My Itinerary, while a managed reservation does not by itself make its manager an attendee.

Build the current-voyage dashboard from source modules, without an initial reporting warehouse, cached summary system or historical analytics. Final query joins and aggregations belong to the dashboard feature contract. Keep reservation allocation, attendance and onboard/ashore measurements distinct. Dining entry scans cannot establish live occupancy.

### 7.4 Scanner integration boundary

Use one frontend scanner abstraction for simulated Phase 1 scans and future hardware-specific readers. Keep scanner transport and device protocols outside business workflows; exact adapter names and method signatures are not approved. Send opaque credentials to backend validation, prevent duplicate processing, and never place credentials in URLs or logs. Future gangway scans identify passengers but do not authorize movement without explicit staff confirmation. Offline readers must not independently authorize queued movements.

---

## 8. Infrastructure and recovery

### 8.1 Phase 1 environments

Phase 1 has two environments (developer decision, 27 November 2026, [F-10 contract](contracts/F-10-cloud-deployment.md) Decision 14):

| Environment | Where it runs | Data | Configuration |
|---|---|---|---|
| `local` | Docker Compose on the developer workstation (§8.1.2) | Fictional | Spring profile `local`, root `compose.yaml` |
| `demo` | The cloud components of §8.1.1 | Fictional, reset on a schedule | Spring profile `demo`, `infra/demo/`, GitHub environment `demo` |

The name `prod` is kept for a later environment with real users. Terraform gives each AWS resource that supports tags an `Environment` tag.

#### 8.1.1 Cloud components

| Component | Selected implementation |
|---|---|
| Passenger SPA | nginx container on the backend host, at its own hostname on the project domain through a Cloudflare Tunnel (developer decision, 25 November 2026; previously Cloudflare Pages) |
| Staff SPA | Separate nginx container on the backend host, at its own hostname on the project domain |
| Same-origin API | Each SPA's nginx proxies `/api/v1/...` to the backend |
| Backend host | AWS EC2 `t4g.small`, **2 vCPU / 2 GiB**, ARM64 |
| Region/network | `ap-southeast-1` (developer decision, 24 November 2026; previously `us-east-1`), initially public IPv4 |
| Application/database | Docker Compose: Spring Boot and self-managed PostgreSQL 18 |
| Database persistence | EBS disk |
| Object storage | Private AWS S3 bucket in the same region, through the S3 API (developer decision, 24 November 2026; previously Cloudflare R2) |
| Backend image registry | Amazon ECR |
| Demo backup storage | Private, encrypted AWS S3 |

Use **Terraform** for VPC, EC2, EBS, network controls, IAM and S3 backup resources; protect Terraform state and secrets. Use **GitHub Actions** for build, checks and deployment and short-lived AWS OIDC authentication, not stored long-lived AWS keys. Build ARM64 backend images, publish them to ECR and deploy approved versions.

The [F-10 contract](contracts/F-10-cloud-deployment.md) gives the deployment details: the tunnel, the proxy forwarding rules, configuration, Terraform stacks and workflows.

Administer EC2 through **AWS Systems Manager**, without a public SSH port. Check Flyway migrations before a release and application health afterward. Keep a previous backend image for recovery; reverting an image does not undo a database migration. Measure memory use on the 2-GiB host and increase capacity if Spring Boot and PostgreSQL require it.

#### 8.1.2 Local development environment

Use **Docker Compose** for Phase 1 local development and verification. Run the passenger SPA, staff SPA, Spring Boot backend and PostgreSQL 18 in containers. Run other required local services in containers. Add a local S3-compatible object-storage service when an implemented feature needs file storage.

The local environment must support same-origin API requests, the approved session and CSRF controls, Flyway migrations, automated integration tests and browser end-to-end tests. Developers must be able to implement and verify Phase 1 features without a cloud deployment.

Keep local and cloud configuration separate. Do not store secrets in the repository. Preserve the approved application architecture in both environments. Final Dockerfile and Compose details belong to project foundation implementation.

### 8.2 Monitoring

Use **CloudWatch**, the CloudWatch agent where necessary, **Spring Boot Actuator** and **AWS Budgets**. Monitor CPU, memory, disk, instance state, service/database health, HTTP errors, notification failures and backup failures. Include structured logs and request IDs without storing secrets or protected personal information.

### 8.3 Fictional-data backup and restoration

This backup plan is **for the Phase 1 demonstration only**. The early cloud deployment stops the server outside its running hours and backs up on each running day; see the [F-10 contract](contracts/F-10-cloud-deployment.md) Decisions 1a and 11:

1. Use PostgreSQL `pg_dump` **daily**.
2. Encrypt the logical backup and store it in private AWS S3.
3. Retain backups for **7 days**.
4. Monitor backup failures and record the required recovery logs.
5. Test isolated database restoration **monthly**, including a simulated database failure.
6. Restrict backup access through IAM.

This plan does not prove compliance with immediate deletion of backups containing disposed real passenger records and must not be reused unchanged for real-data production.

### 8.4 Ship-local deployment and integration constraints

In Phase 2, run local SPA hosting, Spring Boot, PostgreSQL and private object storage on the ship network. Core onboard operation must survive loss of **external internet**, and passengers must reach the portal over onboard Wi-Fi without buying internet access. Failure of the local server or local network instead requires the approved manual safety/reconciliation process; independent offline scan authorization is not allowed.

The cloud-to-ship transfer of pre-check-in data requires authenticated encrypted communication, retries, duplicate/replay protection, conflict handling and audits. Do not silently overwrite verified local data. Validate scanner hardware, browser compatibility, local DNS and trusted HTTPS certificates. Passengers must not be required to install a custom certificate.

### 8.5 Real-data backup disposal blocker

**Production blocker:** After approved disposal of real passenger records, every affected database and file-storage backup must be removed immediately and removal must be confirmed before reporting success.

PostgreSQL physical backups, WAL archives, restore chains, snapshots and versioned objects can still contain disposed records. Deleting part of a backup chain may break later restore coverage. Removing active rows, waiting for backup expiry or destroying encryption keys without removing required copies does **not** by itself meet the requirement. Select and test a backup/storage strategy that meets both disposal and recovery needs before real-data deployment.

---

## 9. Architectural verification

Verify approved architectural decisions and important failure modes through the relevant feature contracts and tests:

| Area | Technical verification |
|---|---|
| Module integrity | Spring Modulith allowed dependencies, public boundaries and cycles in CI |
| PostgreSQL | Flyway migration execution, FK/uniqueness/interval constraints, rollback and race conditions on PostgreSQL 18 |
| API and authentication | Server-side authorization, CSRF, session expiry/revocation, rate limits, wrong-venue and cross-group access |
| Reservations and attendance | Atomic changes, race-safe capacity and uniqueness, state/history consistency and duplicate request handling |
| Background jobs and storage | Retry/idempotency, missed or duplicate jobs, partial file publication and cleanup failures |
| Request pipeline | Default denial, no response before commit, renewal after rejected writes |
| Deployment and recovery | Terraform provisioning, ARM64 image compatibility, OIDC, monitoring, migrations, backup restoration and failure recovery |
| Later-phase boundaries | Ship-network outage operation, real scanners, secure synchronization, child safety and verified data disposal when those features are implemented |

Use database integration, module, API authorization and end-to-end tests where appropriate. Test failure cases, not only successful paths. Phase 1 fictional-data and simulated-scanner tests do not establish ship-local hardware, outage or real-data compliance. Detailed acceptance cases, final SQL and route definitions belong in feature contracts and executable tests; implementation order belongs in the implementation plan.

---

## 10. Open decisions and implementation gates

The following decisions are not authorized defaults. Record their approved outcomes in the PRD when they change product behavior, and in the TDD or the corresponding feature contract when they define implementation.

| Authority | Decision or unfinished contract | Required before |
|---|---|---|
| Product (PRD) | Reservation cancellation and attendee-modification cutoffs, distinct from booking closure. Complimentary dining resolved on 8 November 2026 (PRD 8.3). Activities and paid dining remain open. | Completion of reservation changes |
| Product (PRD) | Adult age threshold and age reference date. Resolved on 8 November 2026 (PRD 8.2). | Completion of group reservation eligibility |
| Product (PRD) | Reservation without an eligible adult attendee. Resolved on 10 November 2026: the system cancels the reservation, with no staff-managed state (PRD 8.4). | Completion of reservation changes |
| Product (PRD) | Effect of ship-local timezone changes on published schedules and reminders | Timezone-change behavior and dependent jobs |
| Technical | Passenger PIN generation, within-group collision handling and attribution of failed PIN attempts to an individual passenger without a third login field. Resolved on 7 November 2026 (§6.1). | Passenger login and lockout completion |
| Technical | Passenger session inactivity duration. Resolved on 7 November 2026 (§6.1). | Passenger authentication completion |
| Technical | Exact qualifying foreground actions for the staff inactivity timer | Staff-session completion |
| Feature contract | Final SQL schema/migrations, constraints and indexes | Affected feature implementation |
| Feature contract | Exact REST routes/DTOs/errors, permission matrix and retry/idempotency contracts | Affected protected or write API |
| Feature contract | Dining/Activity interval constraints, Activity attendance history storage, dashboard query shape | Affected feature implementation |
| Infrastructure | Actual same-origin proxy mechanism and cookie/header forwarding. Approved in the [F-10 contract](contracts/F-10-cloud-deployment.md) Decisions 2–4 (24 November 2026). Revised on 25 November 2026: nginx on the server behind tunnel hostnames on a custom domain (Decision 12). U1 is closed. | Phase 1 cloud deployment |
| Phase 2 architecture | Cross-module coordination for early disembarkation; ownership of check-in, gangway, card, OCR and reconciliation | Affected Phase 2 workflow |
| Phase 2 architecture | Scanner device/protocol/credential format, local DNS/HTTPS and browser support | Ship-local hardware integration |
| Phase 2 architecture | Cloud–ship transfer authentication, retries, replay protection, conflict resolution and audits | Cloud–ship synchronization |
| Real-data production | Deletion of every affected database/object backup while preserving an acceptable recovery path | Processing real passenger data |

An unfinished contract must not be treated as an approved implementation decision. Do not claim that real-data production, ship-local operation or advanced safety requirements are complete until the corresponding designs and tests satisfy them.
