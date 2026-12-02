# SEC-07 — Dining check-in, release re-admission, and walk-in overlap integrity

**Status:** Approved
**Date:** 2026-12-02
**Sources:** [PRD v1.2 §§8.2–8.4, 9.1](../PRD_v1.2.md), [TDD v0.17 §§3.2–3.3, 4.1](../TDD_v0.17.md), [R-06 contract](R-06-change-or-cancel-dining-reservation.md), [R-07 contract](R-07-dining-itinerary-and-managed-reservations.md), [D-03-D-05 contract](D-03-D-05-dining-entry.md).
**Approval:** Approved by the developer in chat on 2 December 2026. Task-completion approval remains separate.

## 1. Scope

SEC-07 closes three dining capacity and meal-limit integrity bypasses across passenger reservations and staff dining entry.

Delivered:

- Pre-start post-check-in protection (`SEC-04`): block passenger `REMOVE`, `LEAVE`, `CANCEL`, and `AUTO_CANCEL` when an affected attendee already has a recorded `dining_entry`, enforce the invariant in PostgreSQL via a trigger, harden occupancy/limit queries to account for `dining_entry`, and disable those controls in the passenger reservation UI once an entry is recorded.
- Released-attendee conflict enforcement (`SEC-05`): run complimentary meal-limit (`MEAL_LIMIT`) and time-overlap (`OVERLAP`) checks when evaluating or admitting a `RELEASED` attendee before or after the late-admission cutoff, hard-blocking both `LATE_RELEASED` and `EXCEPTION` admissions when a conflict exists.
- Walk-in overlap enforcement (`SEC-20`): include all voyage `dining_entry` rows in time-overlap (`OVERLAP`) and `ALREADY_IN_SESSION` checks across both staff walk-in evaluation and passenger reservation creation/addition.
- Flyway migration `V20__dining_entry_attendee_guard.sql` (or next free migration number).
- Corresponding amendments to [R-06](R-06-change-or-cancel-dining-reservation.md), [R-07](R-07-dining-itinerary-and-managed-reservations.md), and [D-03-D-05](D-03-D-05-dining-entry.md).

Out of scope:

- Changing the 10-minute pre-start check-in opening window (`DiningEntryTimes.opensAt`).
- Changing cruise-card scan rate limiting (`SEC-29`, tracked separately).
- Paid dining settlement rules (`N-08`–`N-10`).

## 2. Feature Decisions

The developer selected these options during review on 2 December 2026. Explicit contract approval authorizes implementation.

1. **Block post-check-in cancel, remove, and leave (`SEC-04`, amends R-06 & D-03-D-05):**
   - On `POST .../attendees/{passengerId}/remove`:
     - If the target attendee has a recorded `dining_entry` for the reservation's session, refuse with HTTP `409` and error code `ENTRY_ALREADY_RECORDED`.
     - If a manager `LEAVE` would trigger `AUTO_CANCEL` (no eligible adult successor remains, or no other active attendee remains), and any active attendee on the reservation has a recorded `dining_entry`, refuse with `409 ENTRY_ALREADY_RECORDED`.
   - On `POST .../cancel`:
     - If any attendee on the reservation has a recorded `dining_entry` for the session, refuse with `409 ENTRY_ALREADY_RECORDED`.
   - Error message: `"Cannot cancel or remove a guest who has already checked in."`
   - Adding new attendees (`POST .../attendees`) and transferring management (`POST .../transfer`) remain unaffected before their existing cutoffs.
   - **Passenger UI update (amends D-03-D-05 item 14 and R-06 §3):**
     - `ReservationResponse.Attendee` adds `entered` (`boolean`: true when a `dining_entry` exists for that attendee in this session).
     - On the passenger reservation page (`Reservation.tsx` / `ReservationActions.tsx`), follow the existing UI design:
       - Show a concise status line on a checked-in attendee row (matching the existing `Place released` line style): `"Checked in"`.
       - Disable or omit `Remove` / `Leave` on an attendee whose `entered` is `true`, and disable `Leave` when `leavePreview.cancels` is `true` and any attendee has `entered === true`.
       - Disable `Cancel reservation` when any attendee has `entered === true`.
       - Handle `409 ENTRY_ALREADY_RECORDED` cleanly in the existing alert banner if a check-in occurs concurrently after the page loaded.
   - **Defense in depth:** Update `DiningSessionRepository.ACTIVE_PLACES` and `ReservationRepository.snapshots` so allocated seats count every `dining_entry` not already counted through an `ACTIVE` attendee row.
2. **Hard-block conflicting `RELEASED` re-admissions (`SEC-05`, amends D-03-D-05 Decision 5 #6):**
   - When evaluating or admitting a `RELEASED` attendee (`place != null && !held`), check in order:
     1. Complimentary meal-period limit (`MEAL_LIMIT`) when the session's restaurant is `COMPLIMENTARY`.
     2. Session time overlap (`OVERLAP`) across all active reservations and all `dining_entry` rows in the same voyage.
     3. Free seat availability (`NO_SEATS`).
   - A `MEAL_LIMIT` or `OVERLAP` conflict hard-blocks **both** normal late re-admission (at or before the 30-minute cutoff) **and** post-cutoff exception admission — never restoring `status = 'ACTIVE'` alongside a conflicting active place or entry.
   - Return the refusal reason and `conflict` (`{ restaurantName, sessionDate, localStart, localEnd, kind }`) to the staff entry UI (`Entry.tsx`) so door staff see why admission is refused.
3. **Include all `dining_entry` rows in overlap and duplicate-session checks (`SEC-20`, amends D-03-D-05 Decision 5 #7 and R-03/R-04):**
   - In `DiningEntryRepository.findConflict`, when `mealLimit == false` (`OVERLAP`), union `dining_entry` rows for the passenger in the same voyage where `s.starts_at < targetEndsAt AND s.ends_at > targetStartsAt` (regardless of `counts_for_meal_limit`).
   - In `ReservationRepository` and `ReservationQueryService` (`forViewer`, `limits`, `limit`), load all voyage `dining_entry` rows for the target passengers (carrying `counts_for_meal_limit`, `session_id`, `starts_at`, `ends_at`, `session_date`, `meal_period`, `restaurant_name`) regardless of whether the target restaurant is complimentary:
     - Return `ALREADY_IN_SESSION` if the passenger already has a `dining_entry` for the target session.
     - Return `OVERLAP` if any `dining_entry` overlaps `[target.startsAt, target.endsAt)`.
     - Retain `MEAL_LIMIT` for complimentary targets when `counts_for_meal_limit = true` (and for any complimentary `dining_entry` row in that date and meal period).

## 3. Interfaces and Data

### Passenger reservation API (`ReservationResponse`)

- `ReservationResponse.Attendee` adds `entered` (`boolean`).
- `POST /api/v1/passenger/dining/reservations/{reservationId}/cancel` and `POST .../attendees/{passengerId}/remove` add `409 ENTRY_ALREADY_RECORDED`.

### Staff dining entry scan & admit API (`DiningEntryController`)

Extend `CANNOT_ADMIT_LATE` and `CANNOT_ADMIT` payloads to carry `reason` and `conflict` cleanly (backward-compatible additions):

| `result` | Fields |
|---|---|
| `CANNOT_ADMIT_LATE` | `reason` (`NO_SEATS`, `MEAL_LIMIT`, or `OVERLAP`), `conflict` (`Conflict` or `null`), `releasedAt`, `reservation` |
| `CANNOT_ADMIT` | `reason` (`NO_SEATS`, `MEAL_LIMIT`, or `OVERLAP`), `conflict` (`Conflict` or `null`), `releasedAt`, `reservation` |

- `Entry.tsx` renders `MEAL_LIMIT` and `OVERLAP` messages (naming the conflicting restaurant and time) for `CANNOT_ADMIT_LATE` and `CANNOT_ADMIT`, matching its existing `CANNOT_ADMIT_WALK_IN` wording.

### Database migration (`V20__dining_entry_attendee_guard.sql`)

- Create a `BEFORE UPDATE` row trigger on `dining_reservation_attendee`:
  - If `OLD.status = 'ACTIVE'` and `NEW.status <> 'ACTIVE'` and `EXISTS (SELECT 1 FROM dining_entry WHERE attendee_id = OLD.id)`, raise an exception (`Cannot change attendee status after dining entry is recorded`).

## 4. Failure and Consistency Rules

- `ReservationCommandService.change` checks `dining_entry` after acquiring the existing passenger, session, and reservation `FOR UPDATE` locks (R-06 Decision 7), preventing a concurrent check-in and cancel/remove race.
- `DiningEntryService.scan` and `admit` already acquire passenger and session locks (D-03-D-05 Guarantee G5); `admit` re-runs `evaluate` under lock so a concurrent reservation or walk-in made between `scan` and `admit` blocks re-admission and returns the updated refusal result without writing an entry.
- The PostgreSQL `BEFORE UPDATE` trigger guarantees no code path can transition a checked-in attendee out of `ACTIVE`.

## 5. Acceptance Checks

1. **Pre-start check-in blocks cancel/remove:** After staff scan a reserved attendee during `[startsAt - 10m, startsAt)`, passenger `CANCEL` and `REMOVE`/`LEAVE` on that attendee return `409 ENTRY_ALREADY_RECORDED`; removing another *unchecked-in* attendee on the same reservation still succeeds if no auto-cancel cancels a checked-in attendee.
2. **Manager auto-cancel guard:** If a manager leaves a reservation with only a checked-in minor remaining (which would trigger `AUTO_CANCEL`), the server returns `409 ENTRY_ALREADY_RECORDED` and keeps the reservation intact.
3. **Database trigger guard:** Attempting to `UPDATE dining_reservation_attendee SET status = 'CANCELLED'` (or `'REMOVED'` / `'RELEASED'`) when a referencing `dining_entry` exists fails at the database layer.
4. **Released re-admission conflict:** A released attendee who books or walks into another complimentary or overlapping session is refused on both `LATE_RELEASED` (before cutoff) and `EXCEPTION` (after cutoff) with `MEAL_LIMIT` or `OVERLAP` and the conflicting restaurant/time; `admit` re-checks under lock if the conflicting booking occurs between `scan` and `admit`.
5. **Walk-in overlap:** A passenger who walks into a session cannot reserve or walk into another overlapping session (even with a different `meal_period` label or in a paid restaurant), and existing `DiningEntryTests` is updated to test both non-overlapping multi-meal walk-ins and overlapping walk-in refusal.
6. **Frontend checks:** Passenger reservation tests verify `"Checked in"` display, disabled cancel/remove/leave controls for checked-in attendees, and `409 ENTRY_ALREADY_RECORDED` race handling; staff entry tests verify `CANNOT_ADMIT_LATE` and `CANNOT_ADMIT` conflict rendering for `MEAL_LIMIT` and `OVERLAP`.
7. `MigrationTests`, `quality.sh`, and `verify.sh --local` pass.
