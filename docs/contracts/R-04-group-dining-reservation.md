# R-04 — Create a group dining reservation

**Status:** Approved
**Date:** 2026-11-10
**Sources:** [PRD v1.2 §§7.3, 8.2, 8.4](../PRD_v1.2.md), [TDD v0.17 §§3.2, 4.1, 5](../TDD_v0.17.md), [Phase 1 plan R-04](../IMPLEMENTATION_PLAN_Phase1.md#r-04--create-a-group-dining-reservation), [R-03 contract](R-03-individual-dining-reservation.md), [passenger dining mock](../design/R-02-R-07-dining-mockup/index.html) frames 2.3–2.5.
**Approval:** The developer told Claude in chat on 10 November 2026 to approve the necessary documents for R-02 to R-07 on the developer's behalf. Claude approved this contract on 10 November 2026 under that instruction. Task completion approval stays separate.
**Amendment 1 (approved, 11 November 2026):** The developer selected grouped `DINING_LIMIT` lines in chat on 11 November 2026 (R-07.3). §3 records the new wording. It replaces the rule of one line for each person.

## 1. Scope

R-04 delivers:

- `POST /dining/reservations` with one or more attendees from the actor's booking group.
- A reservation without the actor as an attendee: the actor is the manager only.
- A read route for the people that the actor can choose.
- The group picker in the Reserve sheet, and the per-person errors.

R-04 does not change the R-03 locks, limits, capacity rule, retry rule, or data model.

## 2. Feature Decisions

### Decision 1 — Attendees

- `attendeeIds` holds 1 to 20 distinct passenger IDs. A duplicate ID or an empty list returns `400 INVALID_REQUEST` with field `attendeeIds`.
- The actor can be in the list or not. The actor stays the creator and the manager (PRD §8.2).
- Each attendee must be in the actor's booking group and be eligible (PRD §8.2). An attendee can be a minor. A reservation can hold only minor attendees.
- A passenger outside the group, or an ineligible passenger, makes the complete request fail with `409 ATTENDEE_NOT_ELIGIBLE`. Each entry has `reason`: `NOT_IN_GROUP` or `NOT_ELIGIBLE`.
- The server checks eligibility first, then the dining limits (R-03 Decision 3), then capacity. The response holds all failing attendees of the first failing check.

### Decision 2 — The people that the actor can choose

- The route returns the members of the actor's booking group who are eligible now. A member with ended participation is absent (mock 2.3).
- Each member has `minor` and `onboard`. `onboard: false` shows "Ashore now" as information only.
- The actor is first. Other members follow by given name, then surname.
- The route does not return other members' reservations or dining-limit conflicts. The server reports them after submit (mock open question 2, decided: no pre-check for other people).
- The actor's own conflict comes from the R-03 `ownConflict` list field.

### Decision 3 — Result

- One reservation holds one attendee row for each selected person, in the request order. `added_order` follows the request order.
- Seats needed = the number of attendees. The manager who does not attend needs no seat.

## 3. Interfaces and Data

| Method and path | Request / result |
|---|---|
| `GET /api/v1/passenger/dining/group` | `200` `{ items: [{ passengerId, givenName, surname, minor, onboard, viewer }] }` |
| `POST /api/v1/passenger/dining/reservations` | R-03 request. `attendeeIds` follows Decision 1. |

- Only an eligible adult can read the group route. A minor gets `403 ADULT_REQUIRED`.
- No migration.

### Frontend

- The Reserve sheet lists the group (mock 2.3) under "Who is coming?" with the hint "Choose from your booking group.". The actor's row says "You" and is checked by default. A minor row says "Minor". An ashore row says "Ashore now".
- The actor can clear their own box to reserve for others only.
- The total and the button show the number of selected people: "Reserve 3 seats". With no selection, the button is disabled.
- When the actor has an `ownConflict`, the actor's row is unchecked, disabled, and shows the reason (mock 2.4).
- `DINING_LIMIT` (mock 2.4, Amendment 1): "Nothing was reserved.", then one line for each different conflict. The line names all the people who have that conflict: "You, Faye and Gus have a reservation at that time, at 18:00, Fictional Coral Dining." Then one instruction:
  - When some selected people have no conflict: "Clear <Name> to reserve for the others." for one person ("Clear yourself" for the actor), or "Clear them to reserve for the others." for two or more people.
  - When every selected person has a conflict: "Choose people who are free at that time."
  - A sheet that offers only the actor shows no instruction.
  Each failing row shows its reason, for example "Has a dinner reservation at 18:30, Fictional Harbor Grill". The picker stays, so the passenger can clear people and try again with a new `mutationId`.
- `ATTENDEE_NOT_ELIGIBLE` (mock 2.6): the sheet drops the picker and offers "Back to dining".
- The result sheet lists each attendee under Seats and adds a Manager row.

## 4. Failure and Consistency Rules

- Lock every attendee with the R-03 advisory locks in ascending ID order, then lock the session.
- One failing attendee rejects the complete request. Nothing is saved.

## 5. Acceptance Checks

1. Ada reserves for Ada, Faye, and Gus. One reservation has three attendee rows. Ada is creator and manager.
2. Ada reserves for Faye and Gus only. Ada is manager and not an attendee. Ada does not get a seat.
3. Ada reserves for Ben while Ben is ashore. The request succeeds.
4. A passenger from another group returns `ATTENDEE_NOT_ELIGIBLE` with `NOT_IN_GROUP`. Cy (participation ended) returns `NOT_ELIGIBLE`. Nothing is saved.
5. Faye has a dinner on the same date. Ada, Faye, and Gus at another complimentary dinner returns `DINING_LIMIT` for Faye only. Nothing is saved.
6. Three people with two seats left return `NOT_ENOUGH_SEATS` with `seatsLeft: 2`.
7. The group route returns eligible members only, with `minor` and `onboard`. A minor gets `403`.
8. Browser: Ada reserves for herself and Gus, and the result lists both.
