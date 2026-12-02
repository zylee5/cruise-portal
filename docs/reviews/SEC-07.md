# SEC-07 — Dining check-in, release re-admission, and walk-in overlap integrity

**Status** — Ready for review

## Summary

Passenger reservation `CANCEL`, `REMOVE`, `LEAVE`, and `AUTO_CANCEL` now refuse with `409 ENTRY_ALREADY_RECORDED` once an affected attendee has a recorded `dining_entry`, backed by a PostgreSQL `BEFORE UPDATE` trigger (`V20`) and disabled controls with `"Checked in"` labels in the passenger UI. Released-attendee re-admission (`LATE_RELEASED` and `EXCEPTION`) now hard-blocks on `MEAL_LIMIT` and `OVERLAP` conflicts, and all voyage `dining_entry` rows are included in overlap and duplicate-session checks.

## Changes made

- Added `V20__dining_entry_attendee_guard.sql` creating `guard_entered_dining_attendee()` trigger on `dining_reservation_attendee`.
- Updated `ReservationCommandService`, `ReservationQueryService`, `ReservationRepository`, `ReservationResponse`, and `DiningSessionRepository` to block post-check-in cancel/remove/auto-cancel (`409 ENTRY_ALREADY_RECORDED`), expose `entered` on `ReservationResponse.Attendee`, count every uncounted `dining_entry` in occupancy queries, and include all voyage `dining_entry` rows in `ALREADY_IN_SESSION`, `OVERLAP`, and `MEAL_LIMIT` checks.
- Updated `DiningEntryService`, `DiningEntryRepository`, and `DiningEntryController` to run `MEAL_LIMIT` -> `OVERLAP` -> `NO_SEATS` checks for `RELEASED` attendees before and after the late cutoff, returning `reason` and `conflict` on `CANNOT_ADMIT_LATE` and `CANNOT_ADMIT`, and to union all voyage `dining_entry` rows into `OVERLAP` conflict checks.
- Updated passenger UI (`passengerApi.ts`, `Reservation.tsx`, `ReservationActions.tsx`) with `"Checked in"` display, disabled cancel/remove/leave controls for checked-in guests, and `409 ENTRY_ALREADY_RECORDED` handling, and staff UI (`Entry.tsx`) with `MEAL_LIMIT`/`OVERLAP` conflict rendering for `CANNOT_ADMIT_LATE` and `CANNOT_ADMIT`.
- Amended [R-06](../contracts/R-06-change-or-cancel-dining-reservation.md), [R-07](../contracts/R-07-dining-itinerary-and-managed-reservations.md), and [D-03-D-05](../contracts/D-03-D-05-dining-entry.md).

## Automated verification

`bash tests/ci/verify.sh --local` passed on 2 December 2026: 332 backend tests, 81 passenger component tests, and 176 staff component tests (0 failures).

- [DiningEntryTests.java](../../backend/src/test/java/com/cruiseportal/dining/entry/DiningEntryTests.java): verifies pre-start check-in blocking cancel/remove/auto-cancel (`409 ENTRY_ALREADY_RECORDED`), direct `V20` trigger rejection, released late & exception re-admission hard-blocks on `MEAL_LIMIT`/`OVERLAP` (including lock re-check on `admit`), and walk-in overlap/duplicate-session refusal across paid and different-meal sessions alongside valid non-overlapping multi-meal entries.
- [PassengerAuthenticationTests.java](../../backend/src/test/java/com/cruiseportal/passenger/PassengerAuthenticationTests.java), [MigrationTests.java](../../backend/src/test/java/com/cruiseportal/MigrationTests.java), & [HealthTests.java](../../backend/src/test/java/com/cruiseportal/HealthTests.java): verify `V20` migration and `entered` field in reservation OpenAPI and response payloads.
- [ReservationActions.test.tsx](../../frontend/passenger/src/features/dining/ReservationActions.test.tsx) & [Entry.test.tsx](../../frontend/staff/src/features/dining/entry/Entry.test.tsx): verify `"Checked in"` display, disabled controls, `409 ENTRY_ALREADY_RECORDED` race handling, and `CANNOT_ADMIT_LATE`/`CANNOT_ADMIT` conflict rendering.

## Issues / review notes

None. Full verification (`verify.sh`, `quality.sh`, `security.sh`) runs at the end of the SEC-05–SEC-10 sequence.
