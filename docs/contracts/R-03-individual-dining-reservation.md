# R-03 — Create an individual dining reservation

**Status:** Approved
**Date:** 2026-11-10
**Sources:** [PRD v1.2 §§7.3, 8.1–8.3, 9.2, 9.4, 13.5](../PRD_v1.2.md), [TDD v0.17 §§2.3, 3.2–3.3, 4.1, 5](../TDD_v0.17.md), [Phase 1 plan R-03](../IMPLEMENTATION_PLAN_Phase1.md#r-03--create-an-individual-dining-reservation), [R-01 contract](R-01-restaurants-and-dining-sessions.md), [R-02 contract](R-02-passenger-dining-sessions.md), [passenger dining mock](../design/R-02-R-07-dining-mockup/index.html) frames 1.1–1.5, 2.1, 2.2, 2.4–2.6.
**Approval:** The developer told Claude in chat on 10 November 2026 to approve the necessary documents for R-02 to R-07 on the developer's behalf. Claude approved this contract on 10 November 2026 under that instruction. Task completion approval stays separate.

## 1. Scope

R-03 delivers:

- The reservation data model that R-04 to R-07 extend: reservation header, attendees, and state history.
- One passenger write route: an eligible adult reserves one place for themselves in a complimentary dining session.
- One passenger read route for one reservation.
- R-02 list fields for the passenger's own reservations and own dining-limit conflicts.
- The staff session rules that R-01 assigned to R-03 (seat decrease, time change, deletion).
- Frontend: the Reserve sheet with the passenger only, the result sheet, the errors, the "My reservation" button, the minor view, and a read-only reservation page.

R-03 does not deliver:

- Other attendees (R-04), transfer (R-05), changes and cancellation (R-06), My plans (R-07).
- Paid dining. Phase 1 restaurants are complimentary (R-01).
- Notifications (N-01).

## 2. Feature Decisions

### Decision 1 — Who can reserve

- The actor is the signed-in passenger. The server never takes the actor from the request.
- The actor must be an adult: 18 years old or older on the voyage start date (PRD §8.2).
- The actor must be eligible: participation active and voyage `ACTIVE`. The location has no effect (PRD §8.2).
- In R-03, `attendeeIds` must hold exactly the actor's ID. Other values return `400 INVALID_REQUEST` with field `attendeeIds`. R-04 removes this limit.
- A minor gets `403 ADULT_REQUIRED`.

### Decision 2 — Session rules at reservation time

All rules use the R-02 `availability` calculation at the server time of the write:

- `availability` must be `OPEN` or `FULL`. `FULL` then fails the capacity check.
- `NOT_YET_OPEN`, `CLOSED`, and `WALK_IN_ONLY` return `409 BOOKING_NOT_OPEN`. A session that has started is `CLOSED`.
- The session must belong to the actor's voyage. Otherwise the route returns `404 SESSION_NOT_FOUND`.

### Decision 3 — Dining limits (PRD §8.2)

The server checks each requested attendee. These limits count only active places of the attendee. They do not count a manager who is not an attendee.

| Reason code | Rule |
|---|---|
| `ALREADY_IN_SESSION` | The attendee has an active place in this session, in any reservation. |
| `OVERLAP` | The attendee has an active place in another dining session whose `[startsAt, endsAt)` overlaps this session. All restaurants count. |
| `MEAL_LIMIT` | This restaurant is complimentary, and the attendee has an active place at a complimentary restaurant with the same meal period on the same session date. |

- The first matching reason in table order applies to each attendee.
- One failure rejects the complete request: `409 DINING_LIMIT` with one entry for each failing attendee (§3).
- Paid restaurants do not count toward `MEAL_LIMIT`. Phase 1 has none.

### Decision 4 — Capacity

- Seats left uses the R-02 calculation: seats − active attendee places − admitted walk-ins.
- The request needs one free seat for each attendee. Otherwise `409 NOT_ENOUGH_SEATS` with the current `seatsLeft`.

### Decision 5 — Reservation states

- Reservation status: `ACTIVE` or `CANCELLED`. No staff-managed state exists (PRD §8.4).
- Attendee status: `ACTIVE`, `REMOVED`, or `CANCELLED`. R-06 sets `REMOVED` when a person leaves or is removed. R-06 sets `CANCELLED` on the active attendees when the reservation is cancelled. Only `ACTIVE` holds a place.
- A new reservation is `ACTIVE`. The actor is the original creator and the manager. The creator never changes.
- A reservation is not admission (TDD §4.1). D-03 records entry.

### Decision 6 — Deadlines shown to the passenger (PRD §8.3)

- `addUntilLocal` = the effective booking closing time. R-04 and R-06 use it for adding attendees.
- `changeUntilLocal` = the scheduled session start. R-05 and R-06 use it for removal, leaving, transfer, and cancellation.
- A later change to the booking closing time changes `addUntilLocal` only. The values are calculated at read time. They are not stored.

### Decision 7 — Who can read a reservation

- The manager and each active attendee can read the reservation.
- All other passengers get `404 RESERVATION_NOT_FOUND`. The response does not show whether the reservation exists.
- A cancelled reservation stays readable to its manager and to the attendees that were active at cancellation. R-06 and R-07 use this.

### Decision 8 — Staff session rules (R-01 handover)

- "Active places" means active attendees of active reservations in the session.
- Seats cannot decrease below the active places: `409 SEATS_BELOW_RESERVED` with field `seats`.
- Date, meal period, and times cannot change while the session has active places: `409 SESSION_HAS_RESERVATIONS`.
- A session that ever had a reservation cannot be deleted: `409 SESSION_HAS_RESERVATIONS`.
- The staff `Session` view adds `hadReservations` (boolean) and `activePlaces` (integer).
- The staff session form shows the R-01 note: "This session has had reservations, so it cannot be deleted." The delete section shows no button then. The date, meal period, and time fields are locked while active places exist, with the text "Passengers have reserved places, so the time cannot change."

### Decision 9 — Retry

- The write needs a `mutationId` UUID (plan R-03 decision, 8 November 2026). The server saves a receipt for each passenger and `mutationId`.
- A repeat with the same input returns the saved result. A repeat with different input returns `409 REQUEST_ID_REUSED`.
- A failed request saves no receipt.

## 3. Interfaces and Data

### Persistence (migration `V10`)

Final names are implementation choices within these rules.

- `dining_reservation`: `id`, `session_id` (FK `dining_session`, `ON DELETE NO ACTION`), `created_by` (FK `passenger_passenger`), `manager_id` (FK `passenger_passenger`, not null), `status` (`ACTIVE`, `CANCELLED`), `revision bigint`, `created_at`, `updated_at`, `cancelled_at` (null unless cancelled).
- `dining_reservation_attendee`: `id`, `reservation_id` (FK), `session_id` (copy of the header value, for the unique index), `passenger_id` (FK `passenger_passenger`), `status` (`ACTIVE`, `REMOVED`, `CANCELLED`), `added_at`, `added_order bigint` (from a sequence, for "earliest added" in R-06), `removed_at`.
  - Unique partial index `(session_id, passenger_id) WHERE status = 'ACTIVE'`. This is the race-safe guard for TDD §3.2.
  - A check or trigger keeps `session_id` equal to the header session.
- `dining_reservation_history`: immutable (trigger like R-01). `reservation_id`, `revision`, `action` (`CREATE` in R-03), `actor_passenger_id` (nullable for later system actions), `snapshot jsonb` (header and all attendees), `changed_at`.
- `dining_passenger_receipt`: `(passenger_id, mutation_id)` primary key, `operation`, `payload_digest`, `result_status`, `result_body jsonb`, `created_at`.
- Do not store a seat counter (TDD §3.2).

### Module interfaces

- Passenger adds a public eligibility read for a list of passenger IDs: `{passengerId, bookingGroupId, voyageId, givenName, surname, adult, eligible}`. `adult` uses the voyage start date. `eligible` = participation active and voyage `ACTIVE`. Dining uses it for the actor and each attendee.
- Dining keeps all reservation rules and tables.

### HTTP interfaces

All paths use `/api/v1/passenger`. Writes need CSRF. Every route renews the passenger session (F-09).

| Method and path | Request / result |
|---|---|
| `POST /dining/reservations` | `{ mutationId, sessionId, attendeeIds }`. `201` with `Reservation`. |
| `GET /dining/reservations/{reservationId}` | `200` with `Reservation` (Decision 7). |
| `GET /dining/sessions` | R-02 response with the additions below. |

`Reservation`:

```json
{
  "id": "uuid", "status": "ACTIVE", "revision": 0,
  "session": { "...": "the R-02 session item" },
  "createdBy": { "passengerId": "uuid", "givenName": "Ada", "surname": "Fictional" },
  "manager": { "passengerId": "uuid", "givenName": "Ada", "surname": "Fictional" },
  "attendees": [{ "passengerId": "uuid", "givenName": "Ada", "surname": "Fictional", "minor": false }],
  "viewer": { "passengerId": "uuid", "manager": true, "attendee": true },
  "addUntilLocal": "2026-11-08T17:30", "changeUntilLocal": "2026-11-08T18:00"
}
```

- `attendees` holds active attendees only, in `added_order`. The manager is not in the list unless the manager attends.
- `session.availability` and `seatsLeft` are current values.

R-02 list additions:

- Top level: `viewer: { passengerId, adult, eligible }`.
- Each item: `mine` — null, or `{ reservationId, manager, attending, attendeeNames, managerGivenName }` for the viewer's active reservation in the session. `manager` and `attending` are booleans for the viewer. `attendeeNames` holds the given names of active attendees other than the viewer, in `added_order`. `managerGivenName` is the given name of the current manager. When the viewer attends one reservation and manages another in the same session, `mine` refers to the reservation that the viewer attends.
- Each item: `ownConflict` — null, or `{ reason, restaurantName, mealPeriod, localStart, sessionDate }` from Decision 3 for the viewer as an attendee. `ALREADY_IN_SESSION` is not reported here, because `mine` shows it.

Errors (new):

| Status and code | When | Extra body fields |
|---|---|---|
| `403 ADULT_REQUIRED` | The actor is a minor. | — |
| `404 SESSION_NOT_FOUND` | Unknown session, or another voyage. | — |
| `404 RESERVATION_NOT_FOUND` | Decision 7. | — |
| `409 BOOKING_NOT_OPEN` | Decision 2. | `availability`, `bookingOpensLocal`, `bookingClosesLocal` |
| `409 NOT_ENOUGH_SEATS` | Decision 4. | `seatsLeft` |
| `409 DINING_LIMIT` | Decision 3. | `attendees: [{ passengerId, reason, conflict: { restaurantName, mealPeriod, localStart, sessionDate } }]` |
| `409 ATTENDEE_NOT_ELIGIBLE` | An attendee is not eligible or not in the actor's group (R-04). | `attendees: [{ passengerId, reason }]` |
| `409 REQUEST_ID_REUSED` | Decision 9. | — |

Keep `400 INVALID_REQUEST` with `fields`, `401`, and `403 CSRF_INVALID`.

### Frontend

- Session rows (mock 1.1–1.5): `OPEN` shows "Reserve" for an eligible adult. A row with `mine` shows "My reservation" (secondary). "My reservation" replaces Reserve, Full, and Booking closed.
- Amendment UI-04 (developer decision, approved in chat on 26 November 2026): a session row shows no line for `mine` and no line for `ownConflict`. The "My reservation" button shows that the passenger has a place. The reservation page shows the people and the manager. My plans shows the passenger's own places. The earlier row lines were "You have a seat.", "You, Faye and Gus have seats.", "You manage seats for Faye and Gus.", "You have a seat. Ada manages it.", and "You already have a <meal> reservation today, at HH:mm.".
- With an `ownConflict`, Reserve stays, because R-04 lets the passenger reserve for other people. The sheet shows the passenger's row as unavailable with the reason: "You have a <meal> reservation today, at HH:mm." (or "on <date>" for another date). An overlap shows "You have a reservation at HH:mm, <restaurant>.".
- Minor view (mock 1.4): no Reserve button. The page shows "An adult in your booking group can reserve for you." above the list.
- Reserve sheet (mock 2.1): title "Reserve <meal>", the restaurant and date line, "Who is coming?", the passenger row checked, the seat and "N left" total, "Complimentary", the button "Reserve 1 seat", and "Close". One tap sends one request with a new `mutationId`. A retry after a network failure reuses the same `mutationId`.
- Result (mock 2.2): "You have a seat", the facts list (When, Seats), "See in My plans" (R-07 adds it), and "Done". The result comes from the response. R-06 adds the deadline lines, together with the actions that they describe.
- Errors (mock 2.4–2.6): "Nothing was reserved." with the reason. `NOT_ENOUGH_SEATS` updates the count. `BOOKING_NOT_OPEN` and `ATTENDEE_NOT_ELIGIBLE` hide the picker and show "Back to dining", which reloads the list.
- Reservation page `#/reservations/<id>` (mock 3.3 without actions and deadline lines): title, restaurant and time, status pill, people list (manager first, marked "Manager"), and "Created by …". The back button returns to the previous page.
- Amendment UI-05 (developer decision, approved in chat on 30 November 2026): on the reservation page, the restaurant is the title. The line below it shows the meal, the date, and the local times, for example "Dinner · Mon 30 Nov, 19:30–21:30". This order agrees with the My plans items (R-07 Decision 1). The earlier title was the meal, and the line below it started with the restaurant. The Reserve sheet does not change.

## 4. Failure and Consistency Rules

Write order in one transaction (TDD §4.1):

1. Read the actor from the session. Read eligibility through the Passenger API.
2. Take transaction-level advisory locks for each attendee passenger ID, in ascending order. Every later write that changes a passenger's active places takes the same locks in the same order. This makes the cross-session dining limits race-safe.
3. Lock the session row (`FOR UPDATE`). Read the session and the active places under the lock.
4. Check Decisions 2, 3, and 4.
5. Insert the header, the attendees, the history row, and the receipt. Commit all or none.

- The unique partial index is the final guard against duplicate places. Map its violation to `409 DINING_LIMIT` with `ALREADY_IN_SESSION`.
- Staff session changes and deletes (Decision 8) count active places under the session lock.
- Passenger writes add no central audit event. The reservation history is the domain record (TDD §2.1).

## 5. Acceptance Checks

1. An eligible adult reserves one seat in an open session. The response and a later read show the reservation, the creator, the manager, and one attendee. Seats left decreases by 1.
2. A minor gets `403 ADULT_REQUIRED`. An unknown or other-voyage session gets `404`.
3. Not-yet-open, closed, walk-in-only, and started sessions return `409 BOOKING_NOT_OPEN`.
4. A second place in the same session returns `DINING_LIMIT` with `ALREADY_IN_SESSION`. An overlapping session at another restaurant returns `OVERLAP`. A second complimentary dinner on the same date returns `MEAL_LIMIT`. Back-to-back sessions pass.
5. Two concurrent requests for the last seat: one commits, one returns `NOT_ENOUGH_SEATS`. Two concurrent requests for the same passenger in two overlapping sessions: one commits, one returns `DINING_LIMIT`.
6. A failure leaves no header, attendee, history, or receipt row.
7. A repeat with the same `mutationId` returns the same reservation and adds nothing. Different input returns `REQUEST_ID_REUSED`.
8. Another passenger in the group who is not an attendee gets `404` for the read.
9. The R-02 list shows `mine` and `ownConflict` for the viewer.
10. Staff: seats below active places, a time change with active places, and deletion after a reservation return the Decision 8 errors. The staff form shows the notes.
11. Browser: reserve one seat, see the result, see "My reservation", and open the reservation page. A minor sees no Reserve button.
