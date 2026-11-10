# R-02 — Show available dining sessions to a passenger

**Status:** Approved
**Date:** 2026-11-10
**Sources:** [PRD v1.2 §§7.2–7.3, 8.1, 9.1–9.2](../PRD_v1.2.md), [TDD v0.17 §§2.3, 3.2–3.3, 5, 6.1](../TDD_v0.17.md), [Phase 1 plan R-02](../IMPLEMENTATION_PLAN_Phase1.md#r-02--show-available-dining-sessions-to-a-passenger), [R-01 contract](R-01-restaurants-and-dining-sessions.md), [F-09 contract](F-09-passenger-login.md), [passenger dining mock](../design/R-02-R-07-dining-mockup/index.html) frames 1.1–1.7.
**Approval:** The developer told Claude in chat on 10 November 2026 to approve the necessary documents for R-02 to R-07 on the developer's behalf. Claude approved this contract on 10 November 2026 under that instruction. Task completion approval stays separate.

## 1. Scope

R-02 delivers:

- One passenger API route that returns the dining sessions of the reservation window, with seats left and a booking state.
- The passenger portal shell from the mock: top band, "What's on" with the "Dining" tab, the day picker, and restaurant cards with session rows.
- A "Your voyage" page that the avatar opens. The F-09 voyage card and "Sign out" move to this page.

R-02 does not deliver:

- The Reserve action, "My reservation", and the dining-limit lines in a row. R-03 and later tasks add them.
- My plans (itinerary and managed views). R-07 adds them.
- Messages (the bell), Activities, menus, and prices. N-01, the A tasks, D-01, and the payment tasks add them.

## 2. Feature Decisions

### Decision 1 — Reservation window

- "Today" is the current date in the voyage ship timezone.
- The window is today and the next two dates. The window stops at the voyage end date. The window starts no earlier than the voyage start date.
- The response holds all dates of the window. The browser shows one date at a time.

### Decision 2 — Listed sessions

- The list holds the sessions of the passenger's voyage on the window dates.
- The list does not hold a session that has ended (`ends_at` ≤ now). A session in progress stays in the list.
- Sort order: restaurant name (case-insensitive), restaurant ID, then `starts_at`.

### Decision 3 — Seats left

- Seats left = seats − active reserved places − admitted walk-ins. The minimum is 0.
- Before R-03, no reserved places exist. Before D-04, no walk-ins exist. The R-02 value is the session seats.
- R-03 and D-04 must use the same calculation. TDD §3.2 forbids a stored counter.

### Decision 4 — Booking state

The server calculates one `availability` value. The server uses the effective booking times of the session (R-01 §3) in the session timezone. The first matching rule applies:

| Value | Rule |
|---|---|
| `WALK_IN_ONLY` | The admission type is `WALK_IN_ONLY`. |
| `NOT_YET_OPEN` | Now is before the effective booking opening. |
| `CLOSED` | Now is at or after the effective booking closing. |
| `FULL` | Seats left is 0. |
| `OPEN` | All other cases. |

`OPEN` does not mean that this passenger can reserve. R-03 checks eligibility and the dining limits.

### Decision 5 — Timezone

- The session stores its own timezone and local times (R-01). The API returns the stored local values. A later change to the voyage timezone does not move an existing session.
- "Today" uses the voyage timezone. The ship-local timezone change rule stays open (N-07).

### Decision 6 — Portal shell (from the mock)

- After sign-in, the passenger lands on What's on, Dining. R-07 changes the landing page to My plans.
- The top band shows the wordmark and the avatar. The bell is absent until N-01. The "My plans / What's on" switch is absent until R-07. The tab bar shows "Dining" only until the A tasks add "Activities".
- The avatar opens "Your voyage". This page shows the F-09 voyage card and a "Sign out" button. A back button returns to Dining.
- The browser keeps the page in the URL hash (`#/dining`, `#/voyage`), so the browser Back button works.

### Decision 7 — Row display

| `availability` | Right side of the row | Seats line |
|---|---|---|
| `OPEN` | Pill "Booking open". R-03 replaces it with "Reserve". | Meter and "N seats left" |
| `FULL` | Pill "Full" | Meter and "0 seats left" |
| `CLOSED`, admission `RESERVATION_AND_WALK_IN` | Pill "Walk-in only now" | None |
| `CLOSED`, admission `RESERVATION_ONLY` | Pill "Booking closed" | None |
| `NOT_YET_OPEN` | Text "Opens" and the opening date and time | None |
| `WALK_IN_ONLY` | Nothing | None |

- Each row shows the meal period, local start and end, and the admission type.
- A row with a booking state other than `WALK_IN_ONLY` and `NOT_YET_OPEN` shows "Booking closes HH:mm". The text adds the date when the closing date is not the session date.
- The meter shows the share of seats in use: (seats − seats left) / seats.
- A date with no sessions shows "No dining on <date>" and "Restaurants have not scheduled any sessions for this day yet."
- A load failure shows "Dining could not load", "Check your connection to the ship network.", and "Try again". A `401` returns to sign-in (F-09).
- On the last voyage date, the day picker is absent. With two dates, the picker has two buttons.

## 3. Interfaces and Data

### HTTP interface

| Method and path | Activity | Result |
|---|---|---|
| `GET /api/v1/passenger/dining/sessions` | Renews the passenger session (F-09) | `200` window below |

Response:

```json
{
  "timezone": "Asia/Kuala_Lumpur",
  "today": "2026-11-08",
  "dates": ["2026-11-08", "2026-11-09", "2026-11-10"],
  "items": [{
    "id": "uuid", "restaurantId": "uuid", "restaurantName": "Fictional Coral Dining", "priceType": "COMPLIMENTARY",
    "sessionDate": "2026-11-08", "mealPeriod": "DINNER", "localStart": "18:00", "localEnd": "19:45",
    "timezone": "Asia/Kuala_Lumpur", "startsAt": "2026-11-08T10:00:00Z", "endsAt": "2026-11-08T11:45:00Z",
    "admissionType": "RESERVATION_AND_WALK_IN", "seats": 250, "seatsLeft": 250,
    "bookingOpensLocal": "2026-11-06T00:00", "bookingClosesLocal": "2026-11-08T17:30",
    "availability": "OPEN"
  }]
}
```

- `bookingOpensLocal` and `bookingClosesLocal` are the effective values. Both are null for `WALK_IN_ONLY`.
- Formats follow R-01 §3: `YYYY-MM-DD`, `HH:mm`, and `YYYY-MM-DDTHH:mm` without an offset.
- The response does not hold staff data, session revisions, or other passengers' data.
- Errors: F-09 `401 AUTHENTICATION_REQUIRED`. The F-09 eligibility check applies to each request.

### Module interfaces

- Passenger adds a public route mechanism so that Dining can serve routes under `/api/v1/passenger`. The Passenger module keeps authentication, eligibility, CSRF, and session renewal.
- Passenger exposes the voyage ID of the signed-in passenger through its public API.
- Dining calls `VoyageDirectory` for the voyage dates, status, and timezone (TDD §2.3).
- The passenger OpenAPI description includes the new route.

### Persistence

No migration. Add an index only if the query needs one.

## 4. Failure and Consistency Rules

- The route is read-only. It writes no audit event.
- The server reads "now" one time per request and uses it for the window, the ended filter, and `availability`.

## 5. Acceptance Checks

1. A signed-in passenger gets the sessions of their own voyage for today and the next two dates. Sessions of another voyage are absent.
2. Near the voyage end, the window has two dates, then one date. No session after the end date shows.
3. An ended session is absent. A session in progress shows.
4. `availability` is `WALK_IN_ONLY`, `NOT_YET_OPEN`, `CLOSED`, `FULL`, or `OPEN` under Decision 4. Custom booking times apply.
5. `seatsLeft` equals the seats before R-03.
6. A session keeps its local times after a change to the voyage timezone value.
7. Without a session, the route returns `401`. A passenger whose participation ended gets `401` and the session ends.
8. The browser shows each row state of Decision 7, the empty date, and the load failure. The day picker selects a date.
9. The avatar opens "Your voyage" with the F-09 card. "Sign out" works from that page.
10. Spring Modulith verification passes.
