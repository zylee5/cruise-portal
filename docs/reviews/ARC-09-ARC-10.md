# ARC-09-ARC-10 — Staff access split and lock containment

**Status** — Approved (29 November 2026)

## Summary

`StaffAccessService` is split into dedicated capability packages under `com.cruiseportal.staffaccess` for session storage, login, password change, authorization, and audit reads, and portal and demo support classes are moved into `staffaccess.portal` and `staffaccess.demo` (ARC-09). Object storage reads and writes for staff menu files now run outside the shared staff advisory lock `(6006, 1)` and outside database transactions, global staff lock waits time out to `503 SERVICE_UNAVAILABLE` without exhausting the HikariCP pool or affecting passenger reads, and the staff dining entry page read (`GET /api/v1/staff/dining/sessions/{sessionId}/entry`) takes no `dining_session FOR UPDATE` row lock (ARC-10, Decision Q8).

## Changes Made

### ARC-09 — Split `StaffAccessService` and move portal and demo classes

- **Portal adapter (`staffaccess.portal`):** Moved [StaffApiFilter.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffApiFilter.java), [StaffSecurityConfiguration.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffSecurityConfiguration.java), [StaffCsrfTokenRepository.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffCsrfTokenRepository.java), [StaffMultipart.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffMultipart.java), [StaffApiRoutes.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffApiRoutes.java), and [StaffMenuSchemas.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffMenuSchemas.java) from `staffaccess`; extracted [StaffSessions.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffSessions.java), [StaffResult.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffResult.java) (using shared `ApiError`), and [StaffLockTimeoutException.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffLockTimeoutException.java).
- **Demo guard (`staffaccess.demo`):** Moved [DemoAccountGuard.java](../../backend/src/main/java/com/cruiseportal/staffaccess/demo/DemoAccountGuard.java).
- **Capabilities extracted from `StaffAccessService`:**
  - `staffaccess.login`: [StaffLogin.java](../../backend/src/main/java/com/cruiseportal/staffaccess/login/StaffLogin.java) (Exception X1) and [StaffLoginRepository.java](../../backend/src/main/java/com/cruiseportal/staffaccess/login/StaffLoginRepository.java).
  - `staffaccess.password`: [PasswordService.java](../../backend/src/main/java/com/cruiseportal/staffaccess/password/PasswordService.java) and [StaffCredentialRepository.java](../../backend/src/main/java/com/cruiseportal/staffaccess/password/StaffCredentialRepository.java).
  - `staffaccess.authorization`: [StaffAuthorization.java](../../backend/src/main/java/com/cruiseportal/staffaccess/authorization/StaffAuthorization.java) (implements `StaffAccess`) and [StaffAccessRepository.java](../../backend/src/main/java/com/cruiseportal/staffaccess/authorization/StaffAccessRepository.java).
  - `staffaccess.auditread`: [AuditReadService.java](../../backend/src/main/java/com/cruiseportal/staffaccess/auditread/AuditReadService.java) (Exception X2; reads through `AuditTrail` with no repository).
- **Remaining classes in `staffaccess`:** [StaffAccountManagement.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffAccountManagement.java), [StaffVenueManagement.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffVenueManagement.java), [StaffIdentityProtection.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffIdentityProtection.java), and [VenuePermissions.java](../../backend/src/main/java/com/cruiseportal/staffaccess/VenuePermissions.java) stay in `staffaccess` until ARC-11 and ARC-12, updated to use `StaffSessions`, `StaffAuthorization`, `DemoAccountGuard`, and `StaffResult`. Removed `StaffAccessService.java`.

### ARC-10 — Contain the global staff lock and entry read lock

- **Bounded global staff lock (`StaffSessions`, `application.properties`):** Added `staff.lock.wait-timeout-ms` (default `5000` ms) in [application.properties](../../backend/src/main/resources/application.properties). `StaffSessions.inGlobalLock` acquires a fair in-process `ReentrantLock` with the configured timeout before opening a PostgreSQL transaction, then bounds `pg_advisory_xact_lock(6006, 1)` with `SET LOCAL lock_timeout` for the remaining deadline and resets `lock_timeout` to `0` once held. Waiting staff requests hold zero extra HikariCP connections, and timeouts return `503 SERVICE_UNAVAILABLE` with one sanitized `RequestFailureLog.unavailable` line.
- **Object storage outside the global lock (`StaffRouteHandler`, `StaffApiFilter`, `DiningApi`, `DiningMenus`, `MenuFiles`):**
  - **Upload:** Tx 1 authorizes the upload and defers session renewal (`204`); multipart reading and `stageUpload` (which inserts the deletion candidate in `REQUIRES_NEW` and runs `storage.put`) run outside the staff lock and DB transaction; Tx 2 rechecks session, CSRF, demo protection, venue permission, receipt, and `FILE_CHECK_RUNNING`, inserts `dining_menu_file` with the staged key, removes the deletion row, writes the audit event and receipt, and renews session activity (preserving D-01-D-02 upload order and F-07 renewal rules).
  - **Download:** Tx 1 authorizes and returns `StaffRouteHandler.DeferredFileBody` while deferring session renewal; `storage.get` runs outside the staff lock and DB transaction; Tx 2 rechecks session, actor, venue permission, and file availability, renews session activity, and returns `FileBody`. A storage outage returns `503 SERVICE_UNAVAILABLE`, logs one sanitized failure line, and does not renew the session.
- **Entry read lock removal (`DiningEntry`):** Updated `GET /api/v1/staff/dining/sessions/{sessionId}/entry` in [DiningEntry.java](../../backend/src/main/java/com/cruiseportal/dining/DiningEntry.java) to render from the unlocked session read (Decision Q8); write actions (`scan`, `admit`, `release`) keep the `dining_session FOR UPDATE` row lock.

### TDD §2.2 naming, visibility, and data rules

- **Naming:** Extracted capabilities follow TDD §2.2 (`PasswordService`/`StaffCredentialRepository`, `StaffAuthorization`/`StaffAccessRepository`, `AuditReadService` with Exception X2, `StaffLogin`/`StaffLoginRepository` with Exception X1, and `StaffSessions` in `staffaccess.portal`).
- **Visibility:** All repositories (`StaffLoginRepository`, `StaffCredentialRepository`, `StaffAccessRepository`) and single-package portal classes (`StaffApiFilter`, `StaffSecurityConfiguration`, `StaffCsrfTokenRepository`, `StaffMenuSchemas`, `StaffLockTimeoutException`) are package-private. Cross-package types (`StaffSessions`, `StaffResult`, `StaffAuthorization`, `StaffLogin`, `DemoAccountGuard`, and `PasswordService`/`AuditReadService` until ARC-11/ARC-12 controllers move into their packages, plus `StaffApiRoutes`/`StaffMultipart` used by legacy HTTP tests until ARC-15/ARC-16) remain `public`.
- **Data:** `PasswordService` and `AuditReadService` accept typed domain commands (`PasswordService.Command`, `AuditReadService.Query`) and return sealed typed outcomes; `StaffResult` builds error payloads through shared `ApiError`.

### Lock wait and HikariCP pool measurements (before and after)

Measured with real PostgreSQL 18, Tomcat `RANDOM_PORT`, default HikariCP `maximumPoolSize = 10`, and a spy `MenuStorage`:

| Scenario | Before ARC-10 | After ARC-10 |
|---|---|---|
| **S1:** 10 s `storage.put` on staff menu upload + concurrent `GET /auth/session` | Other staff waited **10,048 ms**; HikariCP active **1** (`2` with waiter) | Upload `202`, other staff waited **23 ms**, passenger waited **13 ms**; HikariCP active during storage **0** (measured concurrently with S2) |
| **S2:** 10 s `storage.get` on staff menu download + concurrent `GET /auth/session` | Other staff waited **10,020 ms**; HikariCP active **1** (`2` with waiter) | Download `200`, other staff waited **23 ms**; HikariCP active during storage **0** (measured concurrently with S1) |
| **S3:** External `pg_advisory_xact_lock(6006, 1)` held 3 s + 12 staff requests + 5 passenger reads | 12/12 staff waited **3,151 ms** (`0` `503`); HikariCP exhausted at **10/10 active**, **2–8 awaiting**; passenger max wait **2,743 ms** | With `1000 ms` test limit: 12/12 staff returned **`503`** in **1,014 ms**; HikariCP **1/10 active**, **0 awaiting**; 5/5 passenger reads `200` (max **70 ms**) |
| **S4:** External `dining_session FOR UPDATE` held 2 s + staff `GET .../entry` | `200` after **2,026 ms** (blocked until lock release) | `200` in **8 ms** (completed before lock release); `POST .../entry/scan` still waits for the row lock |

## Automated Verification

29 November 2026:

- `bash tests/ci/verify.sh --local`: **Passed**.
  - Backend: **299 tests, 0 failures, 0 errors, 0 skipped**; Checkstyle **0 violations**.
  - Passenger frontend: **6 test files, 80 tests passed**.
  - Staff frontend: **8 test files, 164 tests passed**.
- Key executed tests:
  - [StaffLockContainmentTests.java](../../backend/src/test/java/com/cruiseportal/StaffLockContainmentTests.java) (3 tests, `RANDOM_PORT` + PostgreSQL + spy `MenuStorage`): proves concurrent 10 s `storage.put` and 10 s `storage.get` run outside any DB transaction and global lock (0 active pool connections, concurrent staff and passenger reads fast, valid `202`/`200` responses, unauthorized uploads skip storage, revoked sessions during upload/download return `401` with orphan upload cleanup candidate, download storage outage returns `503` without session renewal and with one sanitized log line); proves external `(6006, 1)` hold causes 12 staff requests to return `503 SERVICE_UNAVAILABLE` with at most 1–2 active connections, 0 awaiting connections, unaffected `200` passenger reads, and recovery after release; proves `GET .../entry` does not block on `dining_session FOR UPDATE` while `POST .../entry/scan` still waits.
  - [StaffPortalRouteTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/portal/StaffPortalRouteTests.java) (2 tests): checks staff route catalog parity and verifies the default `staff.lock.wait-timeout-ms` value is `5000`.
  - [ModuleArchitectureTests.java](../../backend/src/test/java/com/cruiseportal/ModuleArchitectureTests.java) (1 test): confirms Spring Modulith module boundaries hold after the `staffaccess` split.
  - Existing unchanged-expectation staff and dining suites: [StaffAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAuthenticationTests.java) (29 tests), [StaffAccountManagementTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAccountManagementTests.java) (24 tests), [StaffAccountHistoryTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAccountHistoryTests.java) (10 tests), [StaffAccountSearchTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAccountSearchTests.java) (8 tests), [StaffVenueAccessTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffVenueAccessTests.java) (7 tests), [DemoAccountGuardTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/DemoAccountGuardTests.java) (5 tests), [DiningManagementTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/DiningManagementTests.java) (10 tests), [DiningMenuHttpTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/DiningMenuHttpTests.java) (4 tests), [DiningEntryHttpTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/DiningEntryHttpTests.java) (2 tests), [DiningMenusTests.java](../../backend/src/test/java/com/cruiseportal/dining/DiningMenusTests.java) (14 tests), [DiningEntryTests.java](../../backend/src/test/java/com/cruiseportal/dining/DiningEntryTests.java) (16 tests), [DiningEntryConcurrencyTests.java](../../backend/src/test/java/com/cruiseportal/dining/DiningEntryConcurrencyTests.java) (5 tests), and [MvcPassengerPortalTests.java](../../backend/src/test/java/com/cruiseportal/MvcPassengerPortalTests.java) (3 tests): all passed.

## Manual Verification

1. The running local Docker stack's `backend` container was rebuilt (`docker compose up --build -d backend`).
2. Sign in to the staff portal (`https://localhost:5174`) as `STAFF-000001` (administrator) and verify the staff accounts list, roles, venue assignments, and audit log load normally.
3. Sign in as `STAFF-000002` (Rasa Dining Room manager), open **Menus**, upload a sample menu PDF from `.local/menu-samples/`, wait for the check to pass, download the file, and verify the file opens cleanly.
4. Sign in as `STAFF-000003` (Rasa Dining Room entry host), open a current dining session's **Entry** view, and scan or admit a guest to confirm entry reads and writes work normally.
5. Sign in to the passenger portal (`https://passenger.localhost:5173`) as Kenneth (`RM-7K2Q4M`, PIN `472915`) and confirm voyage and dining pages load normally.

## Issues / Review Notes

None.
