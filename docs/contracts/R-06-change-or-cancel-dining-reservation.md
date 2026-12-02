# R-06 — Change or cancel a dining reservation

**Status:** Approved
**Date:** 2026-11-10
**Sources:** [PRD v1.2 §§7.3, 8.2–8.5, 13.5](../PRD_v1.2.md), [TDD v0.17 §§3.2–3.3, 4.1](../TDD_v0.17.md), [Phase 1 plan R-06](../IMPLEMENTATION_PLAN_Phase1.md#r-06--change-or-cancel-a-dining-reservation), [R-03](R-03-individual-dining-reservation.md), [R-04](R-04-group-dining-reservation.md), and [R-05](R-05-transfer-dining-management.md) contracts, [passenger dining mock](../design/R-02-R-07-dining-mockup/index.html) frames 3.3, 3.4, 5.1–5.8.
**Approval:** The developer told Claude in chat on 10 November 2026 to approve the necessary documents for R-02 to R-07 on the developer's behalf. Claude approved this contract on 10 November 2026 under that instruction. Task completion approval stays separate.
**Amendment:** [SEC-07](SEC-07-dining-entry-and-reservation-integrity.md) (approved 2 December 2026): blocks `REMOVE`, `LEAVE`, `CANCEL`, and `AUTO_CANCEL` with `409 ENTRY_ALREADY_RECORDED` once an affected attendee has a recorded `dining_entry` (backed by the `V20` database trigger), exposes `entered` on `ReservationResponse.Attendee`, and disables the affected controls in the passenger UI.

## 1. Scope

R-06 delivers four passenger write routes: add attendees, remove an attendee (which includes leaving), and cancel. It applies the PRD §8.4 successor rule and the no-eligible-adult cancellation. It adds the actions to the reservation page.

R-06 does not deliver notifications. N-01 adds the PRD §13.5 notifications for removal by a manager, cancellation by a manager, and cancellation because no eligible adult attendee remains. R-06 does not wait for N-01.

## 2. Feature Decisions

### Decision 1 — Who can act, and until when (PRD §8.3)

| Action | Actor | Cutoff | Error after the cutoff |
|---|---|---|---|
| Add attendees | Manager | Effective booking closing time (`addUntilLocal`) | `409 ADD_CLOSED` |
| Remove another attendee | Manager | Scheduled start (`changeUntilLocal`) | `409 CHANGE_CLOSED` |
| Leave (remove yourself) | An adult attendee, or the manager when the manager attends | Scheduled start | `409 CHANGE_CLOSED` |
| Cancel | Manager | Scheduled start | `409 CHANGE_CLOSED` |

- The actor must be eligible. A manager action by another person returns `403 NOT_MANAGER`. A minor gets `403 ADULT_REQUIRED`.
- A cancelled reservation returns `409 RESERVATION_CANCELLED`.
- Adding attendees uses the R-04 rules for each new person: group, eligibility, dining limits, and capacity. A person who is already an active attendee returns `DINING_LIMIT` with `ALREADY_IN_SESSION`.

### Decision 2 — Manager leaves (PRD §8.4)

When the manager leaves as an attendee:

1. The server selects the successor from the other active attendees that are adults and eligible.
2. The successor is the original creator, if the creator is one of them. Otherwise it is the earliest-added one (`added_order`).
3. If a successor exists, the manager changes to the successor. The other attendees keep their places.
4. If no successor exists, the server cancels the reservation. Every remaining attendee loses their place.

A manager who does not attend cannot leave. A manager who does not attend keeps the reservation active, also when only minors attend (PRD §8.4).

### Decision 3 — Last attendee (PRD §8.3)

- When a removal or a leave leaves no active attendee, the reservation becomes `CANCELLED`. This applies also when the manager does not attend and removes the last attendee.

### Decision 4 — Cancellation effects

- The reservation status becomes `CANCELLED`, and `cancelled_at` is set. Each active attendee becomes `CANCELLED`. Rows are not deleted.
- A removed or leaving attendee becomes `REMOVED`.
- Freed places count again at once, because seats left counts only active places.

### Decision 5 — Leave preview (PRD §8.4: show who loses a place)

- `Reservation` adds `leavePreview` for a viewer who is an active attendee: `{ successor: Person | null, cancels: boolean, losing: Person[] }`.
  - For the manager: Decision 2 applied to the current data.
  - For another attendee: `successor` null. `cancels` is true when the viewer is the last active attendee.
  - `losing` lists the other attendees that lose their places when `cancels` is true.
- The write recalculates the result. The client sends `expectedRevision`, so a change by another person returns `REVISION_CONFLICT`, and the page shows the new preview.

### Decision 6 — History

History actions: `ADD`, `REMOVE`, `LEAVE`, `SUCCESSION`, `CANCEL`, and `AUTO_CANCEL` (no successor, or no attendee left). One write can add more than one history row in this order, with one revision each. The actor is the passenger who sent the request.

### Decision 7 — Retry and concurrency

- Each request has `mutationId` and `expectedRevision`. The R-03 receipt rule applies.
- Lock order for every change: advisory locks for the affected passengers (the added people, or all active attendees for a removal or a cancellation) in ascending ID order, then the session row, then the reservation row. Check the revision after the locks.
- Two concurrent adds cannot exceed capacity.

## 3. Interfaces and Data

All paths use `/api/v1/passenger/dining/reservations/{reservationId}`. Each body has `mutationId` and `expectedRevision`.

| Method and path | Extra request fields | Result |
|---|---|---|
| `POST …/attendees` | `attendeeIds` (1 to 20, R-04 Decision 1) | `200 { reservation }` |
| `POST …/attendees/{passengerId}/remove` | — | `200 { reservation }` |
| `POST …/cancel` | — | `200 { reservation }` |

- `reservation` is the current `Reservation`, or null when the actor can no longer read it (the actor left).
- `{passengerId}` equal to the actor means leave.
- A cancelled reservation stays readable for its manager and for the attendees that were active at cancellation (R-03 Decision 7).
- Migration `V11` only if the history `action` check needs the new values.

### Frontend (mock 3.3, 3.4, 5.1–5.8)

- Deadline lines: "Add people until HH:mm, when booking closes" and "Leave, remove, transfer or cancel until HH:mm, when <meal> starts". After booking closes: "Adding people closed at HH:mm, when booking closed". After the start: "<Meal> started at HH:mm. The reservation can no longer change." and no actions.
- Manager actions: "Add people" (primary), "Transfer management", and "Cancel reservation" (text action, last). Each attendee row has "Remove", and the manager's own row has "Leave".
- An adult attendee who is not the manager sees "You can leave until HH:mm, when <meal> starts" and "Leave this <meal>". A minor sees no actions.
- Add people (mock 5.1): the R-04 picker. People already on the reservation are checked and locked, with "On this reservation". The button says "Add N seat(s)".
- Confirmations: remove (5.2) "Remove <Name> from this <meal>?" and "Their seat is released for other passengers." (the system stores no pronouns); manager leave with successor (5.3); last adult (5.4) "Leave and cancel" naming each person who loses a seat; cancel (5.5) "All N seats are released: …. You cannot undo this."; last attendee (5.8).
- After cancel, the page returns to Dining (R-07 changes this to Managed) and shows "Reservation cancelled.". After a leave, the page returns to Dining and shows "You left this <meal>.".
- A cancelled reservation page shows the pill "Cancelled" and no actions.

## 4. Failure and Consistency Rules

See Decision 7. A failure saves nothing. The unique partial index stays the final duplicate guard.

## 5. Acceptance Checks

1. The manager adds Ben before booking closes. After booking closes, add returns `ADD_CLOSED`. Remove and cancel still work until the start.
2. The manager removes Gus. Gus's seat is free again. History has `REMOVE`.
3. Faye (adult attendee) leaves. Gus (minor) gets `ADULT_REQUIRED`. Faye cannot remove Gus (`NOT_MANAGER`).
4. Ada (creator, manager) leaves a reservation with Faye and Gus. Faye becomes manager. Gus keeps the seat.
5. Faye is manager, Ada is creator and attendee. Faye leaves. Ada becomes manager (creator first).
6. Ada leaves a reservation with Gus only. The reservation is cancelled and Gus loses the seat. The preview names Gus first.
7. A manager who does not attend removes the last attendee. The reservation is cancelled.
8. Cancel frees all seats, keeps all rows, and the reservation stays readable.
9. After the start, every action returns `CHANGE_CLOSED`.
10. Two concurrent adds for the last seat: one succeeds.
11. A stale revision returns `REVISION_CONFLICT`.
