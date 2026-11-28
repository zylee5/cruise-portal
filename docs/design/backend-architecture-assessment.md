# Backend architecture assessment

**Status** — Approved by the developer, 28 November 2026. This document is the reference for the ARC tasks in the Phase 1 plan. The PRD, the TDD, the contracts and the plan hold the binding rules. This document does not authorize implementation.

**Baseline** — `origin/main` at `2bba99e` (PR #66, ORG-01). The local task commit `39bc7a6` has the same tree (`4306c5a`). Every line reference below is to that tree.

**Inputs** — [AGENTS.md](../../AGENTS.md), an earlier architecture handoff (not retained), [PRD v1.2](../PRD_v1.2.md), [TDD v0.17](../TDD_v0.17.md), the [Phase 1 plan v1.11](../IMPLEMENTATION_PLAN_Phase1.md), the F-05, F-06, F-07, F-09, D-01-D-02 and R-03 contracts, all backend source (127 Java files) and the backend tests. The handoff, the TDD and the plan are prior opinions here, not conclusions.

**Applied amendments** — On 28 November 2026 the developer approved the resulting changes to TDD §§1.1, 2.2, 4.1, 4.3, 6.2 and 9, PRD §15.8, F-06 §4, F-07 Decision 2, F-09, the Phase 1 plan and AGENTS.md. Line references below describe the code and documents before those changes.

---

## 1. Conclusion

The backend is correct where it matters most, and its tests prove much of that. Its central guarantee is simple and strong. Each protected request runs in **one PostgreSQL transaction** that the portal adapter opens. The adapter locks the session row, validates CSRF, runs the business operation, decides session renewal, commits, and only then writes the response. Revocation races, F-07 renewal after rejected writes, receipts and audit atomicity all depend on that single boundary.

The problems are not in that boundary. They are in four other places:

1. **The HTTP edge.** Two terminal filters route with regular expressions, parse JSON into string maps, derive field errors from exception messages and hand-build OpenAPI.
2. **Class size and mixed roles.** `StaffAccessService` (595 lines), `DiningMenus` (734), `DiningReservations` (536), `StaffAccountManagement` (527) and `StaffVenueManagement` (516) each mix HTTP parsing, rules, locks and SQL.
3. **The global staff lock.** It covers object storage calls and Argon2id work. Its waiters hold pool connections.
4. **Query fan-out.** Passenger dining reads issue several queries for each session and each person.

Approved-rule deviations exist in two places:

1. **Session renewal by background requests and downloads** (PRD §15.8, F-07, F-09). The staff entry page reload, staff menu downloads, file-status polling and the passenger menu download renew the session. **Developer decision, 28 November 2026:** keep this behavior (Q7). No task in the roadmap changes it. PRD §15.8, TDD §6.2, F-07 and F-09 now record this exception.
2. **Passenger login hashing.** Passenger login hashes the PIN inside the transaction (F-05 via F-09 §4).

| Area | Recommendation | Short reason |
|---|---|---|
| 1. Controller → Service → Repository | **Adopt** as the convention for every database-backed HTTP feature, with three named exceptions and fixed role rules (§3) | One owner for each concern. The usual Spring defaults that come with it (`@Transactional` services, a repository for each table, authorization in controllers) must **not** come with it. |
| 2. Spring MVC | **Adopt after a pilot**, as the dispatcher *inside* the existing adapter transaction, with a deferred response | It removes the custom router and manual parsing. It must not move the commit boundary. |
| 3. Spring Security | **Partially adopt**: framework URL authorization with default deny | Keep the custom session, CSRF and transaction adapter. Reject the framework session and `@PreAuthorize` for venue scope. |
| 4. Spring Data JPA | **Reject** (general, per module and hybrid). Keep Spring JDBC. | The design depends on savepoints, advisory locks and exact SQL error timing. JPA breaks each of these in this codebase. |

---

## 2. One request, end to end

Trace: `POST /api/v1/passenger/dining/reservations`.

| Step | Where | What happens | Guarantee |
|---|---|---|---|
| 1 | Spring Security, passenger chain ([PassengerSecurityConfiguration:31](../../backend/src/main/java/com/cruiseportal/passenger/PassengerSecurityConfiguration.java#L31)) | The `securityMatcher` selects the chain. | Portal separation |
| 2 | [PassengerApi:124-171](../../backend/src/main/java/com/cruiseportal/passenger/PassengerApi.java#L124) | Request ID, `no-store`, HTTPS check, route lookup, body read (8 KiB limit). No transaction yet. | Bounded input before database work |
| 3 | [PassengerApi:172](../../backend/src/main/java/com/cruiseportal/passenger/PassengerApi.java#L172), [PassengerSessions:66-88](../../backend/src/main/java/com/cruiseportal/passenger/PassengerSessions.java#L66) | Transaction starts. `SELECT … FOR UPDATE` on `passenger_session`. Expiry uses `clock_timestamp()`. Eligibility check. Principal installed. | Session row lock held to commit |
| 4 | Spring `CsrfFilter` with the session-backed repository | Token compared with the header. A failure sets `403 CSRF_INVALID` and dispatch does not run. | CSRF and operation in one transaction (F-05) |
| 5 | Terminal dispatch filter ([PassengerSecurityConfiguration:38](../../backend/src/main/java/com/cruiseportal/passenger/PassengerSecurityConfiguration.java#L38)) | Handler lookup by path prefix. `AuthorizationFilter` and `DispatcherServlet` never run. | — |
| 6 | [PassengerDiningApi:72-73](../../backend/src/main/java/com/cruiseportal/dining/PassengerDiningApi.java#L72) | `PROPAGATION_NESTED` savepoint opens. | Rejection rolls back only the business write |
| 7 | [DiningReservations:62-104](../../backend/src/main/java/com/cruiseportal/dining/DiningReservations.java#L62) | Receipt advisory lock and replay check, passenger advisory locks in ascending ID order, `dining_session` row lock, capacity recount, header insert, attendee inserts, history, receipt. A `DiningProblem` rolls back to the savepoint. | R-03 lock order, capacity, idempotency |
| 8 | [PassengerApi:236-245](../../backend/src/main/java/com/cruiseportal/passenger/PassengerApi.java#L236) | Session renewal for success and for rejected results. | F-09 renewal |
| 9 | [PassengerApi:172-185](../../backend/src/main/java/com/cruiseportal/passenger/PassengerApi.java#L172) | Commit. A commit failure becomes `503`. Then status, cookie and body are written. | No success before commit |

**Lock order today.** Passenger write: `passenger_session` row → `dining-receipt` advisory → `dining-passenger` advisory (ascending) → `dining_session` row → `dining_reservation` row. Staff entry write: global staff advisory `(6006,1)` → `spring_session` row → staff receipt advisory → `dining-passenger` advisory → `dining_session` row. The two paths share only the last two resources, in the same relative order. No cycle exists. Staff session changes lock only `dining_session` ([DiningApi:190](../../backend/src/main/java/com/cruiseportal/dining/DiningApi.java#L190)) and take no passenger lock afterwards.

**Transaction ownership in practice.** TDD §2.2 says "Keep business transaction boundaries in the owning module." The code does something more precise. The **portal adapter** owns the commit boundary. The **owning module** owns the rejection boundary (the savepoint). TDD §2.2 now says this.

---

## 3. Area 1 — Controller → Service → Repository for every database-backed HTTP feature

### 3.1 The convention under review

The developer's preferred target: every database-backed HTTP feature has a controller, a service and a repository. This section assesses that convention for this codebase specifically.

**Verdict: adopt.** The three roles fit the existing features well. A uniform shape helps reviewers and both agents, and the cost of a thin service is small. I therefore **disagree with the handoff** on one point. It recommended a service only when the service owns a rule. I recommend a service in every feature, and I accept thin services.

The convention is safe only with role rules that differ from common Spring defaults:

| Role | Must do | Must not do |
|---|---|---|
| **Controller** (capability package of the owning module, §8.2) | Bind and validate HTTP input into records. Call one service method. Map the result to a response record. Declare its session-activity classification. | Run SQL. Decide a business rule or a resource permission. Start a transaction. Write response bytes or cookies (the adapter does that after commit). |
| **Service** (one for each capability, not one for each table) | Own business rules, current authorization against locked state, lock order, receipts, history, audit calls and the rejection savepoint. Call other modules only through their `api` packages. | Use `@Transactional` with `REQUIRED` or `REQUIRES_NEW` (except the documented cases in G4). Catch and hide unexpected exceptions. |
| **Repository** (module-private, one for each table group that the feature owns) | Run SQL through Spring JDBC. Map rows to records. Offer explicit lock methods such as `lockSession(id)`. | Choose lock order. Call another module. Hold state between calls. Exist for another module's tables. |

Do not add an interface for a service or repository that has one implementation. Do not add top-level `controller`, `service` or `repository` packages. Keep the roles inside each feature module (TDD §2.2).

### 3.2 Fit of each existing feature

| # | Feature (routes) | Current classes | Fit | Target and notes |
|---|---|---|---|---|
| 1 | Passenger auth: `csrf`, `login`, `session`, `logout` | `PassengerApi`, `PassengerAuthentication`, `PassengerSessions` | **Exception X1** | Stays in the portal adapter (§3.3). |
| 2 | `GET /me/voyage` | `PassengerApi` + `PassengerAuthentication.eligiblePassenger` | Fits, thin | Controller → `PassengerSummaryService` → passenger repository. Today the summary loads in step 3 of every request. |
| 3 | `GET /me/itinerary`, `GET /me/managed-reservations` | `PassengerPlansApi` → `DiningPlans`, `PassengerAccess` | **Exception X2** | Controller → service → other modules' `api` interfaces. No repository: Passenger Plans owns no tables (TDD §3.6). |
| 4 | `GET /dining/sessions`, `GET /dining/group` | `PassengerDiningApi`, `DiningStore`, `DiningReservations.forViewer` | Fits | Controller → `DiningWindowService` → `DiningSessionRepository`. The group read uses `PassengerAccess`, because Passenger owns that data. The window rule is now duplicated ([PassengerDiningApi:111-119](../../backend/src/main/java/com/cruiseportal/dining/PassengerDiningApi.java#L111) and [:135-141](../../backend/src/main/java/com/cruiseportal/dining/PassengerDiningApi.java#L135)). |
| 5 | Passenger session menu and menu file | `PassengerDiningApi`, `DiningMenus`, `MenuFiles` | Fits, plus **X3** | Service → menu repository. Object storage goes through `MenuStorage`, an adapter, not a repository. |
| 6 | Passenger reservations: create, read, add, remove, cancel, transfer | `DiningReservations` | **Best fit** | Controller → `ReservationCommandService` and `ReservationQueryService` → `ReservationRepository`. Highest value: rules, locks, receipts and views are in one 536-line class now. |
| 7 | Staff auth: `csrf`, `login`, `session`, `logout` | `StaffAccessService`, `StaffApiFilter`, `StaffCsrfTokenRepository` | **Exception X1** | Stays in the portal adapter. |
| 8 | `POST /auth/password` | `StaffAccessService.handle` | Fits, with care | A service changes the credential and revokes every session of the account. The adapter clears the cookie. Three Argon2id operations run under the global lock today ([StaffAccessService:505-512](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffAccessService.java#L505)). |
| 9 | Staff accounts | `StaffAccountManagement`, `StaffIdentityProtection` | Fits | `StaffAccountService` + `StaffAccountRepository`. `StaffIdentityProtection` stays a domain component. |
| 10 | Roles and assignments | `StaffVenueManagement` | Fits | `VenueRoleService`, `AssignmentService`, one repository. |
| 11 | `GET /audit/events` | `StaffAccessService.handle` → `AuditTrail` | Fits across modules | Controller and service in Staff & Access (permission check and `AUDIT_READ` event). The repository stays in Audit behind `AuditTrail`. Staff & Access must never read audit tables. |
| 12 | Staff venue lists, for example `GET /activity/venues` | `ActivityVenueDirectory` through `StaffVenueDirectory` | Fits, thin | After MVC, each module owns its own list controller. The `StaffVenueDirectory` registration mechanism can then go. |
| 13 | Restaurants, sessions, batch create | `DiningApi`, `DiningBatch`, `DiningStore` | Fits | The batch service keeps one savepoint for each item ([DiningBatch:47](../../backend/src/main/java/com/cruiseportal/dining/DiningBatch.java#L47)). |
| 14 | Menus, menu plan, menu files | `DiningMenus`, `MenuFiles`, `MenuContent` | Fits, plus **X1** for upload and **X3** | The upload is two-phase (D-01-D-02: authorize, read the body outside the transaction, recheck). A single service call cannot express it. |
| 15 | Entry scan, admit, release | `DiningEntry` | Fits | Keep the passenger lock before the session lock ([DiningEntry:87-89](../../backend/src/main/java/com/cruiseportal/dining/DiningEntry.java#L87)). |
| 16 | `GET /dining/sessions/{id}/reservations` | `DiningReservationQueries` | Fits | Becomes part of `ReservationQueryService`. |

Background work (`MenuFiles.poll`, `MenuFiles.cleanup`, login-guard and session cleanup) has no controller. It is outside the convention. It must reuse the same repositories and starts its own transactions, as now.

### 3.3 Justified exceptions

- **X1 — Portal pipeline routes and the two-phase upload.** These routes *are* the request transaction: session row lock, CSRF, login with hashing between two locked transactions (F-05), session rotation and cookies after commit. A service cannot own a transaction that encloses its own caller. They can move to a controller shape later, in a separate task (the handoff agrees: "Migrate login and multipart separately").
- **X2 — Composition modules without tables** (Passenger Plans now, Dashboard in M6). The service calls other modules' public APIs. A repository here would copy records or read another module's tables. TDD §§2.2 and 3.6 forbid both.
- **X3 — External I/O.** Object storage and the malware scanner are adapters beside the repository. They are not repositories, and they belong outside the request transaction where the contract permits it (finding F1).

### 3.4 Guarantees the migration must preserve

| ID | Guarantee | Evidence today | What breaks if it is lost |
|---|---|---|---|
| G1 | One transaction for each protected request. The adapter opens it before the session lock and commits it before any response byte or cookie. Services join it. Use `@Transactional(propagation = MANDATORY)` as an assertion. | [StaffApiFilter:111-121](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiFilter.java#L111), [PassengerApi:172](../../backend/src/main/java/com/cruiseportal/passenger/PassengerApi.java#L172) | A default `@Transactional` service marks the request transaction rollback-only when it throws a `DiningProblem`. The renewal and the `DENIED` audit roll back. `UnexpectedRollbackException` turns a `409` into a `503`. |
| G2 | A rejected write rolls back to a savepoint. The request transaction still commits renewal and required denial audits. | `NESTED` in [DiningApi:78](../../backend/src/main/java/com/cruiseportal/dining/DiningApi.java#L78), DiningEntry:61, DiningMenus:53, DiningBatch:47, PassengerDiningApi:43 | `DiningReservations.create` inserts the header ([:98](../../backend/src/main/java/com/cruiseportal/dining/DiningReservations.java#L98)) before an attendee insert can raise `ALREADY_IN_SESSION` ([:155](../../backend/src/main/java/com/cruiseportal/dining/DiningReservations.java#L155)). Without the savepoint, an orphan header commits. |
| G2a | Staff & Access uses a different model today. It returns `Rejected` results **without** a savepoint ([StaffAccountManagement:210](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffAccountManagement.java#L210), [StaffVenueManagement:107](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffVenueManagement.java#L107)). It is correct only while every `require` runs before the first write. Nothing enforces that order. | Inspection of the create, identity and status paths | One future `require` after a write commits a partial change. Use one savepoint helper for every write service. |
| G3 | Each batch item is isolated. | DiningBatch:47 | One failed item rolls back the whole batch, or a failed item commits half of itself. |
| G4 | `REQUIRES_NEW` only in documented cases: the demo-guard refusal audit ([StaffAccessService:63-65](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffAccessService.java#L63)) and the object-key deletion record before an external write ([MenuFiles:101](../../backend/src/main/java/com/cruiseportal/dining/MenuFiles.java#L101)). | — | Each extra `REQUIRES_NEW` takes a second pool connection while the first one holds locks. |
| G5 | Lock order as in §2. Services own the order. Repositories only offer lock methods. Recheck state after locks (F-06 §4). | R-03 step 2, R-06, F-08 | Deadlocks, or a capacity check on stale data. |
| G6 | Resource authorization runs in the service on current, locked state. Controllers and framework rules check only the portal principal. | [DiningApi:186-204](../../backend/src/main/java/com/cruiseportal/dining/DiningApi.java#L186): the restaurant comes from the locked session row. | A controller-only check skips authorization when another use case calls the service, or it checks a restaurant that changed. |
| G7 | Idempotency: replay check under the receipt advisory lock, after authorization. The receipt commits with the change. | [DiningReservations:323-346](../../backend/src/main/java/com/cruiseportal/dining/DiningReservations.java#L323), [DiningApi:205-210](../../backend/src/main/java/com/cruiseportal/dining/DiningApi.java#L205) | Duplicate reservations, or a replay that discloses a result to an actor who lost permission. |
| G8 | Module boundaries. Controllers, services and repositories live in the module that owns the data. Dining controllers serve `/api/v1/staff/dining/**` from the `dining` module. Repositories stay package-private. Cross-module calls use `api` records only. `staffaccess` never depends on `dining`. | [ModuleArchitectureTests](../../backend/src/test/java/com/cruiseportal/ModuleArchitectureTests.java), `package-info.java` `allowedDependencies` | A "staff controller" package in `staffaccess` that calls Dining internals creates a forbidden dependency and a cycle. |
| G9 | Database clock for every time rule (`clock_timestamp()`). | `now()` in each service | JVM clock skew changes expiry and booking-window results. |
| G10 | Wire contract: status codes, error codes, `fields` lists, `X-Request-ID`, `Cache-Control: no-store`, `Retry-After`, cookie attributes. | Both adapters | Frontend regressions. |

### 3.5 Severity and recommendation

- **Current problem: Medium (maintainability, review cost).** Five classes over 500 lines mix all three roles. Correctness is not affected today. The cost grows in M4, because Activity will copy the Dining patterns.
- **Risk of change: Medium.** G1, G2 and G5 are easy to break with ordinary Spring habits. Each can break while every unit test passes (§7).
- **Order.** Extract services and repositories behind the existing handlers first (no wire change). Add controllers with MVC (§4). Start with reservations, because it carries G2 and G7. Follow with staff accounts, then menus.

---

## 4. Area 2 — Spring MVC

**Current implementation.** `spring-boot-starter-webmvc` is present, but no controller exists. For both API prefixes, a terminal filter after `CsrfFilter` dispatches the request, so `DispatcherServlet` never runs ([StaffSecurityConfiguration:91-98](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffSecurityConfiguration.java#L91), [PassengerSecurityConfiguration:38](../../backend/src/main/java/com/cruiseportal/passenger/PassengerSecurityConfiguration.java#L38)).

**Problems (observed).**

| ID | Problem | Evidence | Severity |
|---|---|---|---|
| M1 | Each route is defined twice: once in a route table and once in handler string parsing. | [StaffApiRoutes:15-87](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiRoutes.java#L15) and `path.split("/")[3]`, `path.endsWith(...)` in [DiningApi:99-114](../../backend/src/main/java/com/cruiseportal/dining/DiningApi.java#L99) and [PassengerDiningApi:54-104](../../backend/src/main/java/com/cruiseportal/dining/PassengerDiningApi.java#L54) | Medium |
| M2 | Field errors come from exception messages. | [StaffApiFilter:131-144](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiFilter.java#L131) | Medium |
| M3 | OpenAPI is hand-written and has placeholder summaries such as "GET dining menu resource". TDD §5 requires generation from the backend. | [StaffApiRoutes:48-67](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiRoutes.java#L48), `PassengerApiDescription` (264 lines) | Low |
| M4 | A POST body is parsed up to three times (tree → string → tree). | [StaffApiFilter:82-86](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiFilter.java#L82) | Low |

**Useful behavior that the custom router supplies.** A migration must keep all of it:

- body limits for each route, before parsing
- request ID and `no-store` on every response, including errors
- the HTTPS check
- `400 INVALID_REQUEST` for unknown routes and wrong methods
- the route activity table and its completeness test ([StaffAuthenticationTests:414-422](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAuthenticationTests.java#L414))
- login capacity before the transaction
- the response after commit

**Recommendation: adopt after a pilot, inside the adapter.**

1. The adapter keeps the transaction (G1). After CSRF, it calls `chain.doFilter`. `AuthorizationFilter` and then `DispatcherServlet` run inside the open transaction.
2. The adapter wraps the response in a **deferred response**. Status, headers and body stay in memory until commit. `sendError` becomes an exception, so the container error dispatch cannot run outside the transaction. Files are at most 5 MB and are already fully in memory, so buffering costs nothing new.
3. Business problems map through `@ExceptionHandler` to the existing error body. The service already rolled back to its savepoint (G2). Unexpected exceptions propagate to the adapter, which rolls back, logs (F3) and returns `503`.
4. A method annotation declares the session-activity classification. The adapter reads the matched `HandlerMethod` after dispatch and applies F-07 Decision 3 to the buffered status.
5. One dispatcher for each route. During coexistence, the terminal filter passes migrated routes on and keeps the others. A test enumerates the route table and `RequestMappingHandlerMapping` and asserts that the sets are disjoint and together complete.

This design answers the handoff's open question ("describe where the lock starts, where commit occurs and when response bytes can leave"). The lock starts in the adapter before CSRF. Commit occurs in the adapter after dispatch and renewal. Response bytes leave after commit.

**Retain versus change.** Retaining costs Medium and grows with M4. Changing has Medium–High regression risk at the edge: early response commit, error precedence (`404`/`405` versus `400`), filter coverage, and a route served twice. The pilot exists to measure exactly these risks. OpenAPI generation (for example springdoc) is optional. Its Spring Boot 4.1 compatibility needs a check before any decision.

---

## 5. Area 3 — Spring Security

**What Spring enforces now.** Chain selection, filter order, CSRF token comparison through custom session-backed repositories (header only), `StrictHttpFirewall`, Argon2id encoding, no request cache, no default user store.

**What the application enforces.** Session lookup under `FOR UPDATE` with the database clock, expiry, revocation, principal installation, renewal, login rate limits, login capacity, resource permissions (`StaffAccess.requireVenuePermission`) and the HTTPS check.

| ID | Problem | Evidence | Severity |
|---|---|---|---|
| S1 | Framework authorization permits everything. The staff chain has no `securityMatcher`, so it covers every path outside `/api/v1/passenger/**`. For the API prefixes, `AuthorizationFilter` never runs. For other paths, it permits everything. No controller exists today and Actuator exposes only health, so nothing is exposed now. A future controller outside the prefixes, or an MVC route under them, is public by default. | [StaffSecurityConfiguration:75-89](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffSecurityConfiguration.java#L75), [PassengerSecurityConfiguration:36](../../backend/src/main/java/com/cruiseportal/passenger/PassengerSecurityConfiguration.java#L36) | Medium (latent) |
| S2 | Passenger login verifies the Argon2id hash inside the transaction. It holds the session row lock, the booking-reference advisory lock and a pool connection. F-09 §4 applies the F-05 rules, and F-05 says "Release the transaction before hashing the password." Staff login follows F-05. | [PassengerAuthentication:157-184](../../backend/src/main/java/com/cruiseportal/passenger/PassengerAuthentication.java#L157), [F-05:182](../contracts/F-05-staff-authentication-audit.md) | Low–Medium. Contract deviation. `LoginCapacity` bounds it to two verifications. |
| S3 | Session renewal by background requests and downloads. Four cases:<br>1. **Entry page poll.** The staff entry page calls `GET /dining/sessions/{sid}/entry` every 15 seconds ([Entry.tsx:95](../../frontend/staff/src/features/dining/entry/Entry.tsx#L95), D-03-D-05 "reloads the page data every 15 seconds"). The route is `RENEWS` (D-03-D-05 line 140, asserted by [DiningEntryHttpTests:45-46](../../backend/src/test/java/com/cruiseportal/staffaccess/DiningEntryHttpTests.java#L45)).<br>2. **Menu file poll.** Staff `GET /dining/menu-files/{fileId}/status` (every 2 seconds) and `GET /dining/menus/{menuId}` (every 2 seconds during a replacement check, [Menus.tsx:624-625](../../frontend/staff/src/features/dining/menus/Menus.tsx#L624)) renew.<br>3. **Staff download.** `GET /dining/menu-files/{fileId}` renews ([StaffApiRoutes:55-56](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiRoutes.java#L55), D-01-D-02 line 178, asserted by [DiningMenuHttpTests:51-52](../../backend/src/test/java/com/cruiseportal/staffaccess/DiningMenuHttpTests.java#L51)).<br>4. **Passenger download.** The passenger file route renews ([PassengerApi:236-245](../../backend/src/main/java/com/cruiseportal/passenger/PassengerApi.java#L236)).<br>All four conflict with F-07 line 70, F-09 and PRD §15.8. | as cited | **High** for case 1: an unattended entry device stays signed in with no limit. Medium for cases 2–4: a menu poll stops after a check ends (at most 2 minutes), and each download extends the session by 30 minutes. **Kept by developer decision, 28 November 2026 (Q7). PRD §15.8 records the exception.** |
| S4 | Duplicate session infrastructure: the attribute converter, the session query and the expiry logic exist twice. | [StaffSecurityConfiguration:31-70](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffSecurityConfiguration.java#L31), [PassengerSessions:27-88](../../backend/src/main/java/com/cruiseportal/passenger/PassengerSessions.java#L27) | Low |

**Recommendation: partially adopt.**

- **Adopt** framework URL authorization in both chains: explicit public routes, the correct portal principal on every other route of that portal, and `denyAll` for unmatched paths. Add a final catch-all chain that permits only health (and `/error` if needed) and denies everything else. This is small and independent of MVC. It becomes effective for API routes when MVC dispatch moves after `AuthorizationFilter`.
- **Keep** the custom adapter for session loading, CSRF storage, renewal and the transaction. The framework session (`SessionRepositoryFilter`, `SecurityContextRepository`) loads and saves outside a shared transaction, uses the JVM clock and releases the row lock between the CSRF check and the operation. F-05 forbids that last point.
- **Reject** `@PreAuthorize` for venue scope. The check needs the restaurant of a locked resource (G6). An annotation runs before the lock and hides its query.
- **Reject** `formLogin` and `AuthenticationManager` for login. They cannot express hashing between two locked transactions.
- **Optional:** move the shared session code into one root-package component, as `LoginCapacity` already is.

---

## 6. Area 4 — Spring Data JPA, JDBC or a hybrid

**Current implementation.** `JdbcTemplate` only. There is no JPA dependency. The SQL uses PostgreSQL features directly: `uuidv7()`, `jsonb` and `to_jsonb` history snapshots, `sha256` payload digests, transaction-level advisory locks, `FOR UPDATE SKIP LOCKED`, `clock_timestamp()`, and constraint-name checks on unique violations ([DiningReservations:152-158](../../backend/src/main/java/com/cruiseportal/dining/DiningReservations.java#L152)). TDD §2.2 and §4.1 still mention JPA. That text no longer matched the code. TDD §§1.1, 2.2 and 4.1 now state Spring JDBC.

**Problems (observed).** SQL sits inside "Api" classes. Row mapping repeats (`SELECT *` with `DiningSession::read` in many places). Query fan-out exists (F7). These are organization and query-shape problems. JPA does not solve them. Lazy loading would reproduce the same fan-out.

**JPA hazards that are specific to this codebase.**

1. **Savepoint rollback does not reset the persistence context.** After a rejected write rolls back to its savepoint, the managed entities stay dirty. The flush at commit (after renewal) writes the rejected changes again. G2 then fails silently.
2. **Flush timing moves SQL errors.** The `ALREADY_IN_SESSION` mapping catches the unique violation at the insert call. With JPA, the violation can appear at flush or commit, outside the catch, and becomes a `503`.
3. **Mixed access in one transaction.** One request calls several modules. A `JdbcTemplate` query does not trigger a Hibernate auto-flush, so a JDBC read misses pending JPA writes from the same request. A per-module JPA adoption therefore breaks cross-module reads, for example a capacity recount after an insert.
4. **Advisory locks and `jsonb` snapshots stay native SQL** in any case.

**Recommendation.** Reject a general conversion, a per-module adoption and a hybrid. Reject Spring Data JDBC as well: its aggregates would cross module boundaries and it adds mapping rules for little gain. Adopt explicit JDBC repositories (the repository role in §3). `JdbcClient` is optional for new code. Replace fan-out with set-based queries after measurement.

---

## 7. Additional findings and interactions

### 7.1 Findings beyond the handoff

| ID | Finding | Evidence | Severity | Status |
|---|---|---|---|---|
| F1 | The global staff lock covers object storage calls (5 MB `put`, `get`, timeouts up to 30 s) and Argon2id work. Password change runs three Argon2id operations. Account create and recovery run one each. One slow call blocks every staff request on the ship. The handoff named object storage. Hashing is new here. | [MenuFiles:102](../../backend/src/main/java/com/cruiseportal/dining/MenuFiles.java#L102), [:217](../../backend/src/main/java/com/cruiseportal/dining/MenuFiles.java#L217), [S3MenuStorage:72-74](../../backend/src/main/java/com/cruiseportal/dining/menu/S3MenuStorage.java#L72), [StaffAccountManagement:136](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffAccountManagement.java#L136), [:163](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffAccountManagement.java#L163) | Medium | Risk. Measure. |
| F2 | Waiters on the global lock hold pool connections, because the lock comes after the transaction starts. The pool uses the default size (no override in `application.properties`). Ten queued staff requests can exhaust it. Passenger requests then wait and fail with `503`. | [StaffApiFilter:113-114](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiFilter.java#L113) | Medium | Risk. Measure. |
| F3 | An unexpected failure becomes `503` with no log line, not even the request ID or the exception type. TDD §8.2 requires HTTP-error monitoring, structured logs and request IDs. | [StaffApiFilter:147-149](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiFilter.java#L147), [PassengerApi:175-177](../../backend/src/main/java/com/cruiseportal/passenger/PassengerApi.java#L175), [MenuFiles:247](../../backend/src/main/java/com/cruiseportal/dining/MenuFiles.java#L247) | Medium | Observed |
| F4 | Two rejection models (G2, G2a). | as cited | Low now, High during migration | Observed |
| F5 | Query fan-out on passenger reads. For each session in the window: a place count, a session re-read, the viewer's places (the same result each time), the restaurant, a meal-limit entry query and the viewer's reservation. For each person: two queries (eligibility, then the voyage). For each attendee: two `attendeeState` queries. | [DiningStore:62-82](../../backend/src/main/java/com/cruiseportal/dining/DiningStore.java#L62), [DiningReservations:400-445](../../backend/src/main/java/com/cruiseportal/dining/DiningReservations.java#L400), [PassengerAuthentication:105-128](../../backend/src/main/java/com/cruiseportal/passenger/PassengerAuthentication.java#L105) | Medium | Risk. Measure the count against window size. |
| F6 | HTTP tests call `FilterChainProxy` directly. They cover filter order but not `DispatcherServlet`. MVC routes need MockMvc with the security chain, or real HTTP. | [StaffAuthenticationTests:18](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAuthenticationTests.java#L18) | Info | Observed |
| F7 | The staff entry page read (a GET) locks the `dining_session` row and takes the global staff lock. Each open entry device repeats it every 15 seconds. It can delay passenger reservation writes for that session. D-03-D-05 line 175 requires the lock for entry writes only. | [DiningEntry:70](../../backend/src/main/java/com/cruiseportal/dining/DiningEntry.java#L70) | Low | Observed. Decision Q8. |
| F8 | A staff session change or delete locks the session row before the permission check. An unauthorized caller can hold the lock briefly, and `404` versus `403` shows whether a session ID exists. R-01 and F-08 define no error precedence. | [DiningApi:190-199](../../backend/src/main/java/com/cruiseportal/dining/DiningApi.java#L190) | Low | Observed. Decision Q9. |
| F9 | Advisory-lock keys from `hashtextextended` have no namespace for staff IDs, booking references and `actor:mutation`. A collision only adds waiting. | StaffAccessService:379, PassengerAuthentication:223, DiningEntry:283, DiningMenus:128 | Low | Observed |

### 7.2 Guarantees that can fail although each part passes its own tests

| Change | Each part's own test passes because… | The combined failure |
|---|---|---|
| A use-case service gets default `@Transactional` | The service test expects `409`. The adapter test expects renewal on a stub. | A real rejected write rolls back the renewal and returns `503` (G1). |
| An `@ExceptionHandler` replaces the savepoint | The handler test checks the error body. | The reservation header commits without attendees (G2). |
| MVC writes the body directly | The controller test checks status and JSON. | The client receives `201` and the commit then fails. |
| Framework authorization added with the principal installed later | URL-rule tests use a mock principal. | Every real request is denied, or the rule never runs because a terminal filter consumes the path. |
| A new controller outside both prefixes | Its own test passes. | It is public, because the staff chain permits all (S1). |
| Per-module JPA | The JPA module's tests flush in the test. | A JDBC capacity recount in another module misses an unflushed insert. |
| Global staff lock under load | Every single-request test passes. | Queued staff requests exhaust the pool and passenger reads fail (F2). |

---

## 8. Target architecture

### 8.1 Request pipeline and roles

```
com.cruiseportal.<module>
  api/                       public interfaces and immutable records (unchanged, @NamedInterface)
  <capability>/              one package for each capability (§8.2), module-internal
    …Controller              @RestController, request and response records, @Valid,
                             session-activity annotation. No SQL, rules or transactions.
    …Service                 rules, current authorization, lock order, receipts, history,
                             audit, rejection savepoint. @Transactional(propagation = MANDATORY).
    …Repository              Spring JDBC, record mapping, explicit lock methods, set-based reads.
    <adapter>                object storage, scanner. Called outside the request transaction
                             where the contract permits.

Portal adapters (passenger, staffaccess) — one per portal, X1 routes stay here:
  request ID, HTTPS, body limit, login capacity
  → BEGIN → [staff: global lock] → session row FOR UPDATE, DB-clock expiry, principal
  → CsrfFilter → AuthorizationFilter (explicit public routes, portal principal, deny the rest)
  → DispatcherServlet with a deferred response
  → renewal decision (annotation + buffered status, F-07 Decision 3)
  → COMMIT → write status, headers, cookies, body
  Unexpected failure → ROLLBACK → one sanitized log line → 503

Final catch-all security chain: health permitted, everything else denied.
Persistence: Spring JDBC + Flyway. No JPA in Phase 1.
```

### 8.2 Directory structure

**Rules.**

1. **Module first, capability second, role third.** A module is a direct subpackage of `com.cruiseportal` (TDD §2.1). Inside a module, each capability has one subpackage: a lowercase singular noun such as `reservation` or `account`. The controller, service and repository of that capability are files in that subpackage. There are no `controller`, `service` or `repository` directories.
2. **`api` stays the only public surface of a module.** It holds interfaces and records that other modules use (`@NamedInterface("api")`). Nothing else in a module is reachable from another module. `ApplicationModules.verify()` enforces this in CI.
3. **Visibility.** Make a class package-private by default. Make it `public` only when another capability package of the *same* module uses it. Java visibility then protects the capability, and Spring Modulith protects the module. This resolves the ORG-01 limit "where package access permits".
4. **The module root package holds what several capabilities of that module share**, for example `DiningProblem` and the passenger lock helper. Keep it small.
5. **Shared code across modules goes in the root package `com.cruiseportal`**, as `LoginCapacity` does now. Do not add a new direct subpackage such as `com.cruiseportal.web`. Spring Modulith would detect it as an eleventh module, and `ModuleArchitectureTests` would fail. If the root-package shared code exceeds about five types, propose a shared module through a TDD §2.1 amendment.
6. **Each portal adapter has a `portal` subpackage** in its owning module (`passenger.portal`, `staffaccess.portal`). It holds the security configuration, the request filter, session storage and the X1 routes.
7. **A controller lives in the module that owns the data, not in the portal module.** For example, `dining.reservation.StaffReservationController` serves `/api/v1/staff/dining/sessions/{sid}/reservations`. The staff portal adapter wraps it at runtime without a compile-time dependency.
8. **Name controllers by portal when both portals use a capability:** `PassengerReservationController`, `StaffReservationController`. Use `<Capability>Service`, or `<Capability>CommandService` and `<Capability>QueryService` when reads and writes have different rules. Use `<TableGroup>Repository`. Developer decision, 28 November 2026: TDD §2.2 now records these names and governs them.
9. **Request and response records** stay in the controller's package, as nested records or one `<Capability>Http` file.
10. **Tests mirror the main tree:** `src/test/java/com/cruiseportal/<module>/<capability>/`. HTTP tests use the real security chain. Service and repository tests use real PostgreSQL.
11. **Move files only with the task that extracts that capability.** Do not move the whole tree at once. Each move keeps `ModuleArchitectureTests` green.

**Target tree.** Existing modules without HTTP routes (`voyage`, `audit`, `notification`, `payment`, `dashboard`) keep their current shape until a feature contract adds routes.

```
backend/src/main/java/com/cruiseportal/
├── CruisePortalApplication.java
├── LoginCapacity.java                    shared by both portals (existing)
├── SessionActivity.java                  route activity annotation (new, shared)
├── ApiError.java                         error body record (new, shared)
│
├── passenger/
│   ├── api/                              PassengerAccess, records
│   ├── portal/                           PassengerSecurityConfiguration, PassengerRequestFilter,
│   │                                     PassengerSessions, X1 auth routes
│   ├── login/                            PassengerLogin, PassengerPinLookup
│   └── profile/                          PassengerSummaryController, PassengerSummaryService,
│                                         PassengerRepository, PassengerAccessService (implements api)
│
├── staffaccess/
│   ├── api/                              StaffAccess, StaffActor, records
│   ├── portal/                           StaffSecurityConfiguration, StaffRequestFilter,
│   │                                     StaffSessions, StaffCsrfTokenRepository, StaffMultipart,
│   │                                     X1 auth routes, legacy StaffApiRoutes (shrinks per family)
│   ├── login/                            StaffLogin
│   ├── password/                         PasswordController, PasswordService
│   ├── authorization/                    StaffAuthorization (implements api.StaffAccess), VenuePermissions
│   ├── account/                          StaffAccountController, StaffAccountService,
│   │                                     StaffAccountRepository, StaffIdentityProtection,
│   │                                     StaffIdentityConfigurationCheck
│   ├── venue/                            VenueRoleController, AssignmentController, VenueRoleService,
│   │                                     AssignmentService, VenueAccessRepository
│   ├── auditread/                        AuditReadController, AuditReadService (uses audit::api)
│   └── demo/                             DemoAccountGuard
│
├── dining/
│   ├── api/                              DiningPlans, records
│   ├── DiningProblem.java                module-shared
│   ├── DiningLocks.java                  passenger and receipt advisory locks (module-shared)
│   ├── restaurant/                       RestaurantController, RestaurantService, RestaurantRepository
│   ├── session/                          DiningSessionController, SessionScheduling, SessionBatch,
│   │                                     DiningSessionRepository, DiningSession
│   ├── window/                           PassengerDiningController, DiningWindowService
│   ├── reservation/                      PassengerReservationController, StaffReservationController,
│   │                                     ReservationCommandService,
│   │                                     ReservationQueryService (implements api), ReservationRepository
│   ├── entry/                            DiningEntryController, DiningEntryService,
│   │                                     DiningEntryRepository, DiningEntryTimes
│   └── menu/                             MenuController, PassengerMenuController, MenuService,
│       │                                 MenuPlanService, MenuFileService, MenuRepository,
│       │                                 MenuFileRepository, MenuContent, MenuFileWorker
│       └── file/                         MenuStorage, S3MenuStorage, MenuScanner, ClamdMenuScanner,
│                                         MenuScannerConfiguration, MenuFileChecks (X3 adapters)
│
├── passengerplans/
│   └── itinerary/                        PassengerPlansController, PassengerPlansService (no repository, X2)
│
└── activity/                             M4: same shape as dining (session/, reservation/,
                                          attendance/, saved/)
```

**Current → target mapping.**

| Current class | Target location | Moved in |
|---|---|---|
| `passenger.PassengerApi`, `PassengerSecurityConfiguration`, `PassengerSessions`, `PassengerApiDescription` | `passenger.portal`. `PassengerApiDescription` goes in ARC-16 (decision Q11). | ARC-05 |
| `passenger.PassengerAuthentication` | Split: `passenger.login.PassengerLogin`, `passenger.profile.PassengerAccessService` | ARC-07 |
| `staffaccess.StaffApiFilter`, `StaffSecurityConfiguration`, `StaffCsrfTokenRepository`, `StaffMultipart`, `StaffApiRoutes`, `StaffMenuSchemas` | `staffaccess.portal` | ARC-09 |
| `staffaccess.StaffAccessService` | Split: `portal.StaffSessions`, `login.StaffLogin`, `password.PasswordService`, `authorization.StaffAuthorization`, `auditread.AuditReadService` | ARC-09 |
| `staffaccess.StaffAccountManagement` | `staffaccess.account` | ARC-11 |
| `staffaccess.StaffVenueManagement`, `VenuePermissions` | `staffaccess.venue`, `staffaccess.authorization` | ARC-12 |
| `staffaccess.DemoAccountGuard` | `staffaccess.demo` | ARC-09 |
| `dining.DiningReservations`, `DiningReservationQueries` | `dining.reservation` | ARC-03 |
| `dining.PassengerDiningApi` | Split: `dining.window`, `dining.reservation`, `dining.menu` controllers | ARC-06, ARC-07, ARC-08 |
| `dining.DiningApi`, `DiningBatch`, `DiningStore` | `dining.restaurant`, `dining.session` | ARC-13 |
| `dining.DiningEntry`, `DiningEntryTimes` | `dining.entry` | ARC-14 |
| `dining.DiningMenus`, `MenuFiles`, `MenuContent` | `dining.menu` | ARC-15 |
| `dining.menu.*` (existing adapters) | `dining.menu.file` | ARC-15 |
| `dining.DiningRequest` | Removed. Replaced by request records and Bean Validation. | ARC-15 |
| `passengerplans.PassengerPlansApi` | `passengerplans.itinerary` | ARC-05 |
| `activity.ActivityVenueDirectory` | `activity.venue` | A-01 |

---

## 9. Prioritized roadmap

Scope is relative: XS < S < M < L. Task IDs are proposals. The IDs follow the execution order, so a combined task can use the AGENTS.md form `<first-id>-<last-id>`. §9.2 combines the 16 tasks into 8 pull requests.

**Owner (developer decision, 28 November 2026):** Any agent can do a task in this roadmap, unless the task names an owner. The AGENTS.md rules for one writer at a time and one shared report still apply.

### 9.1 Task catalog

| Task | Content | Class | Scope | Depends on | Migration risk and safeguard | Acceptance checks |
|---|---|---|---|---|---|---|
| — | Apply the approved document amendments | Essential | XS | — | — | Done with ARC-00, 28 November 2026 |
| **ARC-01** | Default deny and failure logging (S1, F3) | Essential | S | — | Low. Check proxy and health paths first. | An unknown path outside both prefixes is denied. Health returns `200`. Proxy tests pass. A forced failure logs one line with request ID, route template, exception class and SQLState, and no message or parameters. |
| **ARC-02** | Passenger login hashing (S2) | Essential to resolve. The code change is optional. | XS (document) or S (code) | Decision Q3 | Low | **Closed, 28 November 2026.** Decision Q3 selected option B. F-09 §4 records the accepted difference. No code change. |
| **ARC-03** | Reservation service and repository extraction | Beneficial | M | — | Medium. Keep G1, G2, G5, G7. Use one savepoint helper. | Existing concurrency and reservation tests pass unchanged. JSON responses are equal for a fixture. A rejected add leaves no row. Record query counts for 1 and 30 sessions. |
| **ARC-04** | Set-based passenger dining reads (F5) | Beneficial if the ARC-03 counts confirm the fan-out | S–M | ARC-03 | Low | The query count is constant in window size. The JSON is equal. If the counts show no fan-out, record them and change no code. |
| **ARC-05** | MVC read pilot: passenger itinerary and one staff read | Beneficial. Decides the pattern for ARC-06 to ARC-16. | M | ARC-01, TDD §4.3 | Medium–High. Deferred response. One dispatcher for each route. | Real filters: success, anonymous, other-portal cookie, revoked and expired sessions, wrong method, unknown path, trailing slash, encoded slash. Status, JSON, headers, renewal and OpenAPI are equal to the baseline. An injected commit failure sends no success. Route sets are disjoint and complete. |
| **ARC-06** | First MVC write: create dining reservation | Beneficial | M–L | ARC-03, ARC-05 | High. Savepoint plus deferred response. | CSRF before mutation. Replay, rejection and commit failure behave as before. Renewal after rejection. A last-seat race on PostgreSQL gives one allocation. |
| **ARC-07** | Passenger reads: `/me/voyage`, `/me/managed-reservations`, dining sessions, group, session menu, menu file, reservation read | Beneficial | M | ARC-04, ARC-05 | Medium | ARC-05 checks for each route. |
| **ARC-08** | Passenger reservation writes: add, remove, cancel, transfer | Beneficial | M | ARC-06 | Medium–High. Same safeguards as ARC-06. | ARC-06 checks for each route. Existing R-04 to R-06 concurrency tests pass. |
| **ARC-09** | Split `StaffAccessService`: sessions, login, password, authorization, audit read | Beneficial | M | ARC-01 | Low–Medium | The full test suite passes with no change to test expectations. |
| **ARC-10** | Contain the global staff lock (F1, F2, F7) | Beneficial now. Essential before real ship operation. | M | ARC-09 | Medium. Upload order must still match D-01-D-02. | With a 10-second storage delay, other staff requests do not wait for it. A lock wait over the limit returns `503`, and passenger reads stay unaffected. The entry page read takes no session row lock. Measure lock waits and pool use before and after. |
| **ARC-11** | Staff accounts and password change | Beneficial | M | ARC-09 | Medium | ARC-05 checks for each route. Account receipts and audit unchanged. |
| **ARC-12** | Staff roles, assignments, audit read and venue lists. Remove the `StaffVenueDirectory` registration. | Beneficial | M | ARC-09 | Medium | ARC-05 checks for each route. Impact previews unchanged. |
| **ARC-13** | Restaurants, dining sessions, batch create and session reservations | Beneficial | M | ARC-06 | Medium. Keep one savepoint for each batch item. | ARC-05 checks for each route. Batch results unchanged for a fixture. |
| **ARC-14** | Dining entry: page, scan, admit, release | Beneficial | S–M | ARC-06, ARC-10 | Medium. Keep the passenger lock before the session lock. | ARC-05 checks for each route. Existing entry concurrency tests pass. |
| **ARC-15** | Menus, menu plan, menu files and the two-phase upload | Beneficial | M–L | ARC-10 | Medium–High. Upload authorization before reading bytes. | ARC-05 checks for each route. Upload refusal, size limit and recheck behave as before. |
| **ARC-16** | Retire legacy dispatch. Remove `PassengerRouteHandler`, `StaffRouteHandler`, the migrated rows of `StaffApiRoutes` and the passenger route enum. The X1 routes stay in the portal adapters. Apply decision Q11 for OpenAPI. | Beneficial | S–M | ARC-07 to ARC-15 | Low | No legacy route remains outside X1. The OpenAPI description covers every route. |
| — | `JdbcClient`, advisory-key registry (F9), shared portal session code (S4) | Optional | S each | — | Low | Not a task. Does not block M4. |
| — | General or per-module JPA, Spring Data JDBC, top-level layer packages, a repository for each table, an interface for each service, framework session, `@PreAuthorize` venue checks, default `@Transactional` services | **Unnecessary or harmful** | — | — | — | Not a task. |

### 9.2 Combined deliveries: 8 pull requests

The developer asked for fewer pull requests (28 November 2026). Each row below is one combined task under AGENTS.md: one branch, one Task Completion Report at `docs/reviews/<combined-id>.md`, one CI run and one approval. The report keeps a separate section for each task ID, so each acceptance check stays traceable.

| PR | Combined task | Contents | Scope | Why these belong together |
|---|---|---|---|---|
| 1 | **ARC-01-ARC-02** | Default deny and failure logging, passenger login hashing | S | Small independent fixes at the request edge. |
| 2 | **ARC-03-ARC-04** | Reservation extraction and set-based reads | M | Same classes and same tests. The ARC-03 query counts decide ARC-04 inside one task. |
| 3 | **ARC-05** | MVC read pilot | M | Kept alone. It is a decision gate. If it is combined with later work, a rejection discards that work. |
| 4 | **ARC-06-ARC-08** | First write, passenger reads, passenger writes | L | Completes the passenger portal on MVC. One adapter change, one set of passenger tests. |
| 5 | **ARC-09-ARC-10** | Staff access split and lock containment | M–L | Both change the staff adapter and its transaction code. Measurements compare one baseline with one result. |
| 6 | **ARC-11-ARC-12** | Staff administration families | M–L | Both are in the `staffaccess` module and use the classes from PR 5. |
| 7 | **ARC-13-ARC-14** | Restaurants, sessions, batch and entry | M–L | Dining staff routes that share the session repository and its lock. |
| 8 | **ARC-15-ARC-16** | Menus and legacy retirement | L | Menus are the last legacy family. Retirement removes code that only the menus still use. |

**Further reduction.** Six pull requests are possible: combine PR 5 with PR 6, and PR 7 with PR 8. I do not recommend it. Each result would change more than one module's write paths at once, and a failed check would block both halves.

### 9.3 Execution order and the M4 gate

**Developer decision, 28 November 2026:** M4 waits for every task in this roadmap. Start A-01 only after each of ARC-01 to ARC-16 is approved, or is closed with recorded evidence. This decision supersedes the narrower recommendation in Q4. The optional and unnecessary items are not tasks and do not block M4.

Deliver the 8 pull requests in table order. One writer works at a time (AGENTS.md). Under the AGENTS.md delivery rule, each approved pull request ends its turn, and the next one starts in a later turn.

**Conditions that close a task without code.**

- If the developer rejects the ARC-05 pilot, close the MVC part of ARC-06 to ARC-16 as "not adopted" and record the reason. PRs 4 to 8 then extract services and repositories behind the current handlers, with the same grouping. M4 starts after that work.
- If the ARC-03 counts show no fan-out, close ARC-04 inside PR 2 with the counts.
- ARC-02 is closed. Decision Q3 selected option B, and F-09 §4 records it. PR 1 contains ARC-01 only.

**Effect on the schedule.** The gate puts 8 pull requests (16 tasks) before A-01. M4 then starts with no legacy dispatch, and each Activity feature uses the target structure from its first task.

---

## 10. Agreement and disagreement with the handoff

**Agree.** Security and MVC must migrate together. Preserve explicit SQL for the reservation operations. Measure before narrowing the global lock. No application-wide layer packages and no repository for each table. The F-06 correction is needed.

**Not carried forward.** The handoff's session-activity correction. The developer kept the current renewal behavior on 28 November 2026 (Q7).

**Disagree or extend.**

1. **Commit timing.** The handoff leaves it open. §4 gives a concrete design: keep the transaction in the adapter and defer the response.
2. **JPA for a specific module.** The handoff permits it when mapping benefits justify it. I reject it for Phase 1. Savepoint rollback, flush timing and cross-module JDBC reads in one transaction make even one JPA module unsafe here (§6).
3. **Thin services.** The handoff adds a service only for a rule, a transaction or a workflow. Under the developer's convention, every database-backed feature gets a service, with exceptions X1–X3. The cost is small and the shape is uniform.
4. **Default deny is a separate, early task.** The handoff ties it to the MVC amendment. It is independent and protects against future controllers now.
5. **F-06 correction wording.** Staff login does not hash under the lock. Password change and temporary-password issue do. The correction must state both.
6. **Pilot coverage.** Add one staff read. The staff adapter takes the global lock and loads the session inside `CsrfTokenRepository.loadToken`, so its order differs from the passenger adapter.
7. **Not in the handoff:** the entry-page poll that keeps staff sessions alive without limit (S3 case 1), F2 pool starvation, F3 missing failure logs, S2 passenger login hashing, G2a rejection without savepoint, and the tests that assert the wrong renewal rule.
8. **Directory structure.** The handoff says only "organize controllers, use cases and JDBC queries inside the owning feature". §8.2 gives the capability-package layout, the visibility rule and a class-by-class move plan.

---

## 11. Decisions for the developer

**Developer decision, 28 November 2026:** Q4 and Q7 are decided as stated in their rows. The developer approved the recommendation for every other decision. Q11 selects its option after the ARC-05 compatibility check.

| ID | Decision | Options | Recommendation | Reason | Blocks |
|---|---|---|---|---|---|
| Q1 | Response for an unknown route or a wrong method after MVC | A: keep `400 INVALID_REQUEST`. B: `404` and `405`. | **A** | It is the current contract of both portals and the baseline for the pilot comparison. Business routes already use `404` with codes such as `RESERVATION_NOT_FOUND`. A bare routing `404` would mix two meanings for clients. Map the MVC "no handler" and "method not supported" exceptions to `400 INVALID_REQUEST`. Revisit after all families move. | ARC-05 |
| Q2 | Response for a denied path outside both API prefixes | A: `403` (framework default). B: `404`. | **A** | No API exists under those paths, so `403` discloses nothing. The framework default needs no custom code. The frontends and the proxy never call those paths. | ARC-01 |
| Q3 | Passenger login hashing | A: two-phase login, as staff. B: amend F-09 to accept hashing in the transaction. | **B** | `LoginCapacity` bounds the effect to two verifications for each process. Option A adds a second locked transaction and credential snapshot checks for a small gain. Change to A if the target-server Argon2id benchmark (TDD §6.1) shows a long verification time. | ARC-02 |
| Q4 | Does M4 wait for the architecture tasks? | A: ARC-01, ARC-02 and the pilot (ARC-05) before A-01. B: start M4 on the current pattern. C: every roadmap task before A-01. | **Decided: C** (developer, 28 November 2026). The earlier recommendation was A. | C removes all legacy dispatch before Activity starts. It delays A-01 by 8 pull requests that hold 16 tasks (§9.2, §9.3). | A-01 |
| Q5 | Global staff lock | A: contain it now (ARC-10). B: narrow it now. C: no change. | **A**, and defer narrowing | Containment (object storage outside the lock, a lock-wait limit) removes the worst case without an F-06 §4 change. Narrowing needs measurements and a concurrency review of every staff write path. | ARC-10 |
| Q6 | Controller → Service → Repository rules and exceptions | Approve, change or reject §3.1 and §3.3 | **Approve** | It matches the developer's preferred convention and preserves G1–G10. | ARC-03 |
| Q7 | Session renewal by the staff entry page reload, menu file downloads and the file-status poll | A: stop renewal. B: keep the page read qualifying and add a separate poll route. C: keep the current behavior. | **Decided: C** (developer, 28 November 2026). The earlier recommendation was A. | Hosts stay signed in while the entry page is open. Staff and passengers who open menu files stay signed in. An unattended entry device stays signed in with no limit. PRD §15.8, TDD §6.2, F-07 and F-09 now record this exception. | None |
| Q8 | Lock on the entry page read (F7) | A: read without `FOR UPDATE`. B: keep the lock. | **A**, in ARC-10 | D-03-D-05 line 175 requires the lock only for entry writes. The page reloads every 15 seconds on each device. A small difference between counts and lists in one read is corrected by the next reload. | ARC-10 |
| Q9 | Lock before permission in staff session change and delete (F8) | A: keep the current order. B: check permission on an unlocked read first, then lock and check again. | **A**, record as accepted | The lock lasts milliseconds under the global staff lock, which already serializes staff requests. UUIDv7 IDs carry random bits. Option B adds a query and a second check for a low risk. | None |
| Q10 | Directory structure and visibility rule (§8.2) | Approve, change or reject | **Approve** | It keeps one owner for each capability, keeps `api` as the only module surface and passes `ModuleArchitectureTests` without a new module. | ARC-03 |
| Q11 | Source of the OpenAPI description after ARC-16 | A: generate it from the controllers with a library such as springdoc. B: keep a hand-written description, with a test that compares it to the registered routes. | **A**, if a library release supports Spring Boot 4.1. Otherwise **B**. | TDD §5 requires generation from the backend. Check library compatibility in ARC-05 before the developer decides. The X1 routes need a short manual addition in both options. | ARC-16 |
