# ARC-13-ARC-14 — Dining sessions and entry on Spring MVC

**Status** — Approved (29 November 2026)

## Summary

Spring MVC controllers, services and repositories now serve 14 staff dining routes, inside the `StaffApiFilter` request transaction and the `DeferredResponse` pipeline. The routes are restaurants (3), voyages (1), dining sessions with batch preview and batch create (6), and dining entry (4). `DiningApi` now handles only the menu routes that ARC-15 will migrate. `DiningStore`, `DiningBatch`, `DiningEntry` and the root `DiningSession` are removed. Receipts, audit events, batch results, entry outcomes and session renewal match the earlier behavior. The [plan](../IMPLEMENTATION_PLAN_Phase1.md#arc-13-arc-14--dining-sessions-and-entry-on-spring-mvc) gives the acceptance checks.

## Changes Made

### Gemini — implementation

- **Shared (`dining`):** Added [DiningJson.java](../../backend/src/main/java/com/cruiseportal/dining/DiningJson.java), strict request deserializers. Added `DiningLocks.lockEntryReceipt`, made `DiningProblem` and `DiningSavepoint` public in the module, and changed `DiningApi` to handle menus only.
- **ARC-13, `dining.restaurant`:** [RestaurantController](../../backend/src/main/java/com/cruiseportal/dining/restaurant/RestaurantController.java), [RestaurantService](../../backend/src/main/java/com/cruiseportal/dining/restaurant/RestaurantService.java), [RestaurantRepository](../../backend/src/main/java/com/cruiseportal/dining/restaurant/RestaurantRepository.java).
- **ARC-13, `dining.session`:** [DiningSessionController](../../backend/src/main/java/com/cruiseportal/dining/session/DiningSessionController.java), [DiningSessionService](../../backend/src/main/java/com/cruiseportal/dining/session/DiningSessionService.java), [DiningSessionRepository](../../backend/src/main/java/com/cruiseportal/dining/session/DiningSessionRepository.java), [DiningSession](../../backend/src/main/java/com/cruiseportal/dining/session/DiningSession.java). Each batch item runs in its own `DiningSavepoint`. The batch deserializer records per-item type errors, so `items[i].<field>` keeps the fixed field order.
- **ARC-14, `dining.entry`:** [DiningEntryController](../../backend/src/main/java/com/cruiseportal/dining/entry/DiningEntryController.java), [DiningEntryService](../../backend/src/main/java/com/cruiseportal/dining/entry/DiningEntryService.java), [DiningEntryRepository](../../backend/src/main/java/com/cruiseportal/dining/entry/DiningEntryRepository.java), [DiningEntryTimes](../../backend/src/main/java/com/cruiseportal/dining/entry/DiningEntryTimes.java). Scan and admit lock the passenger before the session. Release takes the receipt lock and then the session lock, as before.
- **Callers:** The menus, reservation and passenger window classes use the new repositories.
- **Portal:** [StaffApiRoutes.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffApiRoutes.java) marks the 14 routes as MVC. [StaffApiFilter.java](../../backend/src/main/java/com/cruiseportal/staffaccess/portal/StaffApiFilter.java) keeps the 64 KiB batch body limit and the 8 KiB default.
- **Tests:** Moved the entry and session tests into their packages with no change to expectations. Added the MVC and digest parity tests.

### Claude Code — verification and corrections

- [ReservationResponse.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/ReservationResponse.java) and [MenuPlanConcurrencyTests.java](../../backend/src/test/java/com/cruiseportal/dining/MenuPlanConcurrencyTests.java): replaced references to the removed classes. The build did not compile before this change.
- [MvcDiningSessionsEntryTests.java](../../backend/src/test/java/com/cruiseportal/MvcDiningSessionsEntryTests.java): corrected the passenger renewal query, which read a column that does not exist. Added `@DirtiesContext`, because one more cached context exhausted the test database connections and `DiningEntryHttpTests` failed. Moved the malformed-UUID request out of the no-renewal check (see Issues).

### TDD §2.2 naming, visibility and data rules

- **Naming:** `<Capability>Controller`, `<Capability>Service` and `<Capability>Repository` for restaurants, sessions and entry.
- **Visibility:** Controllers and services are package-private. `RestaurantRepository`, `DiningSessionRepository` and `DiningSession` are public because the menu, reservation and window packages use them. `DiningJson` is public for the module's request records.
- **Data:** Controllers map HTTP records to domain records. Services receive no raw body. Write digests come from typed fields through `jsonb_build_object`, as in ARC-06. `POST /sessions/{sessionId}/delete` returns `204` with no body.

## Automated Verification

29 November 2026, `bash tests/ci/verify.sh --local`: **Passed** (fourth run).

- Backend: **306 tests, 0 failures, 0 errors**. Checkstyle: **0 violations**. Passenger: **80 passed**. Staff: **164 passed**.
- Earlier runs on the same day failed. Run 1: a test did not compile. Run 2: a bad SQL column and the connection limit. Run 3: the malformed-UUID renewal assertion. The corrections above fixed each one.
- [MvcDiningSessionsEntryTests.java](../../backend/src/test/java/com/cruiseportal/MvcDiningSessionsEntryTests.java) (1): real Tomcat, filter chains and PostgreSQL for all 14 routes. It covers anonymous, non-HTTPS, other-portal, temporary, unauthorized, expired and revoked sessions, CSRF before mutations, the 8 KiB and 64 KiB limits, and routing edges. It runs the restaurant, session, batch and entry workflows with replay, a mixed batch (one item skipped for overlap, others added), injected commit failures for ARC-13 and ARC-14 (`503`, rollback, one sanitized log line), and OpenAPI coverage.
- Digest parity: [RestaurantDigestParityTests](../../backend/src/test/java/com/cruiseportal/dining/restaurant/RestaurantDigestParityTests.java), [DiningSessionDigestParityTests](../../backend/src/test/java/com/cruiseportal/dining/session/DiningSessionDigestParityTests.java) and [DiningEntryDigestParityTests](../../backend/src/test/java/com/cruiseportal/dining/entry/DiningEntryDigestParityTests.java) (1 each) prove that the typed digests equal the earlier raw-JSON digests.
- Unchanged expectations: [DiningManagementTests](../../backend/src/test/java/com/cruiseportal/staffaccess/DiningManagementTests.java) (10), [DiningEntryHttpTests](../../backend/src/test/java/com/cruiseportal/staffaccess/DiningEntryHttpTests.java) (2), [DiningEntryTests](../../backend/src/test/java/com/cruiseportal/dining/entry/DiningEntryTests.java) (16), [DiningEntryConcurrencyTests](../../backend/src/test/java/com/cruiseportal/dining/entry/DiningEntryConcurrencyTests.java) (5), [DiningSessionTests](../../backend/src/test/java/com/cruiseportal/dining/session/DiningSessionTests.java) (4), [DiningReservationConcurrencyTests](../../backend/src/test/java/com/cruiseportal/dining/DiningReservationConcurrencyTests.java) (14), [DiningMenusTests](../../backend/src/test/java/com/cruiseportal/dining/DiningMenusTests.java) (14), [StaffVenueAccessTests](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffVenueAccessTests.java) (7), [StaffPortalRouteTests](../../backend/src/test/java/com/cruiseportal/staffaccess/portal/StaffPortalRouteTests.java) (2, one dispatcher per route) and [ModuleArchitectureTests](../../backend/src/test/java/com/cruiseportal/ModuleArchitectureTests.java) (1).

## Manual Verification

1. The `backend` container of the running local stack was rebuilt (`docker compose up --build -d backend`) and it started.
2. Sign in to the staff portal (`https://localhost:5174`) as `STAFF-000001`. Create and edit a restaurant. Add a single session and a batch, including one item that overlaps another session. Edit and delete a session.
3. As a staff member with `dining.attendance.scan`, open the entry page of a session in progress. Scan a cruise card and admit the passenger. After the grace period, release a place.

## Issues / Review Notes

- **Malformed path UUID renews the session.** For example, `GET /dining/sessions/not-a-uuid/entry` returns `400` and renews, because the request now matches an MVC handler. The legacy route table did not match a malformed UUID, so the earlier request found no handler and did not renew. ARC-11 has the same behavior and the developer approved it there. Developer review is necessary.
- **Top-level type errors are rejected during request parsing.** This occurs before authorization and before the checks of earlier fields. Example: a request with a non-integer `defaultSeats` gets `400`, even from a user without permission. This follows the ARC-11 pattern. Batch items keep the fixed order.
- The manual steps above have not been done by a reviewer.
