# ARC-01-ARC-02 — Request-edge corrections

**Status** — Approved

## Summary

**ARC-01 (Claude Code).** A final filter chain denies every path outside the passenger and staff API prefixes with `403` (decision Q2). It permits only `GET /api/v1/health` and the container error dispatch. Each unexpected `503` in either portal writes one log line with the request ID, route template, exception classes and SQLState only. See the [backend architecture assessment](../design/backend-architecture-assessment.md), S1 and F3.

**ARC-02.** Closed without code. On 28 November 2026 the developer selected decision Q3 option B. F-09 §4 records the accepted difference.

## Changes made

- [DefaultDenySecurityConfiguration.java](../../backend/src/main/java/com/cruiseportal/DefaultDenySecurityConfiguration.java): new lowest-order chain. CSRF, logout, request cache and session storage are off.
- [StaffSecurityConfiguration.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffSecurityConfiguration.java): the staff chain matches `/api/v1/staff/**` only, with order 2.
- [RequestFailureLog.java](../../backend/src/main/java/com/cruiseportal/RequestFailureLog.java): new shared log helper. It never logs the exception message, stack trace, parameters, body or cookies.
- [StaffApiFilter.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiFilter.java), [PassengerApi.java](../../backend/src/main/java/com/cruiseportal/passenger/PassengerApi.java): call the helper in the unexpected-failure handler.

## Automated verification

28 November 2026:

- `bash tests/ci/quality.sh`: passed.
- `bash tests/ci/verify.sh` (full): passed. Backend 284 tests, 0 failures. Frontend 80 and 164 component tests, 90 browser tests, the proxy tests and the fixture and deploy checks passed. The deliberate rejection probes failed as expected.
- New and changed tests:
  - [HealthTests](../../backend/src/test/java/com/cruiseportal/HealthTests.java) `pathsOutsideBothApiPrefixesAreDenied`: `GET` on `/`, `/unknown`, `/api/v1/unknown`, `/logout`, `/error`, `/api/v1/health/extra` and other paths gives `403` with no cookie. `POST`, `PUT` and `DELETE` on health and `POST /logout` give `403`. `otherActuatorEndpointsAreNotExposed` now expects `403` instead of `404` (decision Q2). Health still returns `200`.
  - [StaffAuthenticationTests](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAuthenticationTests.java) and [PassengerAuthenticationTests](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java) `unexpectedFailureLogsOneSanitizedLine`: a check constraint forces a `503`. Exactly one line appears, with the route template and SQLState `23514`. The constraint name (from the SQL message), Staff ID, booking reference, PIN, cookie, query parameter and stack trace are absent.

## Manual verification

In the running local stack, after the backend rebuild: through the staff proxy (`https://localhost:5174`), `/api/v1/health` and `/api/v1/staff/auth/csrf` return `200`, and `/api/v1/unknown` and `/api/v1/env` return `403`. The passenger CSRF route (`https://localhost:5173`) returns `200`.

## Issues / review notes

- Unknown actuator paths such as `/api/v1/env` now return `403` instead of `404`. This is the Q2 decision.
- The passenger and staff chains still permit all requests at `AuthorizationFilter`. Their terminal filters dispatch before it runs. The route-level principal rules start with ARC-05, as the assessment recommends.
- The menu-file background poll ([MenuFiles.java](../../backend/src/main/java/com/cruiseportal/dining/MenuFiles.java)) still ignores failures without a log line. It is not an HTTP `503`, so ARC-01 does not cover it.
