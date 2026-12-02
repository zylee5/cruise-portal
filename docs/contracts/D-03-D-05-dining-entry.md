# D-03-D-05 — Dining entry: scans, walk-ins, place release, and late admission

**Status:** Approved
**Date:** 2026-11-14
**Sources:** [PRD v1.2 §§5.2, 8.1, 8.2, 8.5, 9.2–9.4, 16.3, 21](../PRD_v1.2.md), [TDD v0.17 §§2, 3.2–3.3, 4.1, 6.3, 7.4](../TDD_v0.17.md),
[Phase 1 plan D-03 to D-05](../IMPLEMENTATION_PLAN_Phase1.md#m3-remaining-dining-functions), [R-01](R-01-restaurants-and-dining-sessions.md), [R-03](R-03-individual-dining-reservation.md), [R-07](R-07-dining-itinerary-and-managed-reservations.md), [D-01-D-02](D-01-D-02-dining-menus.md), [M3 mock](../design/M3-dining-mockup/index.html) and [M3 flows](../design/M3-dining-mockup/flows.html).
**Approval:** On 14 November 2026, the developer told Claude in chat to approve the M3 documents for the developer. That instruction approves this contract, the M3 mock, and its decisions of 12, 13, and 14 November 2026. It authorizes implementation. The product decisions go into PRD §§8.5 and 9.3–9.4.
**Task combination:** This contract is the entry part of the combined task `D-01-D-05`.
**Amendment (approved, 2 December 2026):** [SEC-07](SEC-07-dining-entry-and-reservation-integrity.md) blocks post-check-in cancel/remove/leave (`409 ENTRY_ALREADY_RECORDED` + `V20` trigger + passenger `"Checked in"` display), hard-blocks conflicting `RELEASED` late and exception re-admissions with `reason` and `conflict` on `CANNOT_ADMIT_LATE`/`CANNOT_ADMIT`, and includes all voyage `dining_entry` rows in overlap and duplicate-session checks.

## 1. Scope

D-03-D-05 delivers:

- Fictional cruise-card credentials for Phase 1 passengers, and a simulated scanner in the staff portal (TDD §7.4).
- One Entry page for each dining session, for staff with `dining.attendance.scan` at the restaurant.
- Entry of reserved attendees, walk-ins, late attendees, and exceptions after the late-admission cutoff.
- Manual release of the place of one attendee after the grace period.
- The "Place released at HH:mm" line in passenger reservation views.
- Fixtures that put sessions in each time phase at load time, plus staff accounts, PINs, and card values for manual checks.

D-03-D-05 does not deliver:

- Real card issue, card hardware, or a fallback admission by name. These wait until card issue is in scope (PRD §5.2, Phase 2).
- Exit scans or live occupancy (PRD §9.3).
- Paid walk-ins in use. Phase 1 restaurants are complimentary. The code applies PRD §8.2 item 5 for both price types.
- Messages after a release. No message is sent (decision of 12 November 2026).
- Entry counts on the dashboard (C-01).

## 2. Feature Decisions

### Approved product rules (developer, 12–14 November 2026)

1. **Permission.** `dining.attendance.scan` covers entry, walk-ins, place release, normal late admission, and admission after the cutoff.
2. **Scan window.** Scanning opens 10 minutes before the session start and closes at the session end. After the end, the page shows the entry history only.
3. **One result at a time.** The next scan clears the result. The page never shows or keeps a card value.
4. **Unknown card.** Every scan that finds no passenger on the voyage of the session shows one result: "Card not recognised", "No passenger on this voyage", "Scan the card again". The page does not count failures.
5. **Reserved attendee.** A scan of an attendee with a held place in this session records the entry at once. A reservation alone is not attendance.
6. **Late tag.** A reserved attendee who enters after the grace period (start + 15 minutes) shows "N min late". N is the full minutes from the start. Earlier arrivals have no tag. The tag changes no rule. The entry time is always recorded.
7. **Release.** After the grace period and until the session end, staff release the place of one attendee who has not entered, with a confirmation and no reason field. The other attendees keep their places. Nothing is released automatically.
8. **Held place is capacity.** A late attendee whose place is held enters with no free seat. A released attendee needs a free seat.
9. **Normal late admission.** Between the grace period and the cutoff (start + 30 minutes), a held place enters at once with the late tag. A released attendee enters with "Admit late" when a seat is free.
10. **Exception after the cutoff.** After the cutoff and until the end, a reserved attendee enters only with "Admit as exception". The reason is optional. Each exception makes an audit record. A released place needs a free seat. With no free seat, the exception is not allowed. A held place needs no free seat.
11. **Cutoff for reservations only.** Walk-ins are allowed until the session end while seats are free.
12. **Walk-ins always need a staff click.** In a walk-in-only session, the result reads "Can admit as walk-in", not "No reservation".
13. **Walk-in limits.** A complimentary walk-in counts toward the meal-period limit (PRD §8.2 item 5). A walk-in with another active reserved place for the same meal period and date, at any complimentary restaurant, also a later one, is refused. The result names that reservation.
14. **Passenger view.** After an entry, nothing changes. After a release, the reservation shows "Place released at HH:mm" on the line of that person, to the person and to the manager.
15. **Numbers.** "Entries recorded", then "N of N seats left" over a room bar. The bar shows entries with a reservation, walk-in entries, places still expected, and free seats. A walk-in-only session shows a plain seat meter. Reservation sessions show the late-admission status: before the cutoff "Late admission for reservations until HH:mm", with the minutes left. After it "Late admission closed at HH:mm · Admit as exception".

### Decision 1 — Cruise-card credential (Passenger module)

| Option | Rule |
|---|---|
| **A (selected)** | Table `passenger_cruise_card`: `passenger_id`, `credential_hash bytea UNIQUE`, `issued_at`, `revoked_at`. One active card for each passenger. The hash is HMAC-SHA-256 with the existing passenger lookup key and the domain prefix `cruise-card:`. The database stores no card value. |
| B | Store card values in clear text. This breaks TDD §6.3. |

- A Phase 1 card value is `CC-` and 16 Crockford base-32 characters. Only the fixture loader issues them.
- The scan request accepts 1–128 printable ASCII characters. Other input gets the "Card not recognised" result, not a validation error.
- `PassengerAccess` adds `Optional<CardHolder> findByCard(String credential, UUID voyageId)`. `CardHolder = { passengerId, givenName, surname, minor, participationActive }`. A card of another voyage returns empty.
- Neither logs, audit events, nor responses contain the card value. The value never goes in a URL.

### Decision 2 — Entry record

- Table `dining_entry`: `id`, `session_id`, `passenger_id`, `attendee_id` (nullable, the reservation attendee), `admission` (`ON_TIME`, `LATE`, `WALK_IN`, `EXCEPTION`), `late_minutes` (nullable), `place_was_released` boolean, `exception_reason` (nullable, 0–200 code points), `counts_for_meal_limit` boolean, `recorded_by` (staff account), `recorded_at`. Unique `(session_id, passenger_id)`. Immutable.
- Allocated seats = active attendee places + entries with no attendee. Do not store a counter (TDD §3.2). An entered attendee is not counted again.
- `counts_for_meal_limit` is true for a walk-in at a complimentary restaurant.

### Decision 3 — Release state

- Attendee status adds `RELEASED`, with `released_at` and `released_by` (staff account). The reservation status does not change, also when no active attendee stays.
- A late admission or exception of a released attendee sets the status back to `ACTIVE` in the same transaction, and adds history. The passenger line then has no "Place released" text.
- `dining_reservation_history` adds a nullable `actor_staff_account_id`. Actions `PLACE_RELEASE` and `RELEASED_PLACE_ADMIT` write a snapshot.
- R-07 views include released attendees with `status` and `releasedAt`. The itinerary of a released attendee still shows the reservation.
- R-03 and R-04 reservation checks count a complimentary walk-in entry toward the meal-period limit, with the error `MEAL_PERIOD_LIMIT`.

### Decision 4 — Scan decisions

A scan never trusts a passenger ID from the client. When the result needs a staff click, the server stores a short-lived decision and returns its `scanId`.

- Table `dining_entry_scan`: `id`, `session_id`, `passenger_id`, `kind` (`WALK_IN`, `LATE_RELEASED`, `EXCEPTION`), `staff_account_id`, `created_at`, `used_at`. A `scanId` is valid for 2 minutes, for the same staff account, one time.
- The admit route checks every rule again under the session lock. When the state changed, it returns the new result and records nothing.
- A cleanup deletes scan rows older than one day.

### Decision 5 — Scan results

The scan route evaluates in this order:

1. Session ended or not yet open: `SCAN_CLOSED` or `SCAN_NOT_OPEN { opensAt }`.
2. No card holder on the voyage: `CARD_NOT_RECOGNISED`.
3. Card holder with inactive participation: `CARD_NOT_VALID { name }`.
4. An entry exists: `ALREADY_RECORDED { name, recordedAt, recordedByName }`.
5. Active place in this session:
   - At or before the cutoff: record the entry. `ADMITTED { name, admission, lateMinutes, reservation }`.
   - After the cutoff: `CAN_ADMIT_EXCEPTION { scanId, placeHeld: true, seatsLeft }`.
6. Released place in this session:
   - At or before the cutoff, seat free: `CAN_ADMIT_LATE { scanId, releasedAt, seatsLeft }`. No seat: `CANNOT_ADMIT_LATE { releasedAt }`.
   - After the cutoff, seat free: `CAN_ADMIT_EXCEPTION { scanId, placeHeld: false, releasedAt, seatsLeft }`. No seat: `CANNOT_ADMIT { reason: NO_SEATS, releasedAt }`.
7. Walk-in checks, in order: `RESERVATION_ONLY`, `MEAL_LIMIT { conflict }`, `OVERLAP { conflict }` (an active reserved place in an overlapping session at any restaurant, PRD §8.2 item 1), `NO_SEATS`. A failed check gives `CANNOT_ADMIT_WALK_IN { reason, conflict }`. Otherwise `CAN_ADMIT_WALK_IN { scanId, seatsLeft, mealLimitApplies }`.

Each result is one JSON object with `result` (the code above) and, when a passenger is known, `person: { givenName, surname, minor }`. The other fields:

| `result` | Fields |
|---|---|
| `ADMITTED` | `admission`, `lateMinutes`, `placeWasReleased`, `mealLimitApplies`, `reservation` (null for a walk-in), `seatsLeft`, `recordedAt` |
| `ALREADY_RECORDED` | `recordedAt`, `recordedByName` |
| `CAN_ADMIT_WALK_IN` | `scanId`, `seatsLeft`, `mealLimitApplies` |
| `CANNOT_ADMIT_WALK_IN` | `reason`, `conflict` (null unless `MEAL_LIMIT` or `OVERLAP`) |
| `CAN_ADMIT_LATE` | `scanId`, `releasedAt`, `seatsLeft`, `reservation` |
| `CANNOT_ADMIT_LATE` | `releasedAt`, `reservation` |
| `CAN_ADMIT_EXCEPTION` | `scanId`, `placeHeld`, `releasedAt` (null when held), `seatsLeft`, `reservation` |
| `CANNOT_ADMIT` | `reason: NO_SEATS`, `releasedAt`, `reservation` |
| `SCAN_NOT_OPEN` | `opensAt` |
| `CARD_NOT_VALID`, `CARD_NOT_RECOGNISED`, `SCAN_CLOSED` | none |

- `conflict = { restaurantName, sessionDate, localStart, localEnd, kind: RESERVATION or ENTRY }`.
- `reservation = { manager: { givenName, surname }, size, arrivedCount, people: [{ givenName, surname, minor, state: ARRIVED, NOT_ARRIVED, or RELEASED }] }`. `size` counts active and released attendees.
- `mealLimitApplies` is true when the walk-in counts toward the meal-period limit (a complimentary restaurant).
- All time fields (`recordedAt`, `releasedAt`, `opensAt`) are ISO-8601 instants. The client shows them in the session time zone.

### Decision 6 — Times

Grace period 15 minutes and late-admission cutoff 30 minutes after the start (PRD §8.1). Scan opening 10 minutes before the start. The server uses its own clock and the session time zone. The client clock is only for display.

### Decision 7 — Fixtures and demo credentials

The developer asked for fixtures and credentials that cover every scenario, for manual checks (14 November 2026). This is the developer authorization for generated local demo credentials.

- `tests/local/load-m3-data.sh` runs after the existing loaders. It:
  1. Adds the fictional booking groups of the mock on the active voyage: Iris, Joel, and Kai Sample (Kai a minor), and Lena, Mara, Nils, Omar, and Paz Example, plus more fictional passengers as each scenario needs them.
  2. Issues one card to every passenger on the active voyage, and generates PINs for the new passengers.
  3. Creates fictional staff accounts with generated passwords and no password change required: "Sam Lee" (reservations, attendance, menus at all demo restaurants, no session management), a menu-only account, a door account with attendance at one restaurant only, and an account with session management only.
  4. Creates today's scenario sessions at fictional demo restaurants, relative to the load time, so that each phase is ready at once: before the start, in the grace period, between grace and cutoff (one place already released), after the cutoff (seats free), after the cutoff and full, walk-in only, reservation only, and a session that ends soon. It adds the reservations, entries, and conflicts (meal limit and overlap) that each scenario needs.
  5. Writes all generated values to the ignored file `.local/dining-scenarios.md` with mode `600`, and prints its path. The file states the load time and run code once. It has one staff table and one passenger table (booking reference and PIN). The passenger table shows a card only when no entry check scans it. Otherwise, it names the sessions that scan it. Then it has one section per session: the letter, restaurant name, phase, and session ID, and a table of the checks at that session. Each check gives the passenger name, the card, the case, and the expected result. A session section holds a card only when that session scans it. Amended by D-05.2, developer-approved on 24 November 2026: the file name and the per-session layout. Before D-05.2, the file was `.local/m3-demo-credentials.md`.
- The loader refuses to run when a scenario session has not ended. It refuses when a scenario session would cross midnight. It stores only hashes of passwords, PINs, and cards.
- The loader is local only. It never runs at startup or through production migrations.

## 3. Interfaces and Data

### HTTP interfaces — staff

All paths use `/api/v1/staff`. Every route needs `dining.attendance.scan` at the restaurant of the session. Writes need CSRF. Every route renews the staff session.

| Method and path | Request / result |
|---|---|
| `GET /dining/sessions/{sid}/entry` | `EntryPage` below. |
| `POST /dining/sessions/{sid}/entry/scan` | `{ credential }` in the JSON body. `200` with a Decision 5 result. |
| `POST /dining/sessions/{sid}/entry/admit` | `{ scanId, reason }`. `reason` only for an exception. `200` with an `ADMITTED` result or a new Decision 5 result. |
| `POST /dining/sessions/{sid}/entry/release` | `{ mutationId, attendeeId }`. `200 { name, releasedAt }`. Receipt pattern of R-01. |

`EntryPage = { session: { id, restaurantId, restaurantName, priceType, sessionDate, mealPeriod, localStart, localEnd, timezone, startsAt, endsAt, admissionType, seats }, serverNow, scanOpensAt, graceEndsAt, lateCutoffAt, state: NOT_OPEN, OPEN, or CLOSED, counts: { entries, reservationEntries, walkInEntries, expected, released, seatsLeft }, notArrived: [{ attendeeId, person, reservation }], arrived: [{ person, recordedAt, admission, lateMinutes, reason }], released: [{ attendeeId, person, reservation, releasedAt, releasedByName }] }`. `person` and `reservation` use the Decision 5 shapes. Times are ISO-8601 instants. `reservationEntries` counts entries with an attendee. `walkInEntries` counts entries with no attendee.

- `expected` is the number of active places with no entry.
- Lists are sorted: not arrived by manager name, then name. Arrived by newest entry. Released by newest release.

New errors: `404 SESSION_NOT_FOUND`, `404 ATTENDEE_NOT_FOUND`, `409 SCAN_EXPIRED` (unknown, used, expired, or other staff `scanId`), `409 RELEASE_NOT_OPEN` (before the grace period ends), `409 SCAN_CLOSED`, `409 ATTENDEE_NOT_RELEASABLE` (entered, released, or removed). Keep `400 INVALID_REQUEST`, `403 ACCESS_DENIED`, and `409 REQUEST_ID_REUSED`.

### HTTP interfaces — passenger

R-03, R-04, R-06, and R-07 attendee items add `status` (`ACTIVE` or `RELEASED`) and `releasedAt` (ship-local `HH:mm`, or null). A released attendee stays in the `attendees` list of the reservation. No route is new.

### Audit

New actions with target `DINING_SESSION`: `DINING_ENTRY` (each recorded entry, with the admission as reason code), `DINING_PLACE_RELEASE`, `DINING_ENTRY_EXCEPTION`. The exception reason text stays in `dining_entry`, not in the audit event. A refused scan makes no audit event.

### Frontend

- The [M3 mock](../design/M3-dining-mockup/index.html) is the visual reference. Where it differs from this contract, this contract applies.
- A scanner abstraction in the staff app: `Scanner` with `onScan(credential)`. Phase 1 has one adapter, the simulated scanner: a password-type field with `autocomplete="off"` and a Scan button. The field clears after each scan.
- The page shows the ship clock from `serverNow`, and reloads the page data every 15 seconds and after each action.
- Tabs: Not arrived, Arrived, Released. A walk-in-only session shows Arrived only. Before the grace period, the Not arrived tab shows "Release opens at HH:mm" and no Release buttons.
- At 390 px the sidebar becomes the R-01 drawer, the numbers become one row, and the list rows become cards.
- The sessions list shows "Entry" for a session that has not ended, and "Entry history" for an ended session.

## 4. Failure and Consistency Rules

- Each entry, walk-in, late admission, exception, and release locks the dining-session row (TDD §4.1). It reads allocated seats again under the lock, and saves the entry, attendee state, history, and audit in one transaction.
- The unique `(session_id, passenger_id)` index stops a second entry. A concurrent duplicate gets `ALREADY_RECORDED`.
- Two concurrent walk-ins for the last seat: one succeeds, and the other gets `CANNOT_ADMIT_WALK_IN { reason: NO_SEATS }`. A reservation and a walk-in for the last seat follow the same rule.
- A release retry with the same mutation ID returns the first result.
- A refused scan writes nothing.

## 5. Acceptance Checks

1. A scan of a reserved attendee records one entry. A second scan gives `ALREADY_RECORDED` and no second row.
2. Scans before the window or after the end are refused. After the end the page shows the history only.
3. An unknown card, a card of another voyage, and malformed input all give `CARD_NOT_RECOGNISED`. An inactive passenger gives `CARD_NOT_VALID`.
4. Walk-ins: refused in reservation-only sessions, for the meal-period limit (also a later reservation), for an overlapping reserved place, and with no seat. Allowed after the cutoff while seats are free. A complimentary walk-in then blocks a passenger reservation for the same meal period and date.
5. Release is refused before start + 15 minutes, works one attendee at a time, raises seats left by one, and shows "Place released at HH:mm" to the attendee and the manager. Nothing releases automatically.
6. Late admission: a held place enters with the late tag. A released place needs a free seat. After the cutoff only an exception admits, with an optional reason and an audit event.
7. Concurrent last-seat requests never exceed the seats.
8. Staff without `dining.attendance.scan` at the restaurant get `403 ACCESS_DENIED` and see no Entry link. Card values are not in logs, URLs, or responses.
9. The fixture loader creates every scenario in Decision 7, and each card in the credential file gives the expected result.
10. Existing reservation, itinerary, and module-boundary tests still pass.
