# R-07 — Show dining reservations and the passenger itinerary

**Status:** Approved
**Date:** 2026-11-10
**Sources:** [PRD v1.2 §§7.2–7.4, 8.4](../PRD_v1.2.md), [TDD v0.17 §§2.1, 2.3, 7.3](../TDD_v0.17.md), [Phase 1 plan R-07](../IMPLEMENTATION_PLAN_Phase1.md#r-07--show-dining-reservations-and-the-passenger-itinerary), [R-03 contract](R-03-individual-dining-reservation.md), [F-08 contract](F-08-venue-scoped-access.md), [passenger dining mock](../design/R-02-R-07-dining-mockup/index.html) frames 1.7, 3.1–3.6.
**Approval:** The developer told Claude in chat on 10 November 2026 to approve the necessary documents for R-02 to R-07 on the developer's behalf. Claude approved this contract on 10 November 2026 under that instruction. Task completion approval stays separate.
**Amendment 1 (approved, 10 November 2026):** The developer selected the R-07.1 visibility rule in chat on 10 November 2026: keep the two permissions separate, and show a restaurant to staff who hold either one. §2 Decision 6 records it. It replaces the Decision 4 bullet that kept R-01 Decision 5 unchanged.
**Amendment 2 (approved, 11 November 2026):** The developer approved this change in chat on 11 November 2026 (R-07.3). If the viewer attends the new reservation, "See in My plans" opens Itinerary. If the viewer does not attend, it opens Managed. §2 Decision 5 records it.
**Amendment 3 (approved, 2 December 2026):** [SEC-07](SEC-07-dining-entry-and-reservation-integrity.md) updates occupancy queries (`ACTIVE_PLACES` and reservation snapshots) to count every `dining_entry` not already counted through an `ACTIVE` attendee row, and includes all voyage `dining_entry` rows in overlap and duplicate-session checks.

## 1. Scope

R-07 delivers:

- My plans in the passenger portal: "Itinerary" and, for adults, "Managed".
- Two passenger read routes from the Passenger Plans module (TDD §7.3).
- One read-only staff route and page: the reservations of one dining session.

R-07 does not deliver Saved activities (A tasks) or activity items in the itinerary (A-07).

## 2. Feature Decisions

### Decision 1 — Itinerary (PRD §7.4)

- The itinerary holds each active reservation in which the viewer is an active attendee. It holds nothing else.
- It holds all dates of the voyage. Items are grouped by ship-local date.
- Order: today first, then later dates, then a "Past" section with the most recent date first. Within a date, items run by start time. An item that ended today moves to Past. Past items show "Ended".
- Each item: the restaurant as the title, the meal period below it, the local times, and the status pill.
- Amendment UI-04 (developer decision, approved in chat on 26 November 2026): the item shows no attendees and no manager. The reservation page shows them. The earlier item line was "<restaurant> · You, Faye and Gus · Ada manages" (or "You manage"). The Managed tab does not change.
- A cancelled reservation or a removed place leaves the itinerary at once.

- R-07.2 (developer request, 11 November 2026): when no item is upcoming, the "Past" heading starts the list without its top divider. The divider only separates Past from upcoming items.
- R-07.2: the reservation page shows the pill "Ended" for an active reservation whose session has ended, as the itinerary does. A session that has started but not ended keeps "Reserved". A cancelled reservation keeps "Cancelled".

### Decision 2 — Managed (PRD §7.4, TDD §7.3)

- Managed holds each active reservation that the viewer manages and whose session has not ended. Attending is not necessary.
- Order: by session start.
- Each card: meal, restaurant, date and times, the number of seats, attendee initials, and "You, Faye and Gus" or "You manage seats for Faye and Gus".
- A manager who does not attend is never shown as an attendee.
- A minor has no Managed tab. The tab shows the count of items.

### Decision 3 — Module ownership

- Passenger Plans owns the two routes. It calls a Dining public query. It stores no reservation data (TDD §3.6, §7.3).
- Dining exposes `itinerary(passengerId)` and `managed(passengerId)` read methods.

### Decision 4 — Staff session reservations

- Route needs `dining.reservations.access` at the restaurant of the session (F-08 venue rule). Otherwise `403 ACCESS_DENIED`.
- The view is read-only. It lists active reservations of the session: manager name, creator name, attendees (given name, surname, minor), and the active seat count. It shows active places and seats left for the session.
- Staff identity data rules apply (F-06). The route shows passenger names only. It does not show PINs, booking references, or birth dates.
- A read adds no audit event, as for other staff list reads (R-01 §4).
- `GET /api/v1/staff/dining/restaurants` items add `reservationsAccess` (boolean): the staff member holds `dining.reservations.access` at the restaurant. The staff frontend uses it only to show the link. The route check stays the authority.
- R-01 Decision 5 list visibility changes in R-07.1 (Decision 6).
- Fixtures: the staff loader and `complete-staff-data.sh` add `dining.reservations.access` to the ordinary demo staff account's restaurant role at Fictional Coral Dining, so that the demo can show the page. The loaders keep existing grants.

### Decision 6 — Restaurant access with reservation access only (R-07.1, Amendment 1)

- `dining.sessions.manage` and `dining.reservations.access` stay separate permissions. The developer rejected a merge on 10 November 2026: a merge does not let a host see reservations only.
- `GET /api/v1/staff/dining/restaurants` also lists a restaurant where the staff member holds `dining.reservations.access`. Staff with `dining.restaurants.manage` or `staff.assignments.manage` still see all restaurants.
- Each item adds `sessionsManage` (boolean): the staff member holds `dining.sessions.manage` at the restaurant. The frontend uses it only to show or hide controls.
- `GET /dining/voyages` and `GET /dining/restaurants/{restaurantId}/sessions` accept either permission at the restaurant. All session writes (create, change, delete, batch, copy) still need `dining.sessions.manage`.
- A staff member with reservation access only sees the sessions page read-only: no "Add session", no "Copy this day", and no edit links. Each row that has not ended has "Reservations".
- The navigation shows "Restaurants" to staff who see one restaurant or more under this rule.

| Staff member holds | Sees the restaurant | Can change sessions | Can see reservations |
|---|---|---|---|
| `dining.sessions.manage` only | Yes | Yes | No |
| `dining.reservations.access` only | Yes, read-only | No | Yes |
| Both | Yes | Yes | Yes |

### Decision 5 — Navigation

- The top band adds the "My plans / What's on" switch (mock). After sign-in, the passenger lands on My plans, Itinerary.
- After a cancel (R-06), the page returns to Managed.
- "See in My plans" in the reservation result (R-03) opens Itinerary when the viewer attends the reservation. When the viewer does not attend, it opens Managed, because the itinerary does not hold that reservation (Amendment 2, R-07.3). Only an adult can make a reservation, so the Managed tab is always available in this case.
- Load failure uses the R-02 pattern: "<Page> could not load", "Check your connection to the ship network.", "Try again".
- An empty itinerary shows "No plans yet" and "Reserve dining from What's on.". An empty Managed tab shows "You don't manage any reservations.".

## 3. Interfaces and Data

| Method and path | Result |
|---|---|
| `GET /api/v1/passenger/me/itinerary` | `200 { today, viewer: { passengerId, adult }, items: [ItineraryItem] }` |
| `GET /api/v1/passenger/me/managed-reservations` | `200 { items: [ManagedItem] }`. A minor gets `200` with an empty list. |
| `GET /api/v1/staff/dining/sessions/{sessionId}/reservations` | `200 { session, activePlaces, seatsLeft, items: [StaffReservation] }` |

- `ItineraryItem`: `{ reservationId, sessionDate, mealPeriod, localStart, localEnd, startsAt, endsAt, restaurantName, ended, attendees: [Person], manager: Person, viewerManages }`.
- `ManagedItem`: `{ reservationId, sessionDate, mealPeriod, localStart, localEnd, restaurantName, attendees: [Person], viewerAttends }`.
- `viewer` gives the browser the viewer's ID for "You" and the adult flag that shows or hides the Managed tab.
- `Person`: `{ passengerId, givenName, surname, minor }` for passenger routes. The staff `StaffReservation` uses `{ id, createdBy, manager, attendees, seats }` with names only.
- The staff route is `RENEWS` under the F-07 rule. No CSRF is needed for a GET.
- No migration.

### Frontend

- Passenger: My plans with "Itinerary" and "Managed N" tabs, the ticket-stub itinerary cards (mock 3.1, 3.5, 3.6), the managed cards (mock 3.2), and links to the reservation page.
- Staff: on the restaurant sessions page, a session row that has not ended has "Reservations" for staff with `dining.reservations.access` at the restaurant. Ended rows stay without links (R-01 Amendment 1). It opens a read-only page with breadcrumbs, the session times, active places and seats left, and one row for each reservation. With no reservation: "No reservations for this session.".

## 4. Failure and Consistency Rules

- Read-only. Each route reads in one transaction for a consistent view.

## 5. Acceptance Checks

1. Ada's itinerary holds the reservations that Ada attends. A lunch that Ada manages without attending is absent.
2. A reservation that Faye manages and Ada attends is in Ada's itinerary. Its reservation page shows Faye as the manager (Amendment UI-04).
3. Ada's Managed list holds the reservations that Ada manages, attending or not. A reservation that Ada attends but Faye manages is absent.
4. Gus has no Managed tab. Gus's itinerary shows his seats (Amendment UI-04: without the manager).
5. After cancellation or removal, the item leaves the itinerary.
6. A passenger in another booking group cannot see Ada's reservations through any route.
7. Staff without `dining.reservations.access` at the restaurant get `403`. With it, they see the session reservations read-only.
7a. R-07.1: staff with only `dining.reservations.access` at a restaurant see it in the list, read its sessions, and open its reservations. Their session writes return `403`. Staff with only `dining.sessions.manage` see no Reservations link and get `403` from the reservations route.
8. Browser: Ada reserves, opens My plans, sees the item, and opens the reservation page from it.
