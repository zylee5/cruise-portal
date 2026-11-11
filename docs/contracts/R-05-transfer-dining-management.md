# R-05 — Transfer dining reservation management

**Status:** Approved
**Date:** 2026-11-10
**Sources:** [PRD v1.2 §§8.2–8.4, 13.5](../PRD_v1.2.md), [TDD v0.17 §§3.2–3.3](../TDD_v0.17.md), [Phase 1 plan R-05](../IMPLEMENTATION_PLAN_Phase1.md#r-05--transfer-dining-reservation-management), [R-03 contract](R-03-individual-dining-reservation.md), [passenger dining mock](../design/R-02-R-07-dining-mockup/index.html) frames 3.3, 4.1–4.3.
**Approval:** The developer told Claude in chat on 10 November 2026 to approve the necessary documents for R-02 to R-07 on the developer's behalf. Claude approved this contract on 10 November 2026 under that instruction. Task completion approval stays separate.
**Amendment 1 (approved, 11 November 2026):** The developer approved this change in chat on 11 November 2026 (R-07.3). When the actor loses access after a transfer, the message names the reservation, and the page returns to the list that the actor came from. §3 Frontend records it.

## 1. Scope

R-05 delivers one passenger write route that moves management of an active reservation to another adult attendee, and the transfer sheet on the reservation page.

R-05 does not deliver automatic succession for permanent early disembarkation (Phase 2) or succession when the manager leaves (R-06).

## 2. Feature Decisions

### Decision 1 — Rules (PRD §§8.3–8.4)

- The actor must be the current manager and an eligible adult. Otherwise `403 NOT_MANAGER`. A minor can never be a manager.
- The reservation must be `ACTIVE`. Otherwise `409 RESERVATION_CANCELLED`.
- The server time must be before the scheduled session start. Otherwise `409 CHANGE_CLOSED`.
- The new manager must be an active attendee of this reservation, an adult, eligible, and not the actor. Otherwise `409 MANAGER_NOT_ELIGIBLE`. The error body holds the current `Reservation`, so the sheet can refresh its list (mock 4.3).
- The transfer takes effect at once. The new manager does not accept it (PRD §8.4).
- The creator does not change. The old manager stays an attendee if they attend.
- No notification (PRD §13.5).

### Decision 2 — Reservation view addition

- Each item in `Reservation.attendees` adds `canManage`: adult and eligible. The sheet uses it.

### Decision 3 — Retry and concurrency

- The request has `mutationId` and `expectedRevision`. The R-03 receipt rule applies. A stale revision returns `409 REVISION_CONFLICT` with the current `Reservation`.
- Lock the reservation row (`FOR UPDATE`), then check the revision. A transfer does not change places, so it takes no session lock or passenger lock.
- Save the header change, `revision + 1`, a history row with action `TRANSFER`, and the receipt in one transaction.

## 3. Interfaces and Data

| Method and path | Request / result |
|---|---|
| `POST /api/v1/passenger/dining/reservations/{reservationId}/transfer` | `{ mutationId, expectedRevision, newManagerId }`. `200` with `Reservation`. |

- A reservation that the actor cannot read returns `404 RESERVATION_NOT_FOUND` (R-03 Decision 7).
- No migration, except the history `action` check if it needs `TRANSFER`.

### Frontend

- The reservation page shows "Transfer management" for the manager before the start, when one or more other attendees exist.
- The sheet (mock 4.1): "Transfer management", "New manager", the other attendees as radio choices. A row with `canManage: false` is disabled and says "Minor" or "Not eligible". The line "Only adults on this reservation can manage it." shows only when the list has a minor.
- The consequence text: "<Name> takes over right away. You keep your seat, but only <Name> can make changes. <Name> won't get a message, so let them know." The text uses the name, not a gendered pronoun, because the system does not store pronouns. When the manager does not attend: "You lose access to this reservation.".
- The button "Transfer to <Name>". After success (mock 4.2), the page reloads the reservation and shows "<Full name> now manages this reservation.".
- `MANAGER_NOT_ELIGIBLE` (mock 4.3): "Management was not transferred." and the reason, for example "<Name> has left this reservation.". With no eligible person left: "No other adult on this reservation can manage it. You still manage it." and only "Close".
- When the manager does not attend, after the transfer the actor cannot read the reservation. The page returns to the list that the actor came from (Dining, Itinerary, or Managed) and shows: "<Full name> now manages the <meal> on <date> at <restaurant>. You no longer have access to it." (Amendment 1).

## 4. Failure and Consistency Rules

See Decision 3. A failure saves nothing.

## 5. Acceptance Checks

1. Ada transfers to Faye. Faye is manager, Ada stays creator and attendee. A history row records the transfer.
2. Transfer to Gus (minor), to a non-attendee, or to Cy returns `MANAGER_NOT_ELIGIBLE`.
3. Faye (attendee, not manager) gets `403 NOT_MANAGER`.
4. After the scheduled start, the route returns `CHANGE_CLOSED`.
5. A stale revision returns `REVISION_CONFLICT`. A repeat `mutationId` returns the saved result.
6. Browser: Ada transfers to Faye, and the page shows Faye as manager and Ada with Leave only.
