# ARC-03-ARC-04 — Reservation services, repositories and set-based reads

**Status** — Approved

## Summary

**ARC-03 (Claude Code).** Dining reservation writes, reads and SQL are now in `dining.reservation`: `ReservationCommands`, `ReservationViews` and `ReservationRepository`. `ReservationViews` also implements `DiningPlans` and serves the staff session reservation list. HTTP behavior does not change. Each write rolls back to its own savepoint through one helper, `DiningSavepoint` (assessment G1 and G2).

**ARC-04 (Claude Code).** The first counts showed fan-out, so ARC-04 changed the code. The passenger dining window and the reservation read now use a fixed number of queries.

| Read | Before (1 → 30 sessions, or 1 → 4 attendees) | After |
|---|---|---|
| `GET /dining/sessions` statements | 8 → 182 | 6 → 6 |
| `GET /dining/sessions` passenger lookups | 2 → 31 | 2 → 2 |
| `GET /dining/reservations/{id}` statements | 13 → 19 | 10 → 10 |
| Itinerary and managed reservations | 2 → 2 | 2 → 2 (no fan-out, no change) |

## Changes made

- [reservation/](../../backend/src/main/java/com/cruiseportal/dining/reservation/): new services and repository. They replace `DiningReservations` and `DiningReservationQueries`. Limit checks for one passenger and many sessions, or many passengers and one session, read all places in one query.
- [DiningLocks.java](../../backend/src/main/java/com/cruiseportal/dining/DiningLocks.java), [DiningSavepoint.java](../../backend/src/main/java/com/cruiseportal/dining/DiningSavepoint.java): new module-shared passenger lock and savepoint helper. The helper rejects a call without a request transaction.
- [DiningStore.java](../../backend/src/main/java/com/cruiseportal/dining/DiningStore.java): the window query counts active places in the same statement. One SQL expression defines active places for both reads.
- `DiningSession`, `DiningProblem`, `DiningRequest`, `DiningStore`: public types and members that the `reservation` package uses (assessment §8.2 rule 3).
- `PassengerDiningApi`, `DiningApi`, `DiningEntry`: call the new classes.

## Automated verification

28 November 2026:

- `bash tests/ci/verify.sh --local`: passed. Backend 286 tests, 0 failures. Frontend 80 and 164 component tests passed.
- `bash tests/ci/quality.sh`: passed.
- New tests:
  - [PassengerDiningReadQueryTests](../../backend/src/test/java/com/cruiseportal/dining/PassengerDiningReadQueryTests.java): counts SQL statements and passenger lookups for the window, the reservation read, the itinerary and the managed list. The counts for 1 session and 1 attendee equal the counts for 30 sessions and 4 attendees.
  - [DiningReservationConcurrencyTests](../../backend/src/test/java/com/cruiseportal/dining/DiningReservationConcurrencyTests.java) `anInsertRejectedAfterTheFirstWriteRollsBackToTheSavepointAndTheRequestStillCommits`: an attendee insert fails after the header insert (create) and after a first attendee insert (add). No header, attendee, history or receipt row remains, and the request transaction commits.
- Response equality: a temporary version of the count test wrote normalized JSON (generated IDs replaced in order) for a 31-session window, two reservation reads, the itinerary and the managed list. The 64 KB output was byte-equal before and after the change. The temporary output was then removed.
- Existing reservation, entry, menu and concurrency tests pass with only constructor changes.

## Manual verification

After the backend rebuild in the local stack, `https://localhost:5174/api/v1/health` and `https://localhost:5173/api/v1/passenger/auth/csrf` return `200`.

## Issues / review notes

- Deviation from the assessment §8.2 target tree: `ReservationViews` implements `DiningPlans`, and there is no separate `DiningPlansService`. The itinerary, managed and staff reads share one snapshot query.
- Tests stay in the `dining` package. A test factory, [ReservationServices](../../backend/src/test/java/com/cruiseportal/dining/reservation/ReservationServices.java), builds the services, so the production constructors stay package-private.
- The counts exclude SQL inside `PassengerAccess.eligibility`. Its per-person queries (assessment F5) belong to the passenger module and ARC-07.
- Other dining writes keep their own savepoint templates until their ARC tasks.
