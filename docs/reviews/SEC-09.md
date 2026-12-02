# SEC-09 — Login/CSRF isolation, out-of-lock Argon2id, and menu upload quotas

**Task ID:** SEC-09
**Title:** Login/CSRF isolation, out-of-lock Argon2id, and menu upload quotas
**Status:** Ready for review
**Date:** 2026-12-02

## 1. Summary

Implemented [SEC-09](../contracts/SEC-09-lock-and-quota-hardening.md) to isolate staff and passenger login capacity, execute Argon2id outside database locks/transactions on passenger login and staff password replacement, protect temporary password changes against unlimited guessing, remove anonymous CSRF issuance from the global staff lock, shorten anonymous CSRF session lifetimes, and bound unattached menu uploads and worker scanning.

- Split `LoginCapacity` into independent Staff (`4` queued / `2` verifying / `2s` wait) and Passenger (`4` / `2` / `2s`) pools acquired only after CSRF and credential format validation pass.
- Refactored `PassengerLogin` and `PasswordService` into two-phase flows that snapshot credentials in Phase 1, run Argon2id outside DB transactions/global locks in Phase 2 under the portal's `LoginCapacity` pool, and re-verify session, CSRF, and credential snapshots in Phase 3.
- Added password-reuse short-circuiting (`400 INVALID_REQUEST` without hashing or activity renewal), `STAFF_PASSWORD_CHANGE` `FAILURE` auditing (`V22__login_audit_and_menu_upload_guard.sql`), and automatic temporary-session revocation on the 5th consecutive wrong `temporaryPassword`.
- Executed `GET /api/v1/staff/auth/csrf` in a standalone transaction without `StaffSessions.inGlobalLock`, set anonymous CSRF session TTL to `5` minutes (`300s`) expanding to `30` minutes (`1800s`) on sign-in across both portals, and batched expired-session deletion (`LIMIT 1000`).
- Enforced at most `1` concurrent unattached `CHECKING` upload (`dining_menu_file_restaurant_check` + `409 FILE_CHECK_RUNNING`) and `5` unattached `PASSED` files (`409 FILE_LIMIT_REACHED`) per restaurant, added pre-staging idempotency/quota checks plus immediate orphan deletion/queueing, and updated `MenuFileWorker.poll()` to drain up to `10` queued files per cycle in per-restaurant round-robin order.

## 2. Changes Made

- **Database & shared primitives:** [V22__login_audit_and_menu_upload_guard.sql](../../backend/src/main/resources/db/migration/V22__login_audit_and_menu_upload_guard.sql), [LoginCapacity.java](../../backend/src/main/java/com/cruiseportal/LoginCapacity.java), [DeferredTransfer.java](../../backend/src/main/java/com/cruiseportal/DeferredTransfer.java).
- **Passenger auth & sessions:** [PassengerLogin.java](../../backend/src/main/java/com/cruiseportal/passenger/login/PassengerLogin.java), [PassengerApi.java](../../backend/src/main/java/com/cruiseportal/passenger/portal/PassengerApi.java), [PassengerSecurityConfiguration.java](../../backend/src/main/java/com/cruiseportal/passenger/portal/PassengerSecurityConfiguration.java), [PassengerSessions.java](../../backend/src/main/java/com/cruiseportal/passenger/portal/PassengerSessions.java).
- **Staff auth, password change & CSRF:** [StaffLogin.java](../../backend/src/main/java/com/cruiseportal/staffaccess/login/StaffLogin.java), [StaffCredentialRepository.java](../../backend/src/main/java/com/cruiseportal/staffaccess/password/StaffCredentialRepository.java), [PasswordService.java](../../backend/src/main/java/com/cruiseportal/staffaccess/password/PasswordService.java), [PasswordController.java](../../backend/src/main/java/com/cruiseportal/staffaccess/password/PasswordController.java), [StaffApiFilter.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffApiFilter.java), [StaffCsrfTokenRepository.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffCsrfTokenRepository.java), [StaffSessions.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffSessions.java).
- **Menu upload quotas & worker:** [MenuFileRepository.java](../../backend/src/main/java/com/cruiseportal/dining/menu/MenuFileRepository.java), [MenuFileService.java](../../backend/src/main/java/com/cruiseportal/dining/menu/MenuFileService.java), [MenuFileWorker.java](../../backend/src/main/java/com/cruiseportal/dining/menu/MenuFileWorker.java), [StaffMenuController.java](../../backend/src/main/java/com/cruiseportal/dining/menu/StaffMenuController.java).
- **Tests & docs:** [MigrationTests.java](../../backend/src/test/java/com/cruiseportal/MigrationTests.java), [HealthTests.java](../../backend/src/test/java/com/cruiseportal/HealthTests.java), [StaffLockContainmentTests.java](../../backend/src/test/java/com/cruiseportal/StaffLockContainmentTests.java), [StaffAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAuthenticationTests.java), [StaffAccountManagementTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAccountManagementTests.java), [PassengerAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java), [DiningMenusTests.java](../../backend/src/test/java/com/cruiseportal/dining/menu/DiningMenusTests.java), [MenuPlanConcurrencyTests.java](../../backend/src/test/java/com/cruiseportal/dining/menu/MenuPlanConcurrencyTests.java), [F-05](../contracts/F-05-staff-authentication-audit.md), [F-06](../contracts/F-06-manual-staff-account-management.md), [F-09](../contracts/F-09-passenger-login.md), [D-01-D-02](../contracts/D-01-D-02-dining-menus.md), [SEC-09](../contracts/SEC-09-lock-and-quota-hardening.md).

## 3. Automated Verification

- **Command:** `bash tests/ci/verify.sh --local` (2026-12-02)
- **Result:** Passed (0 failures, 0 errors, 0 skipped).
- **Counts:** Backend `339` tests; Passenger frontend `81` tests; Staff frontend `176` tests.
- **Key behaviors checked:**
  - [StaffAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAuthenticationTests.java): cross-portal `LoginCapacity` isolation, invalid CSRF/format rejection before permit acquisition, anonymous 5m → 30m TTL expansion and >1000-row batched cleanup, out-of-lock Argon2id on `POST /auth/password`, and zero-hash reuse short-circuit.
  - [StaffAccountManagementTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAccountManagementTests.java): reuse skips activity renewal, 4 wrong `temporaryPassword` failures log `STAFF_PASSWORD_CHANGE` `FAILURE`, 5th failure revokes session and clears cookie.
  - [PassengerAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java): out-of-transaction passenger Argon2id + Phase 3 credential snapshot TOCTOU recheck, anonymous 5m → 30m TTL expansion, batched cleanup.
  - [StaffLockContainmentTests.java](../../backend/src/test/java/com/cruiseportal/StaffLockContainmentTests.java): lock-free `GET /api/v1/staff/auth/csrf` under held global lock, concurrent unattached `CHECKING` upload returns `409 FILE_CHECK_RUNNING` without calling S3, and mid-upload revoked session sets `reset_confirmed = true`.
  - [DiningMenusTests.java](../../backend/src/test/java/com/cruiseportal/dining/menu/DiningMenusTests.java) & [MenuPlanConcurrencyTests.java](../../backend/src/test/java/com/cruiseportal/dining/menu/MenuPlanConcurrencyTests.java): `409 FILE_CHECK_RUNNING`, 5-file `409 FILE_LIMIT_REACHED` + dismiss slot freeing, pre-staging receipt/quota checks avoiding orphan S3 writes, and multi-restaurant fair `poll()` drain in a single cycle.

## 4. Issues / Review Notes

None.
