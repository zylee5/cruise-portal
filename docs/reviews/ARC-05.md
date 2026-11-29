# ARC-05 — Spring MVC read pilot

**Status** — Approved (29 November 2026; developer accepted Spring MVC for ARC-06 to ARC-16)

## Summary

`GET /api/v1/passenger/me/itinerary` and `GET /api/v1/staff/dining/sessions/{sessionId}/reservations` now run through Spring MVC controllers inside the existing portal request adapters and transactions. Both security chains enforce explicit public routes and portal-specific authorities, buffer MVC responses in memory until commit, and preserve baseline status codes, JSON, headers, session renewal, failure logging, and OpenAPI descriptions.

## Changes Made

- **Shared MVC plumbing (`com.cruiseportal`):** Added [SessionActivity.java](../../backend/src/main/java/com/cruiseportal/SessionActivity.java), [ApiError.java](../../backend/src/main/java/com/cruiseportal/ApiError.java), [DeferredResponse.java](../../backend/src/main/java/com/cruiseportal/DeferredResponse.java), and [ApiExceptionHandler.java](../../backend/src/main/java/com/cruiseportal/ApiExceptionHandler.java) (mapping unknown routes, unsupported methods, and invalid path types to `400 INVALID_REQUEST` per Q1, and `AccessDeniedException` to `403 ACCESS_DENIED`).
- **Passenger portal (`passenger.portal`):** Moved `PassengerApi`, `PassengerSecurityConfiguration`, `PassengerSessions`, and `PassengerApiDescription` into `passenger.portal`. Added framework URL authorization (`PORTAL_PASSENGER`), deferred MVC dispatch after `AuthorizationFilter`, and `@SessionActivity`-driven renewal. Updated [PassengerAuthentication.java](../../backend/src/main/java/com/cruiseportal/passenger/PassengerAuthentication.java) for intra-module access.
- **Staff portal (`staffaccess`):** Updated [StaffSecurityConfiguration.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffSecurityConfiguration.java), [StaffApiFilter.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiFilter.java), [StaffAccessService.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffAccessService.java), [StaffCsrfTokenRepository.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffCsrfTokenRepository.java), and [StaffApiRoutes.java](../../backend/src/main/java/com/cruiseportal/staffaccess/StaffApiRoutes.java) to install `PORTAL_STAFF` / `PORTAL_STAFF_TEMPORARY` before `AuthorizationFilter`, preserve `403 PASSWORD_CHANGE_REQUIRED` and F-07 renewal, and route migrated endpoints through `DispatcherServlet` with `DeferredResponse`.
- **Pilot reads:**
  - Passenger itinerary: Added [PassengerPlansController.java](../../backend/src/main/java/com/cruiseportal/passengerplans/itinerary/PassengerPlansController.java) and [PassengerPlansService.java](../../backend/src/main/java/com/cruiseportal/passengerplans/itinerary/PassengerPlansService.java) (Exception X2: no repository). Removed `/me/itinerary` from [PassengerPlansApi.java](../../backend/src/main/java/com/cruiseportal/passengerplans/PassengerPlansApi.java).
  - Staff session reservations: Added [StaffReservationController.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/StaffReservationController.java) and [DiningExceptionHandler.java](../../backend/src/main/java/com/cruiseportal/dining/DiningExceptionHandler.java); added `@Transactional(propagation = Propagation.MANDATORY, noRollbackFor = ...)` to [ReservationQueryService.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/ReservationQueryService.java); removed legacy dispatch from [DiningApi.java](../../backend/src/main/java/com/cruiseportal/dining/DiningApi.java).
- **TDD §2.2 naming and data rules:** Both migrated capabilities comply (`PassengerPlansController`/`PassengerPlansService`/`PassengerPlansItineraryResponse` with Exception X2; `StaffReservationController`/`ReservationQueryService`/`ReservationRepository`/`ReservationSessionResponse`; shared `ApiError`; pure domain records for both reads). Exception carried from ARC-03.1: `ReservationQueryService.Reservation` keeps `@JsonInclude` for the unmigrated passenger reservation route until ARC-06–ARC-08.
- **Decision Q11 (OpenAPI generator for Spring Boot 4.1):** `springdoc-openapi` v3.x (3.1.x–3.2.x, e.g., `org.springdoc:springdoc-openapi-starter-webmvc-api`) supports Spring Boot 4.1.x and Java 25 on Maven Central. No dependency was added in ARC-05; OpenAPI output remains unchanged.

## Automated Verification

29 November 2026:

- `bash tests/ci/verify.sh` (full verification): **Passed**.
  - Backend: **291 tests, 0 failures, 0 errors, 0 skipped**; Checkstyle **0 violations**.
  - Passenger frontend: **6 test files, 80 tests passed**.
  - Staff frontend: **8 test files, 164 tests passed**.
  - Browser end-to-end (Playwright): **90 passed**.
  - Nginx proxy checks: **10 passed, 0 failed**.
  - Fixture loaders, server-deploy script tests, fictional-data/demo-seeding checks, and CI failure/report-retention probes: **all passed**.

28 November 2026:

- `bash tests/ci/verify.sh --local`: **Passed** (same backend, Checkstyle, and frontend counts above).
- Key executed tests:
  - [MvcReadPilotTests.java](../../backend/src/test/java/com/cruiseportal/MvcReadPilotTests.java) (3 tests, `RANDOM_PORT` real Tomcat + security chains + PostgreSQL): success, JSON/headers/renewal, anonymous access, non-HTTPS, cross-portal cookies, expired/revoked/temporary sessions, venue 403, missing 404, invalid UUID 400, wrong method, unknown path, trailing slash, encoded slash, OpenAPI, health/public routes, and injected outer-commit failure (proving no `200` leaves before commit, renewal rolls back, and one sanitized log line is written).
  - [PassengerPortalRouteTests.java](../../backend/src/test/java/com/cruiseportal/passenger/portal/PassengerPortalRouteTests.java) & [StaffPortalRouteTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffPortalRouteTests.java): assert legacy and MVC route sets are disjoint, complete, and declare `@SessionActivity`.
  - [ModuleArchitectureTests.java](../../backend/src/test/java/com/cruiseportal/ModuleArchitectureTests.java): 10 approved modules verified with no forbidden dependencies or cycles.
  - [PassengerAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java) (66 tests) and [DiningManagementTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/DiningManagementTests.java) (10 tests): updated harness to dispatch through `MockMvc` with the real `FilterChainProxy` (assessment F6); all existing assertions pass unchanged.

## Manual Verification

1. The running local Docker stack's `backend` container was rebuilt (`docker compose up --build -d backend`).
2. Sign in to the passenger portal (`https://passenger.localhost:5173`) and open **My plans → Itinerary**; confirm items load normally.
3. Sign in to the staff portal (`https://localhost:5174`) as a restaurant manager or entry host and open a dining session's reservations; confirm counts and reservations load normally.

## Issues / Review Notes

- **Pilot finding (`MANDATORY` rollback behavior):** `@Transactional(propagation = Propagation.MANDATORY)` still marks the outer request transaction rollback-only when a method throws a `RuntimeException` (`AccessDeniedException`, `DiningProblem`), turning `403`/`404` into `503 UnexpectedRollbackException`. Adding `noRollbackFor` for domain/authorization exceptions preserves F-07 renewal while keeping unexpected exceptions rolling back. Apply this rule in ARC-06–ARC-15.
- **Pilot decision:** On 29 November 2026 the developer approved ARC-05 and accepted Spring MVC for ARC-06 to ARC-16, and selected typed-command canonical `jsonb_build_object(...)` hashing in `ReservationRepository` for the ARC-06–ARC-08 idempotency digest.
- **Q11 OpenAPI check:** `springdoc-openapi` v3.x supports Spring Boot 4.1.x; decision Q11 applies in ARC-16.
