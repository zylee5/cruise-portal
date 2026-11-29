# ARC-06-ARC-08 — Passenger portal on Spring MVC

**Status** — Approved (29 November 2026)

## Summary

Every passenger route outside the X1 portal authentication routes (`/auth/csrf`, `/auth/login`, `/auth/session`, `/auth/logout`) and `/openapi` now runs through Spring MVC controllers, services, and repositories inside the `PassengerApi` request transaction and `DeferredResponse` pipeline. All 13 migrated passenger routes preserve baseline status codes, JSON shapes, headers, CSRF ordering, session renewal, idempotency digests, lock ordering, and OpenAPI descriptions. Legacy handlers `PassengerDiningApi` and `PassengerPlansApi` are removed, and `PassengerAuthentication` is split into `passenger.login` and `passenger.profile`.

## Changes Made

### Shared MVC plumbing (`com.cruiseportal` and `passenger.portal`)

- [ApiExceptionHandler.java](../../backend/src/main/java/com/cruiseportal/ApiExceptionHandler.java): Added `HttpMessageNotReadableException` and `HttpMediaTypeNotSupportedException` mapping to `400 INVALID_REQUEST`, extracting the first Jackson property path into `fields` when present.
- [DeferredResponse.java](../../backend/src/main/java/com/cruiseportal/DeferredResponse.java): Permitted controller `Cache-Control` headers that retain `no-store` so binary menu downloads preserve `Cache-Control: private, no-store` (D-01-D-02).
- [PassengerApi.java](../../backend/src/main/java/com/cruiseportal/passenger/portal/PassengerApi.java) and [PassengerSecurityConfiguration.java](../../backend/src/main/java/com/cruiseportal/passenger/portal/PassengerSecurityConfiguration.java): Marked all 13 non-X1 passenger routes as MVC, bounded MVC `POST`/`PUT` bodies to 8 KiB before starting a transaction (including chunked requests), wired `PassengerLogin` and `PassengerAccessService`, and retired legacy module dispatch.

### ARC-06 — First MVC write: create dining reservation

- [PassengerReservationController.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/PassengerReservationController.java) and [ReservationResponse.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/ReservationResponse.java): Added `POST /api/v1/passenger/dining/reservations` with typed request/response records, strict UUID deserializers, fixed-order field validation, and `@SessionActivity(RENEWS)`.
- [ReservationCommandService.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/ReservationCommandService.java), [ReservationRepository.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/ReservationRepository.java), and [DiningExceptionHandler.java](../../backend/src/main/java/com/cruiseportal/dining/DiningExceptionHandler.java): Made `ReservationCommandService` package-private, replaced raw JSON inputs with typed domain commands, enforced `@Transactional(propagation = MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})` around `DiningSavepoint`, computed `jsonb_build_object(...)` idempotency digests in `ReservationRepository` matching pre-ARC-06 bytes, removed `@JsonInclude` from `ReservationQueryService.Reservation`, and mapped `Reservation` details in `DiningExceptionHandler` to `ReservationResponse`.

### ARC-07 — Passenger reads

- **Passenger profile and login split (`passenger.profile`, `passenger.login`):** Split `PassengerAuthentication` and moved `PassengerPinLookup` into [PassengerLogin.java](../../backend/src/main/java/com/cruiseportal/passenger/login/PassengerLogin.java), [PassengerPinLookup.java](../../backend/src/main/java/com/cruiseportal/passenger/login/PassengerPinLookup.java), [PassengerRepository.java](../../backend/src/main/java/com/cruiseportal/passenger/profile/PassengerRepository.java), [PassengerAccessService.java](../../backend/src/main/java/com/cruiseportal/passenger/profile/PassengerAccessService.java), [PassengerSummaryService.java](../../backend/src/main/java/com/cruiseportal/passenger/profile/PassengerSummaryService.java), and [PassengerSummaryController.java](../../backend/src/main/java/com/cruiseportal/passenger/profile/PassengerSummaryController.java) (`GET /me/voyage`).
- **Passenger plans (`passengerplans.itinerary`):** Added `GET /me/managed-reservations` to [PassengerPlansController.java](../../backend/src/main/java/com/cruiseportal/passengerplans/itinerary/PassengerPlansController.java) and [PassengerPlansService.java](../../backend/src/main/java/com/cruiseportal/passengerplans/itinerary/PassengerPlansService.java); removed `PassengerPlansApi`.
- **Dining window and group (`dining.window`):** Added [PassengerDiningController.java](../../backend/src/main/java/com/cruiseportal/dining/window/PassengerDiningController.java) and [PassengerDiningService.java](../../backend/src/main/java/com/cruiseportal/dining/window/PassengerDiningService.java) (`GET /dining/sessions`, `GET /dining/group`), unifying the 3-day window calculation and moving the window SQL to [DiningStore.java](../../backend/src/main/java/com/cruiseportal/dining/DiningStore.java).
- **Passenger menus and files (`dining.menu`):** Added [PassengerMenuController.java](../../backend/src/main/java/com/cruiseportal/dining/menu/PassengerMenuController.java) and package-private [MenuQueryService.java](../../backend/src/main/java/com/cruiseportal/dining/menu/MenuQueryService.java) (`GET /dining/sessions/{sessionId}/menu`, `GET /dining/menu-files/{fileId}`), delegating to [DiningMenus.java](../../backend/src/main/java/com/cruiseportal/dining/DiningMenus.java) and [MenuFiles.java](../../backend/src/main/java/com/cruiseportal/dining/MenuFiles.java) until ARC-15.
- **Reservation read (`dining.reservation`):** Added `GET /dining/reservations/{reservationId}` to `PassengerReservationController` and `ReservationQueryService.read(UUID)`; removed `PassengerDiningApi`.

### ARC-08 — Passenger reservation writes

- Added `POST /dining/reservations/{reservationId}/transfer`, `/attendees`, `/attendees/{passengerId}/remove`, and `/cancel` in `PassengerReservationController` with typed request records, strict UUID/long deserializers, typed `ReservationCommandService` commands (`TransferReservation`, `AddAttendees`, `RemoveAttendee`, `CancelReservation`), `ReservationChangeResponse`, and PostgreSQL `jsonb_build_object(...)` digests in `ReservationRepository`.

### TDD §2.2 naming, visibility, and data rules

- **Naming:** All extracted capabilities comply (`PassengerSummaryController`/`PassengerSummaryService`/`PassengerRepository`; `PassengerPlansController`/`PassengerPlansService` with Exception X2; `PassengerDiningController`/`PassengerDiningService` using `DiningStore` until ARC-13; `PassengerMenuController`/`MenuQueryService` using `DiningMenus`/`MenuFiles` until ARC-15; `PassengerReservationController`/`ReservationCommandService`/`ReservationQueryService`/`ReservationRepository`). `PassengerLogin` stays without a `Service` suffix as an Exception X1 portal authentication helper (matching `backend-architecture-assessment.md` §8.2 and developer confirmation).
- **Visibility:** All controllers, repositories, and single-package services (`PassengerSummaryService`, `PassengerPlansService`, `MenuQueryService`, `ReservationCommandService`) are package-private; only types called by another package in the same module remain `public`.
- **Data:** All JSON controllers return typed response records (`PassengerSummaryResponse`, `PassengerPlansItineraryResponse`, `PassengerPlansManagedResponse`, `PassengerDiningSessionsResponse`, `PassengerDiningGroupResponse`, `MenuSessionResponse`, `ReservationResponse`, `ReservationChangeResponse`) and map HTTP records to and from pure domain records without framework/JSON annotations; JSON annotations appear only on HTTP records and `ApiError`. Exceptions: binary file download `GET /dining/menu-files/{fileId}` returns `ResponseEntity<byte[]>` (non-JSON payload); `spring-boot-starter-validation` is not in `pom.xml`, so strict Jackson deserializers on HTTP records and fixed-order manual validation enforce `fields` ordering per TDD §2.2.

## Automated Verification

29 November 2026:

- `bash tests/ci/verify.sh --local` (after naming and visibility updates): **Passed**.
  - Backend: **295 tests, 0 failures, 0 errors, 0 skipped**; Checkstyle **0 violations**.
  - Passenger frontend: **6 test files, 80 tests passed**.
  - Staff frontend: **8 test files, 164 tests passed**.
- Key executed tests:
  - [MvcPassengerPortalTests.java](../../backend/src/test/java/com/cruiseportal/MvcPassengerPortalTests.java) (3 tests, `RANDOM_PORT` real Tomcat + security chains + PostgreSQL): covers all 13 passenger MVC routes, CSRF before mutation, replay, `REQUEST_ID_REUSED` (including empty `attendeeIds`), rejected-write renewal, `413 REQUEST_TOO_LARGE`, injected commit failures on create and transfer (rolling back writes and renewal with one sanitized log line), binary menu file headers (`Cache-Control: private, no-store`, `Content-Disposition`, `CSP`, `nosniff`), and two concurrent HTTP `POST /dining/reservations` requests for the last seat giving one `201` and one `409 NOT_ENOUGH_SEATS`.
  - [ReservationDigestParityTests.java](../../backend/src/test/java/com/cruiseportal/dining/reservation/ReservationDigestParityTests.java) (1 test, PostgreSQL): proves `ReservationRepository` typed `jsonb_build_object(...)` digests match pre-ARC-06 raw-JSON `payload_digest` bytes for create (single, multi-ordered, empty), transfer, add, remove, and cancel.
  - [PassengerPortalRouteTests.java](../../backend/src/test/java/com/cruiseportal/passenger/portal/PassengerPortalRouteTests.java) (1 test): asserts all 13 MVC routes and 5 X1/OpenAPI legacy routes are disjoint, complete, declare `@SessionActivity`, and have zero registered `PassengerRouteHandler` beans.
  - [PassengerAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java) (66 tests), [DiningReservationConcurrencyTests.java](../../backend/src/test/java/com/cruiseportal/dining/DiningReservationConcurrencyTests.java) (14 tests), [PassengerDiningReadQueryTests.java](../../backend/src/test/java/com/cruiseportal/dining/PassengerDiningReadQueryTests.java) (1 test), [DiningMenusTests.java](../../backend/src/test/java/com/cruiseportal/dining/DiningMenusTests.java), [DiningEntryTests.java](../../backend/src/test/java/com/cruiseportal/dining/DiningEntryTests.java), [DiningEntryConcurrencyTests.java](../../backend/src/test/java/com/cruiseportal/dining/DiningEntryConcurrencyTests.java), [MvcReadPilotTests.java](../../backend/src/test/java/com/cruiseportal/MvcReadPilotTests.java) (3 tests), and [ModuleArchitectureTests.java](../../backend/src/test/java/com/cruiseportal/ModuleArchitectureTests.java) (1 test): all passed.

## Manual Verification

1. The running local Docker stack's `backend` container was rebuilt (`docker compose up --build -d backend`).
2. Sign in to the passenger portal (`https://passenger.localhost:5173`) as Kenneth (`RM-7K2Q4M`, PIN `472915`).
3. Verify **Voyage**, **Dining** (sessions list, session menu, menu file download), **My plans → Itinerary**, and **My plans → Managed** load normally.
4. Create a dining reservation for Kenneth and Siew Lan, add Jun Hao, transfer management to Siew Lan, remove an attendee, and cancel a reservation; confirm updates reflect cleanly in the UI.

## Issues / Review Notes

None.
