# SEC-08 — Passenger login throttling, progressive backoff, and domain-separated PIN lookup

**Task ID:** SEC-08
**Title:** Passenger login throttling, progressive backoff, and domain-separated PIN lookup
**Status:** Ready for review
**Date:** 2026-12-02

## 1. Summary

Implemented [SEC-08](../contracts/SEC-08-passenger-login-hardening.md) to eliminate passenger login booking-reference enumeration, prevent a single valid login from resetting active brute-force counters, add escalating per-reference backoff, and bind `pin_lookup` HMACs to each booking group.

- Replaced the split 10/20 failure thresholds with a uniform `10` failures per `15`-minute window across known and unknown booking references.
- Stopped clearing `passenger_login_failure` or `restriction_count` upon a successful sign-in; expired restrictions lift naturally while failures age out after `15` minutes.
- Added Flyway migration `V21__passenger_login_backoff.sql` with `restriction_count` and `last_restricted_at` on `passenger_login_guard` and implemented progressive restriction tiers (`5m` → `15m` → `60m`) that reset after `24` quiet hours and survive cleanup until then.
- Changed `PassengerPinLookup.lookup` to require `(UUID bookingGroupId, String pin)` and compute `HMAC-SHA256(key, "passenger-pin:" + bookingGroupId + ":" + pin)`, keeping `cardHash` (`"cruise-card:"`) separate and updating all demo/fixture seeders and tests.

## 2. Changes Made

- **Database & backend:** [V21__passenger_login_backoff.sql](../../backend/src/main/resources/db/migration/V21__passenger_login_backoff.sql), [PassengerPinLookup.java](../../backend/src/main/java/com/cruiseportal/passenger/login/PassengerPinLookup.java), [PassengerLogin.java](../../backend/src/main/java/com/cruiseportal/passenger/login/PassengerLogin.java).
- **Seeders & tests:** [PassengerDemoSupport.java](../../backend/src/test/java/com/cruiseportal/passenger/PassengerDemoSupport.java), [PassengerFixtureLoader.java](../../backend/src/test/java/com/cruiseportal/passenger/PassengerFixtureLoader.java), [PassengerAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java), [MigrationTests.java](../../backend/src/test/java/com/cruiseportal/MigrationTests.java), [HealthTests.java](../../backend/src/test/java/com/cruiseportal/HealthTests.java), [MvcDiningMenusTests.java](../../backend/src/test/java/com/cruiseportal/MvcDiningMenusTests.java), [MvcDiningSessionsEntryTests.java](../../backend/src/test/java/com/cruiseportal/MvcDiningSessionsEntryTests.java), [MvcPassengerPortalTests.java](../../backend/src/test/java/com/cruiseportal/MvcPassengerPortalTests.java), [MvcReadPilotTests.java](../../backend/src/test/java/com/cruiseportal/MvcReadPilotTests.java), [MvcStaffAdminTests.java](../../backend/src/test/java/com/cruiseportal/MvcStaffAdminTests.java), [StaffLockContainmentTests.java](../../backend/src/test/java/com/cruiseportal/StaffLockContainmentTests.java).
- **Documentation:** [F-09-passenger-login.md](../contracts/F-09-passenger-login.md), [TDD_v0.17.md](../TDD_v0.17.md), [SEC-08-passenger-login-hardening.md](../contracts/SEC-08-passenger-login-hardening.md).

## 3. Automated Verification

- **Command:** `bash tests/ci/verify.sh --local` (2026-12-02)
- **Result:** Passed (0 failures, 0 errors, 0 skipped).
- **Counts:** Backend `332` tests (including `66` in [PassengerAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java), `MigrationTests`, and `HealthTests`); Passenger frontend `81` tests; Staff frontend `176` tests.
- **Key behaviors checked:**
  - `retainsFailuresOnSuccessAndEnforcesUniformLimitWithProgressiveBackoff`: verifies successful login does not clear failure history or `restriction_count`, escalates `300s` → `900s` → `3600s`, preserves guard during 24h quiet window on cleanup, and resets to tier 1 after 24h.
  - `unknownReferencesAreRestrictedAtTenAndOldGuardsAreCleaned`: verifies unknown booking references lock at `10` failures (`Retry-After: 300`).
  - `pinLookupIsDomainSeparatedPerBookingGroup`: verifies identical 6-digit PINs in two different booking groups produce distinct `pin_lookup` digests and authenticate only against their own group.

## 4. Issues / Review Notes

None. Existing local databases require reloading demo/fixture data (`bash tools/local/load-demo-data.sh`) because `passenger_credential.pin_lookup` values now include `booking_group_id` and the `passenger-pin:` domain prefix.
