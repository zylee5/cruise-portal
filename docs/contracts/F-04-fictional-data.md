# F-04 — Fictional ship, voyage, and passenger data

**Status:** Approved
**Date:** 3 November 2026
**Sources:** [PRD v1.2 §§3, 22.1](../PRD_v1.2.md), [TDD v0.17 §§2–3, 8.1](../TDD_v0.17.md),
[Phase 1 plan F-04](../IMPLEMENTATION_PLAN_Phase1.md#f-04--establish-fictional-ship-voyage-and-passenger-data).
**Approval:** Developer approved the schema, Phase 1 state fields, constraints, and local/test fixture mechanism on 3 November 2026.
Task completion approval is separate. Follow [AGENTS.md](../../AGENTS.md#task-branches-and-automatic-merging) for review and publication.

## 1. Scope

F-04 adds database structure and fictional fixtures for the first dining workflow.
Voyage owns ships, voyages, and permanent cabins. Passenger owns booking groups, passengers, and cabin assignments.
F-04 adds no HTTP endpoints, frontend screens, authentication, reservation operations, or movement workflows.
Cross-module access follows [TDD §2](../TDD_v0.17.md#2-backend-modules).

## 2. Feature Decisions

### Participation and physical location

The Phase 1 fields represent participation and location independently.
`participation_active = true` represents continuing voyage participation. `onboard = true` represents physical presence aboard.
Neither field changes the other field. Voyage status also remains independent.
An active participant can be ashore. An inactive participant is ineligible for participation-dependent reservations.

These values do not define the complete reservation eligibility calculation.
F-04 must not calculate adult status or decide whether an ashore passenger can reserve.
The adult threshold and age reference date remain open product decisions in PRD §23.
Detailed movement states, boarding confirmation, early disembarkation, and transitions remain Phase 2 work.

## 3. Interfaces and Data

### Schema

Apply [TDD §3](../TDD_v0.17.md#3-data-architecture) for the schema and primary keys.
Each table below has an `id uuid` primary key with default `uuidv7()`.
Require all listed fields unless marked nullable. Use `text` for names, references, labels, and state values.
Reject empty or whitespace-only text. Use `date` for voyage dates and birth dates.
Use `timestamptz` for assignment times.

| Table | Owner | Fields beyond `id` | Constraints |
|---|---|---|---|
| `voyage_ship` | Voyage | `name`, `singleton boolean` default `true` | Require `singleton = true` and unique `singleton`. Permit at most one ship. |
| `voyage_voyage` | Voyage | `ship_id uuid`, `name`, `start_date`, `end_date`, `status`, `ship_timezone` | Foreign key to ship. Require `end_date >= start_date`. Statuses: `PLANNED`, `ACTIVE`, `COMPLETED`. |
| `voyage_cabin` | Voyage | `ship_id uuid`, `label` | Foreign key to ship. Unique `(ship_id, label)`. |
| `passenger_booking_group` | Passenger | `voyage_id uuid`, `booking_reference`, `primary_passenger_id uuid` | Foreign key to voyage. Globally unique booking reference. Same-group primary-passenger constraint below. |
| `passenger_passenger` | Passenger | `booking_group_id uuid`, `given_name`, `surname`, `birth_date`, `participation_active boolean`, `onboard boolean` | Foreign key to booking group. Unique `(booking_group_id, id)` for the composite reference. |
| `passenger_cabin_assignment` | Passenger | `passenger_id uuid`, `cabin_id uuid`, `assigned_at`, nullable `ended_at` | Foreign keys to passenger and cabin. Require `ended_at > assigned_at` when present. Unique active assignment per passenger. |

Use explicit constraint names. Use `NO ACTION` for foreign-key deletion behavior. Do not add cascading deletes.
Add indexes for foreign-key lookups unless an existing index already covers the leading columns.
Add a partial index on `(cabin_id, passenger_id)` where `ended_at IS NULL` for current cabin occupants.

Store an IANA timezone name such as `Asia/Kuala_Lumpur` in `ship_timezone`.
F-04 fixtures must use a PostgreSQL-recognized timezone name. No timezone-change operation belongs to this task.
Do not add a single-active-voyage constraint, cabin capacity, age threshold, or automatic state transitions.
Currency and pricing contracts remain in their applicable later tasks.

### Booking groups and primary passengers

Add a composite foreign key from `(id, primary_passenger_id)` on the booking group.
Reference `(booking_group_id, id)` on the passenger table.
Declare this foreign key `DEFERRABLE INITIALLY DEFERRED` and keep `primary_passenger_id` non-null.

Derive each passenger's voyage through the booking group. Do not add a direct voyage column to the passenger table.
References use exact, case-sensitive comparison in F-04. No booking-reference parser or login normalization belongs to this task.

### Cabin assignment history

An assignment is active when `ended_at IS NULL`.
A partial unique index on `passenger_id` must reject two active assignments, including concurrent inserts.
Permit multiple passengers in one cabin and passengers from one group in different cabins.
Do not constrain earlier closed assignments to a cabin's current occupants.

The singleton ship and foreign keys ensure each assignment's cabin belongs to the passenger voyage's ship.
Check that invariant through the passenger-to-group-to-voyage relationship.
Do not add redundant voyage or ship columns to assignments.

### Migrations and fictional fixtures

Use `V2__create_voyage_and_passenger_foundation.sql` for this schema. Keep V1 unchanged.
Add foreign keys for the circular group relationship after both tables exist.
Do not insert fictional records in production migrations.

Put reusable fixtures under `backend/src/test/resources/fixtures/`.
Use the same fixture source for disposable database tests and an explicit Docker-based local fixture loader.
Do not copy fixtures into main resources or the runtime image.
The loader must require the local Compose database and refuse a nonempty foundation dataset.
It must not run automatically at backend startup.
It must use existing authorized local database credentials without printing their values.
This contract does not authorize new credential generation.

| Fixture | Required variation |
|---|---|
| One ship and at least two voyages | Separate voyage records and PostgreSQL-recognized timezone context. |
| At least two multi-passenger booking groups | Globally distinct references, same-group primary passengers, and voyage-specific passenger identities. |
| Active onboard passenger | `participation_active = true`, `onboard = true`. |
| Active ashore passenger | `participation_active = true`, `onboard = false`. |
| Ineligible passenger | `participation_active = false`, `onboard = false`. No eligibility effect on other group members. |
| Shared and split cabins | Two passengers share a cabin. One group spans cabins. |
| Cabin history | A passenger has a closed earlier assignment and a different active assignment. Include a passenger without an active assignment. |

Use clearly fictional names and fixed dates. Do not add identity documents or real personal data.
Passenger PIN hashes and activated credentials belong to F-09, where the authentication contract defines their protection.
F-04 does not create placeholder credentials or a credential bypass.
Cloud demonstration fixtures, if required later, need an explicit deployment mechanism outside this local/test-only loader.

## 4. Failure and Consistency Rules

Within one transaction, allocate the primary passenger UUID, insert the group, and insert its passengers.
Enforce primary-passenger membership at commit. Reject a missing primary passenger or a primary passenger from another group.
An invalid transaction must leave no partial group or passenger records.

For fixture transfers, close the earlier assignment and insert the new assignment in one transaction.
Keep the earlier row. A failed replacement must roll back both changes.
F-04 exposes no assignment deletion or correction operation. A later operational feature must define its own history and audit contract.

Load all fictional fixtures in one transaction. A failed load must leave no partial fixture records.

## 5. Acceptance Checks

Run database tests against disposable PostgreSQL 18 through Docker Compose.
Check migration application, repeat startup, rollback, and checksum protection.
Update existing migration tests for the new business tables and migration count.
Move their intentionally invalid migration after the latest real migration so the rollback test remains meaningful.

Check these cases with actual database writes:

1. Accept the fictional dataset and check all fixture variations.
2. Reject a second ship, orphan references, duplicate booking references, and duplicate cabin labels within the ship.
3. Reject invalid voyage dates, unsupported voyage status, blank required text, and invalid assignment intervals.
4. Reject a missing primary passenger at commit and a primary passenger from another group.
5. Reject concurrent active assignments for one passenger. Accept shared cabins and split groups.
6. Preserve the earlier assignment after a transfer. Roll back a transfer when its replacement fails.
7. Check independent participation and location values and passengers on distinct voyages.
8. Check the default runtime database contains schema only and the runtime artifact contains no fixtures.
9. Check explicit local loading, refusal of a nonempty dataset, and rollback after fixture failure.

Run module-boundary verification and applicable [local checks](../../README.md#run-checks-locally).
Record executed verification and implementation history in the [F-04 report](../reviews/F-04.md).
