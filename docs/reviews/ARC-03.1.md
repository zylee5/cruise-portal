# ARC-03.1 — Reservation service names

**Status** — Approved

## Summary

**ARC-03.1 (Claude Code).** On 28 November 2026 the developer selected the service names `<Capability>CommandService` and `<Capability>QueryService` for a capability that has different read and write rules. TDD §2.2 now records the naming rule for controllers, services and repositories. The developer also selected a data rule for HTTP records, domain records and errors, and a review line in each later ARC task instead of an automated check. The reservation services from ARC-03 use the new names. HTTP behavior does not change.

## Changes made

- [TDD_v0.17.md](../TDD_v0.17.md) §2.2: new naming decision for controllers, services and repositories. New data decision for HTTP records, services, domain records and the shared error body. Exception 1 routes are exempt from it.
- [IMPLEMENTATION_PLAN_Phase1.md](../IMPLEMENTATION_PLAN_Phase1.md): the transition rule. Existing code follows the naming and data rules when a task extracts or moves its capability, validation errors keep the current `fields` response, and each combined task from ARC-05 reports the result. ARC-06-ARC-08 brings the ARC-03 reservation code into compliance and decides the idempotency digest input.
- [backend-architecture-assessment.md](../design/backend-architecture-assessment.md): rule 8, the §3.2 table and the target tree use the new names. Rule 8 refers to TDD §2.2.
- [ReservationCommandService.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/ReservationCommandService.java), [ReservationQueryService.java](../../backend/src/main/java/com/cruiseportal/dining/reservation/ReservationQueryService.java): renamed from `ReservationCommands` and `ReservationViews`.
- `DiningApi`, `PassengerDiningApi`, `DiningSession` and five test files: use the new class names. Fields and variables named `views` are now `queries`.

## Automated verification

28 November 2026:

- `mvn -B verify` in the `backend-test` container, limited to `PassengerDiningReadQueryTests`, `DiningReservationConcurrencyTests`, `DiningEntry*Tests`, `DiningMenusTests`, `ModuleArchitectureTests` and `PassengerAuthenticationTests`: passed. 121 tests, 0 failures. Checkstyle passed.
- A search of `backend/src` and `docs` finds the old names only in the ARC-03-ARC-04 report.
- Required PR CI runs the full verification. This change only renames classes, so the full local suite was not run (AGENTS.md, Verification).

## Issues / review notes

- The [ARC-03-ARC-04 report](ARC-03-ARC-04.md) keeps the old names, because it records the approved result of that task.
- The passenger dining code does not follow the data rule yet. For example, the reservation write services receive the raw JSON body, `ReservationQueryService.Reservation` has a JSON annotation, and the passenger group and menu routes return a `Map`. This task changes no code for that. ARC-06-ARC-08 makes these changes, when the reservation controllers and response records exist.
