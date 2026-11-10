# R-01 — Restaurants and dining sessions

**Status:** Approved
**Date:** 2026-11-08
**Sources:** [PRD v1.2 §§3.1, 8.1–8.3, 9.1–9.2, 13.5, 16.3, 16.6](../PRD_v1.2.md), [TDD v0.17 §§2, 3.2–3.3, 5, 6.2](../TDD_v0.17.md),
[Phase 1 plan R-01](../IMPLEMENTATION_PLAN_Phase1.md#r-01--manage-a-restaurant-and-its-dining-sessions), [F-04 contract](F-04-fictional-data.md), [F-08 contract](F-08-venue-scoped-access.md).
**Approval:** The developer approved the product decisions in chat on 8 November 2026. The PRD records them. The developer approved the recommended option for Decisions 1–8 in chat on 8 November 2026. This approval authorizes implementation. Task completion approval remains separate.
**Amendment 1 (approved, 9 November 2026):** Decision 9, the UI decisions in §3, and the admission and seats names come from the developer's review of the [R-01 mock](../design/R-01-dining-mockup/index.html). The developer approved them in chat on 9 November 2026.
**Amendment 2 (approved, 9 November 2026):** The developer updated the R-01 mock and told Claude in chat to update the documents from it. That instruction approves the "Proposed contract changes" in the mock. §3 Frontend and acceptance check 4 record them. The delete rule for a session with reservations is recorded for R-03 only. Later developer decisions in chat on 9 November 2026 are also part of Amendment 2: the price-only restaurant header, the seats and booking boxes that close when their checkbox is selected, the "Default: <value>" text on the label line, the text "Uses the restaurant defaults.", and the booking time lists in 15-minute steps. §3 Frontend records them.
**Amendment 3 (approved, 9 November 2026):** The developer approved a pre-voyage booking note in the session form in chat on 9 November 2026. §3 Frontend records it. The booking-time rules do not change.
**Amendment 4 (approved, 9 November 2026):** The developer approved a completed demo voyage with past dining sessions in chat on 9 November 2026. §3 Fixtures records it.
**Amendment 5 (approved, 9 November 2026):** The developer approved start and end time lists in 15-minute steps, and booking-time errors that show at once, in chat on 9 November 2026. §3 Frontend records them.
**Mock approval (Decision 8):** The developer approved the [R-01 mock](../design/R-01-dining-mockup/index.html) in chat on 9 November 2026. The mock is the visual reference for the R-01 frontend. Where the mock and this contract are different, this contract applies.

## 1. Scope

R-01 delivers:

- Restaurant management: create a restaurant and change its name, price type, default admission type, and default seats.
- Dining session management for one voyage: create, change, and delete sessions.
- Fixture changes for the M2 demonstration: relative voyage dates, two more passengers, and dining sessions.
- Staff screens for restaurants and sessions.

R-01 does not deliver:

- Reservations, walk-ins, or attendance. R-03 and later tasks add them.
- Paid restaurants in use. The data model stores the price type. Only `COMPLIMENTARY` is accepted until the payment tasks.
- Time changes, cancellation, or deletion of a session with active reserved places. These need notifications (PRD §13.5) and wait for N-01 and a later task.
- Restaurant deletion. Restaurants are permanent ship resources (PRD §3.1).
- Menus (D-01, D-02).
- Ship-local timezone changes (N-07).

### Pre-implementation baseline (8 November 2026)

- The `restaurant` table has `id` and a unique `name` only (V7). The staff loader adds two fictional restaurants.
- `GET /api/v1/staff/dining/restaurants` returns `{id, name}` and needs `staff.assignments.manage`.
- `StaffAccess.requireVenuePermission` exists (F-08 Decision 8). `dining.sessions.manage` exists in the restaurant permission set.
- `VoyageDirectory` has no voyage list. The fictional voyage dates are fixed. The active voyage ended on 7 November 2026.

## 2. Feature Decisions

### Approved product rules (PRD, 8 November 2026)

- Each restaurant is complimentary or paid. Each restaurant has a default access type. A session can replace the access type (PRD §§9.1–9.2).
- Each session has one meal period: breakfast, lunch, or dinner. A restaurant can have more than one session for the same meal period on the same date (PRD §9.1).
- Staff cannot change the time of a session or delete it after it has active reserved places (PRD §13.5).

### Approved feature rules (chat, 8 November 2026)

| Rule | Selected value |
|---|---|
| Overlap | Sessions in one restaurant must not overlap. Intervals are half-open `[start, end)`. A session can start at the end time of another session. All sessions count, because dining sessions have no cancelled state. A PostgreSQL exclusion constraint enforces the rule. |
| Time storage | Store the ship-local date, the local start and end times, and the IANA timezone of the session. Copy the timezone from the voyage at creation. The server also stores the absolute start and end. |
| Midnight | A session cannot cross midnight. The local end must be after the local start on the same date. |
| Voyage dates | The session date must be on or between the voyage start date and end date. |
| Voyage status | Staff can create, change, and delete sessions only for `PLANNED` and `ACTIVE` voyages. Sessions of a `COMPLETED` voyage are read-only. |
| Restaurant permission | New administrative permission `dining.restaurants.manage`. It controls restaurant creation and change. |
| Session permission | The existing venue permission `dining.sessions.manage` at that restaurant controls session reads and writes. |
| Booking-time override | Optional per session. The opening time must not be earlier than the default opening time. The rule is open < close ≤ start. |
| Changes with active places | Seats can increase. Seats can decrease only to the number of active reserved places or more. Booking times can change. Other fields cannot change. A session that ever had a reservation cannot be deleted. |
| Fixtures | Voyage dates are relative to the load date. Add one eligible minor and one adult to the active group. |

### Decision 1 — Admission type values

PRD §9.2 names three kinds of service.

| Option | Values |
|---|---|
| **A (recommended)** | `RESERVATION_ONLY`, `RESERVATION_AND_WALK_IN`, `WALK_IN_ONLY`. Each value is one complete service mode. |
| B | Two flags: `reservationsAllowed` and `walkInsAllowed`. At least one is true. |

Reason for A: three named values match the PRD list. The UI shows one selector, and no invalid flag pair exists.

### Decision 2 — Seat range

| Option | Rule |
|---|---|
| **A (recommended)** | An integer from 1 to 1,000. |
| B | An integer of 1 or more, with no upper limit. |

Reason for A: an upper limit catches typing errors such as 15000. No ship restaurant needs more than 1,000 seats in one session.

### Decision 3 — Restaurant name

| Option | Rule |
|---|---|
| **A (recommended)** | 1–80 code points after trimming. No control characters. Unique, ignoring letter case. This replaces the case-sensitive V7 constraint. |
| B | Keep the V7 rule: not blank, unique with case. |

### Decision 4 — Sessions in the past

| Option | Rule |
|---|---|
| **A (recommended)** | Staff cannot create a session with a start in the past. Staff cannot change the date, time, or meal period of a session that has started. Staff cannot delete a session that has started. Seats, admission type, and booking times can change until the session ends. |
| B | No time limit. Staff can change past sessions. |

Reason for A: a past session is history. Seats can still change during service for later walk-ins (D-04).

### Decision 5 — Restaurant list visibility

| Option | Rule |
|---|---|
| **A (recommended)** | Widen `GET /dining/restaurants`. A staff member with `dining.restaurants.manage` or `staff.assignments.manage` sees all restaurants. Another staff member sees only the restaurants where they hold `dining.sessions.manage`. A staff member who sees no restaurant gets an empty list. |
| B | Add a separate route for session managers. Keep the F-08 route unchanged. |

Reason for A: one route serves all screens, and the response shape stays compatible.

### Decision 6 — Session change history

| Option | Rule |
|---|---|
| **A (recommended)** | Keep an immutable session version for each create and change, as F-08 does for roles. A delete records a final version with a deleted flag. Audit events refer to the session ID and revision. |
| B | Audit events only, without field values. |

Reason for A: TDD §3.6 requires old and new values for applicable changes. The audit table has no field-value column.

### Decision 7 — Dining fixture loader

| Option | Rule |
|---|---|
| **A (recommended)** | Add `tests/local/load-dining-data.sh`. It needs the voyage fixtures and the demo restaurants. It adds breakfast, lunch, and dinner sessions for each date of the active voyage, with one restaurant that offers dinner only. It refuses to run when dining sessions exist. |
| B | Add sessions to the F-04 SQL fixture. This fails because the restaurants come from the staff loader. |

### Decision 9 — Restaurant values for new sessions (Amendment 1)

The developer requested default seats on 8 November 2026. On 9 November 2026, the developer decided that the restaurant values apply to new sessions only.

- Each restaurant has a default number of seats: an integer from 1 to 1,000 (Decision 2).
- Each restaurant has a default admission type (Decision 1).
- The session form starts with the restaurant default seats and default admission type. Staff can change both values for each session.
- Each session stores its own seats and its own admission type. A session does not refer to the restaurant values after creation.
- A change to a restaurant value does not change existing sessions. It applies only to sessions created after the change.
- `dining.restaurants.manage` controls the default values, with the other restaurant fields.
- V9 sets the default seats of each existing restaurant to 250 (developer decision, 9 November 2026). The staff loader then sets the demo values.

### Decision 8 — Work split

The normal order in [AGENTS.md](../../AGENTS.md#agent-responsibilities) applies:

1. Claude Code prepares a UI mock for developer approval, then builds the frontend.
2. Codex builds the backend, migrations, and fixtures.
3. Claude Code integrates and verifies.

## 3. Interfaces and Data

### Persistence

Final names and indexes are implementation choices within these rules. Use migration `V9`.

- `restaurant`: add `price_type` (`COMPLIMENTARY` or `PAID`, default `COMPLIMENTARY`), `default_admission_type` (Decision 1, default `RESERVATION_ONLY`), `default_seats integer` (Decision 9, with the Decision 2 range), and `revision bigint`. Apply the Decision 3 name rule.
- `dining_session`: `id`, `restaurant_id`, `voyage_id`, `session_date date`, `meal_period` (`BREAKFAST`, `LUNCH`, `DINNER`), `local_start time`, `local_end time`, `timezone text`, `starts_at timestamptz`, `ends_at timestamptz`, `seats integer`, `admission_type` (not null), `booking_opens_local timestamp` (nullable), `booking_closes_local timestamp` (nullable), `revision bigint`, timestamps.
  - Foreign keys to `restaurant` and `voyage_voyage`, with `ON DELETE NO ACTION`.
  - `CHECK (local_end > local_start)` and the Decision 2 seat range.
  - A trigger calculates `starts_at` and `ends_at` from the date, the local times, and `timezone`. The application does not write them.
  - `EXCLUDE USING gist (restaurant_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&)`. This needs the `btree_gist` extension.
  - Booking override columns must be null when `admission_type` is `WALK_IN_ONLY`.
- `dining_session_version`: immutable. Session ID, revision, all session fields, deleted flag, actor, time (Decision 6). The session ID has no foreign key, so the history stays after a delete.
- `dining_mutation_receipt`: the F-06 receipt pattern for Dining writes. It is owned by Dining.
- Extend the `staff_admin_permission` check with `dining.restaurants.manage`.
- Extend the audit combination check narrowly for the actions in §4.

### Effective booking times

- The default opening time is 00:00 ship-local time, two calendar days before the session date (PRD §8.1).
- The default closing time is 30 minutes before the scheduled start.
- The effective time is the override, or the default when the override is null.
- Validation: the effective opening is equal to or later than the default opening. The effective opening is earlier than the effective closing. The effective closing is equal to or earlier than the start.
- A local time that does not exist or is ambiguous in the session timezone gets `400 INVALID_REQUEST` with the field name.

### Module interfaces

- `VoyageDirectory` adds a voyage list and a lookup by ID: `{id, name, startDate, endDate, status, shipTimezone}`. Dining calls it (TDD §2.3).
- `StaffAccess` adds `List<UUID> venuesWithPermission(VenueType type, String permission)` for the current actor. It reads PostgreSQL at each call, as Decision 8 of F-08 requires.

### HTTP interfaces

All paths use `/api/v1/staff`. Writes need CSRF, a `mutationId` UUID, and, except for create, `expectedRevision`. Every route is `RENEWS` under the F-07 rule. A restricted session gets `403 PASSWORD_CHANGE_REQUIRED`.

| Method and path | Permission | Request / result |
|---|---|---|
| `GET /dining/restaurants` | Decision 5 | `{ items: [{ id, name, priceType, defaultAdmissionType, defaultSeats, revision }] }`. |
| `POST /dining/restaurants` | `dining.restaurants.manage` | `name`, `priceType`, `defaultAdmissionType`, `defaultSeats`. `201` with the restaurant. |
| `PUT /dining/restaurants/{restaurantId}` | `dining.restaurants.manage` | `name`, `priceType`, `defaultAdmissionType`, `defaultSeats`, `expectedRevision`. Returns the restaurant. |
| `GET /dining/voyages` | `dining.restaurants.manage`, or `dining.sessions.manage` at one restaurant or more | `{ items: [{ id, name, startDate, endDate, status, shipTimezone }] }`, newest start date first. |
| `GET /dining/restaurants/{restaurantId}/sessions?voyageId=` | `dining.sessions.manage` at the restaurant | `{ items: Session[] }`, ordered by `startsAt`. |
| `POST /dining/restaurants/{restaurantId}/sessions` | `dining.sessions.manage` at the restaurant | `voyageId`, `sessionDate`, `mealPeriod`, `localStart`, `localEnd`, `seats`, `admissionType`, `bookingOpensLocal` (nullable), `bookingClosesLocal` (nullable). `201` with the session. |
| `PUT /dining/sessions/{sessionId}` | `dining.sessions.manage` at the restaurant of the session | The create fields except `voyageId`, plus `expectedRevision`. Returns the session. |
| `POST /dining/sessions/{sessionId}/delete` | `dining.sessions.manage` at the restaurant of the session | `expectedRevision`, `confirmed: true`. `204`. |

`Session` = `{ id, restaurantId, voyageId, sessionDate, mealPeriod, localStart, localEnd, timezone, startsAt, endsAt, seats, admissionType, bookingOpensLocal, bookingClosesLocal, effectiveBookingOpensLocal, effectiveBookingClosesLocal, editable, revision }`.

- Local dates use `YYYY-MM-DD`. Local times use `HH:mm`. Local date-times use `YYYY-MM-DDTHH:mm` without an offset.
- `editable` is false for a session of a `COMPLETED` voyage. It is also false when Decision 4 locks the session.
- `priceType: PAID` returns `400 INVALID_REQUEST` with `priceType` until the payment tasks.

New errors: `404 RESTAURANT_NOT_FOUND`, `404 SESSION_NOT_FOUND`, `404 VOYAGE_NOT_FOUND`, `409 RESTAURANT_NAME_TAKEN`, `409 SESSION_OVERLAP`, `409 VOYAGE_NOT_SCHEDULABLE`, `409 SESSION_STARTED`. R-03 adds `409 SESSION_HAS_RESERVATIONS`. Keep `403 ACCESS_DENIED`, `409 REVISION_CONFLICT`, and `409 REQUEST_ID_REUSED`.

A field error uses the request field names in `fields`. A date outside the voyage uses `sessionDate`. An end time on or before the start time uses `localEnd`. A booking-time error uses `bookingOpensLocal` or `bookingClosesLocal`.

### Frontend

- Navigation: "Restaurants" for staff who see one restaurant or more (Decision 5). Visibility is not authorization.
- Restaurants page: a list with price type, admission type, and seats per session. Create and edit forms for `dining.restaurants.manage`.
- Sessions page for one restaurant: a voyage selector, then the sessions of one date (Amendment 2). Each row shows status, meal period, local times, seats, and admission type. A row shows booking times only when the session has custom booking times.
- Session form: voyage (read-only), date, meal period, start, end, seats, admission type, and optional booking times. Seats and admission type start with the restaurant values (Decision 9). The form shows the default booking times while "Set different booking times" is clear (Amendment 2). A walk-in-only session hides the booking times.
- Delete asks for confirmation.
- After `409 SESSION_OVERLAP`, the form names the overlapping session time. After `409 REVISION_CONFLICT`, the page reloads the session, says that nothing was saved, and marks each field whose value changed (Amendment 2).
- Show all times in ship-local time with the timezone name.
- Follow `DESIGN.md`. The developer approves a UI mock before frontend coding (Decision 8).

**UI decisions from the mock review (Amendment 1, approved 9 November 2026).** The [R-01 mock](../design/R-01-dining-mockup/index.html) shows each screen and state.

- Navigation: a "Dining" sidebar group contains "Restaurants".
- The restaurant form groups admission type and seats per session under "For new sessions", with no hint text (Decision 9).
- The restaurant list has no intro text. A staff member without `dining.restaurants.manage` or `staff.assignments.manage` sees the heading "Your restaurants", and the breadcrumbs use the same name. Other staff see "Restaurants".
- Restaurant and session forms are full pages with breadcrumbs, as in F-08 Roles.
- Wording: staff screens, the API, and the database use "seats" for session capacity and "admission type" for the PRD access type (developer decision, 9 November 2026). The PRD terms "capacity" and "access type" (§§9.1–9.2) mean the same values. "Reserved places" keeps its PRD meaning.
- The restaurant page header shows only the price type, as a grey line under the restaurant name, with no label (Amendment 2). Session rows show seats and admission type. The restaurant list, the restaurant form, and the session form show the restaurant admission type and seats. Rounded colour pills show only session status. Session rows have no "Changed for this session" label (Amendment 2): after creation, a session does not refer to the restaurant values (Decision 9), so a comparison with the current restaurant values can be wrong. The session form shows the restaurant values.
- The sessions page shows one date at a time. A segmented date control at the top of the session card selects the date: the dates sit on one soft track, and the selected date is a raised white segment. The date control has no line under it. Thin divider lines separate the session rows; rows have no alternate colour. The selected tab names the date, so the card has no separate date heading. The tab for the current ship-local date shows "Today". The page does not use an amber ring for today.
- The browser calculates the session status from the session times and the current time: Scheduled, In progress, or Ended. The API has no status field. Ended sessions are not links.
- The date field lists only the voyage dates on which a new session can start. Booking opening and closing times use a date list and a time list. The date lists show only dates from the default opening date to the session date. The time lists use 15-minute steps (developer decision, 9 November 2026) and show only allowed times (Amendment 2).
- "Add session" is the primary button in the restaurant page header, beside "Edit restaurant". It does not show for a completed voyage.
- Delete is on the session edit page. A confirmation dialog follows.
- The Paid price type shows, but staff cannot select it.
- The two permissions stay separate (developer decision, 9 November 2026).

**UI decisions from the updated mock (Amendment 2, approved 9 November 2026).**

- Date bar: date tabs show no session count. Exception: the selected tab of a date with no sessions shows "No sessions". Past dates use a lighter text weight. When the voyage has more dates than the bar can show, the date strip scrolls sideways. When the voyage includes today and staff select a different date, a "Go to today" button shows at the right end of the bar. The date strip and the session rows align on a 24 px edge on both sides.
- Session rows: status first, then meal period and local times, seats as a number, and admission type. A session with custom booking times shows one booking line, for example "Custom booking times: opens Sat 7 Nov 10:00, closes 16:00". The closing time is on the session date. A session that uses the default booking times shows no booking line. Ended rows use a quiet grey Ended pill and lighter text, and show no "›" icon.
- Empty states: the sessions page has three empty states. (1) A voyage with no sessions. (2) A selected date with no sessions. (3) A completed voyage with no sessions. States 1 and 2 tell staff to add sessions. State 3 is read-only and does not.
- Restaurant page without session management: a staff member who can see a restaurant but does not hold `dining.sessions.manage` at it sees the restaurant name and price type only. "Edit restaurant" shows only with `dining.restaurants.manage`. The page shows no voyage bar, no sessions, and no "Add session". It says that a restaurant role with session management is necessary. Reason: the two permissions stay separate, so the session list returns `403` for this staff member.
- Session form, voyage: the form shows the voyage name and dates as read-only values. The voyage does not change after creation.
- Session form, date: "Add session" starts with the date of the selected date tab when staff can add a session on that date.
- Session form, seats and admission: while the checkbox "Set different seats or admission" is clear, the section shows the restaurant seats and admission type in a box with the text "Uses the restaurant defaults.", and the session uses them. When staff select the checkbox, the box closes and the two fields open in its place, filled with the restaurant values. A field whose value differs from the current restaurant value shows "Default: <value>" on the label line, aligned right (for example, "Seats … Default: 250"). The session form uses the word "default" for these hints (developer decision, 9 November 2026). The restaurant page does not label the values. The range hint ("1 to 1,000.") stays under the field. When staff clear the checkbox, the fields close, the box shows again, and the session uses the restaurant values. The page keeps the typed values until it closes, so a new selection of the checkbox shows them again.
- Session form, booking times: the same pattern applies. While "Set different booking times" is clear, a box shows the default opening and closing times and the booking rule. When staff select the checkbox, the box closes and the opening and closing fields open in its place. The fields show no limit text, because the lists hold only allowed dates and times. When the closing value differs from the default closing time, the label line shows that time, aligned right: "Default: Mon 9 Nov, 17:30". The opening field does not, because the default opening is also the earliest allowed time. A field error shows under the field.
- Booking time lists: each list holds the times from 00:00 in 15-minute steps, and only the allowed times. On the session date, the closing list stops at the session start. On the closing date, the opening list stops before the closing time. On the opening date, the closing list starts after the opening time. When the default closing time or the session start is not on a 15-minute step (for example, a start at 18:10), the closing list also holds that time. Staff therefore cannot select a time that the validation rules reject. The API does not require 15-minute steps. If a change to the date or the start makes a selected booking time not allowed, the form shows the field error, and the server validation in §3 still applies. An existing session whose seats or admission type differ from the current restaurant values opens with the checkbox selected. The API does not change: when the checkbox is clear, the browser sends the restaurant values, and the session stores its own values (Decision 9).
- Started session (Decision 4): date, meal period, and times are locked. Seats and admission type stay editable.
- After `409 REVISION_CONFLICT`, the form message uses the warning style, and each field whose value changed has a strong border and a "changed" note.
- R-03 note (not in R-01 scope): when a session has ever had a reservation, the delete section keeps its heading, shows no button, and says "This session has had reservations, so it cannot be deleted." While deletion is allowed, the section shows no explanation; the confirmation dialog says that the delete cannot be undone. A started session shows no delete section.

**Session time lists and booking errors (Amendment 5, approved 9 November 2026).**

- Start and end use time lists in 15-minute steps from 00:00, like the booking time lists. On the current ship-local date, the start list holds only future times. The end list holds only times after the selected start.
- A session time that is not on a 15-minute step stays in its list, so an existing session keeps its value. A selected end that is no longer after the start stays in the list, and the form rejects it with a field error.
- The API does not require 15-minute steps.
- When a date, start, or admission change makes a selected booking time not allowed, the form shows the field error at once. Staff do not need to submit the form first. The server validation in §3 still applies.

**Pre-voyage booking note (Amendment 3, approved 9 November 2026).**

- The default booking opening is 00:00, two calendar days before the session date (PRD §8.1). For a session on the first two voyage dates, this time is before the voyage start.
- Only passengers with active participation in an active voyage can reserve (PRD §8.2). A passenger cannot sign in while the voyage is planned (PRD §7). Thus passengers cannot book at an opening time before the voyage start.
- When the shown opening time is before the voyage start date, the session form shows: "Passengers can book only after the voyage starts and they board." The default-times box shows the note under the booking rule. With custom booking times, the note shows under the booking fields.
- The note is display text only. The API, the booking-time validation, and the stored times do not change. R-03 enforces reservation eligibility.

### Fixtures

- F-04 SQL: set the active voyage from ship-local yesterday to ship-local today plus 3 days. Set the planned voyage from today plus 25 days to today plus 29 days. Use the voyage timezone to calculate "today". Set cabin assignment times relative to the voyage start.
- Add to the active group: one adult with active participation who is onboard, and one minor with active participation who is onboard. The minor is 10 years old on the voyage start date.
- The passenger loader gives PINs to the new eligible passengers. Update the README and the F-04 and F-09 tests for the new passengers and relative dates.
- The staff loader and `complete-staff-data.sh` grant `dining.restaurants.manage` to the designated demo administrator. Audit the grant with `STAFF_LOCAL_ADMIN_GRANT`.
- The ordinary demo staff account gets a restaurant role with `dining.sessions.manage` at one demo restaurant.
- The demo restaurants get default seats (Decision 9). Fictional Coral Dining gets 250. Fictional Harbor Grill gets 150 (developer decision, 9 November 2026).
- Amendment 4: F-04 SQL adds a `COMPLETED` voyage, "Fictional October voyage", from ship-local today minus 35 days to today minus 31 days, in `Asia/Kuala_Lumpur`. It has no booking groups, passengers, or cabin assignments.
- Amendment 4: the dining loader adds breakfast, lunch, and dinner at Fictional Coral Dining for each date of the completed voyage. Fictional Harbor Grill has no sessions on that voyage, so it shows the empty state for a completed voyage.

## 4. Failure and Consistency Rules

- Lock the session row for a change or a delete. Check `expectedRevision` after the lock. Lock the restaurant row for a restaurant change.
- The exclusion constraint is the final overlap guard. Map its violation (`23P01`) to `409 SESSION_OVERLAP`. Two concurrent overlapping creates cannot both commit.
- Read the voyage status and dates inside the write transaction.
- Commit the change, the version row, the receipt, and the audit event together. Roll back all of them on failure. Return `503` if audit fails.
- A retry with the same `mutationId` and the same input returns the committed result. Different input returns `409 REQUEST_ID_REUSED`.
- R-03 adds the active-place checks for changes and deletion under the same session lock (TDD §4.1). A reservation foreign key with `ON DELETE NO ACTION` is the final deletion guard.

### Audit

Record `SUCCESS` with a null reason, or authenticated `DENIED` with `ACCESS_DENIED`, like F-08.

| Action | Target type | Target ID |
|---|---|---|
| `DINING_RESTAURANT_CREATE` | `RESTAURANT` | Restaurant UUID |
| `DINING_RESTAURANT_CHANGE` | `RESTAURANT` | Restaurant UUID |
| `DINING_SESSION_CREATE` | `DINING_SESSION` | Session UUID |
| `DINING_SESSION_CHANGE` | `DINING_SESSION` | Session UUID |
| `DINING_SESSION_DELETE` | `DINING_SESSION` | Session UUID |

List reads add no audit event.

## 5. Acceptance Checks

1. An administrator with `dining.restaurants.manage` creates and changes a restaurant. A staff member without it gets `403` and a `DENIED` audit event.
2. A duplicate restaurant name with different letter case returns `409 RESTAURANT_NAME_TAKEN`.
3. A session manager sees only the restaurants where they hold `dining.sessions.manage`. A session write at another restaurant returns `403`.
4. A session saves and shows its local date and times, timezone, seats, meal period, and admission type. The API returns the effective booking times. The session row shows booking times only when they are custom (Amendment 2).
5. Overlapping sessions in one restaurant return `409 SESSION_OVERLAP`. Back-to-back sessions save. Overlapping sessions in different restaurants save.
6. Two concurrent overlapping creates: one commits and one returns `409 SESSION_OVERLAP`.
7. These inputs return `400` with the applicable field name: an end time on or before the start time, a date outside the voyage, seats out of range, and invalid booking times.
8. A session for a `COMPLETED` voyage returns `409 VOYAGE_NOT_SCHEDULABLE`. A session in the past returns `409 SESSION_STARTED` (Decision 4).
9. The absolute start and end match the local values in the session timezone.
10. A stale `expectedRevision` returns `409 REVISION_CONFLICT`. A repeated `mutationId` returns the same result.
11. Each write creates one version row and one audit event in the same transaction.
12. `priceType: PAID` returns `400`.
12a. A restaurant saves and shows its default seats. Default seats out of range return `400` with `defaultSeats`. A change to the default seats or the default admission type does not change existing sessions (Decision 9).
13. After the loaders run, the active voyage includes today. Ada, Ben, and the new adult and minor can sign in. The demo sessions appear on the staff sessions page.
14. Spring Modulith verification passes. Dining calls Voyage and Staff & Access only through their public APIs.
