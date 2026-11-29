# ARC-12.1 — Spring MVC corrections

**Status** — Approved (29 November 2026)

## Summary

This task corrects four results of the ARC-05 to ARC-12 audit. The [plan](../IMPLEMENTATION_PLAN_Phase1.md#arc-121--spring-mvc-corrections) gives the decisions and acceptance checks.

- A Spring MVC request with a non-JSON `Accept` header gets `406 NOT_ACCEPTABLE` before the handler runs. Before, it got `503` and a stack trace in the log.
- An `IllegalArgumentException` that reaches a controller now gives `503` and one sanitized log line, not `400`.
- The upload recheck compares the CSRF token in constant time.
- The passenger reservation request records use Bean Validation. Their responses do not change.

## Changes Made

### Claude Code — implementation

- **Shared:** [ApiExceptionHandler.java](../../backend/src/main/java/com/cruiseportal/ApiExceptionHandler.java) maps `406` and Bean Validation errors, and no longer maps `IllegalArgumentException`. Every error body sets JSON as its content type, here and in the Dining and Staff handlers. [RequestValidation.java](../../backend/src/main/java/com/cruiseportal/RequestValidation.java) selects the first invalid field in declaration order.
- **Controllers:** All 15 controllers declare `produces = application/json`. The passenger menu file route declares PDF, PNG and JPEG.
- **Passenger reservations:** [PassengerReservationController.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/PassengerReservationController.java) uses `@Valid` with `@NotNull` and `@PositiveOrZero` constraints. [DiningValidationHandler.java](../../backend/src/main/java/com/cruiseportal/dining/DiningValidationHandler.java) keeps the Dining field error.
- **Upload:** [StaffApiFilter.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffApiFilter.java) uses `MessageDigest.isEqual`.
- **Dependency:** `spring-boot-starter-validation` in [pom.xml](../../backend/pom.xml).
- **Documents:** Plan entry and line 452. Upload order note in [D-01-D-02](../contracts/D-01-D-02-dining-menus.md).

## Automated Verification

29 November 2026:

- `bash tests/ci/verify.sh --local`: **Passed**. Backend **310 tests, 0 failures**, Checkstyle **0 violations**. Passenger frontend **80 tests**, staff frontend **164 tests** passed.
- `bash tests/ci/security-checks.sh`: **Passed**. `bash tests/ci/security.sh`: **Passed**, **0 vulnerability findings**.
- New and changed tests:
  - [MvcReadPilotTests.java](../../backend/src/test/java/com/cruiseportal/MvcReadPilotTests.java), `acceptHeaderContentTypeAndUnexpectedArgumentFailures`. It covers:
    - `406` on passenger and staff routes for three `Accept` values, with no renewal and no failure log. JSON and `*/*` requests still get `200`.
    - A `406` write that stops before the handler and creates no reservation.
    - The file route: `406` for `text/html`, and a JSON `404` body for a client that asks for a PDF.
    - `400` for a malformed `Content-Type`.
    - Eight passenger field-error cases, with the same message, the same field and a renewed session.
    - A simulated `IllegalArgumentException` that gives `503` and one log line naming it as the root cause.
  - [RequestValidationTests.java](../../backend/src/test/java/com/cruiseportal/RequestValidationTests.java) (3 tests): declaration order, nested fields and list indexes.
  - [PassengerPortalRouteTests.java](../../backend/src/test/java/com/cruiseportal/passenger/portal/PassengerPortalRouteTests.java) and [StaffPortalRouteTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/portal/StaffPortalRouteTests.java): each Spring MVC route declares its formats.

## Manual Verification

The local stack's `backend` was rebuilt (`docker compose up --build -d backend`). As demo passenger Kenneth: `GET /me/voyage` with `Accept: text/html` returned `406` with the JSON error body. With `Accept: application/json` it returned `200`. `POST /dining/reservations` with `{}` returned `400` with `fields: ["mutationId"]`. The backend log had no failure lines.

## Issues / Review Notes

- The approved `406` message says "JSON only". On the menu file route, the response would be a PDF or an image.
- The staff routes keep manual validation, because F-06 requires authorization before validation.
- Other Spring errors that the default resolver turns into an error status still end as `503`, for example a missing required header. No current route has such a parameter.
