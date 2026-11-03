# F-04 — Fictional ship, voyage, and passenger data

**Status:** Approved by the developer on 3 November 2026.

**Date:** 3 November 2026

**Task:** [F-04](../IMPLEMENTATION_PLAN_Phase1.md#f-04--establish-fictional-ship-voyage-and-passenger-data)

## Authority and scope

This contract follows [PRD v1.2 §§3 and 22.1](../PRD_v1.2.md) and [TDD v0.17 §§2, 3.1, and 8.1](../TDD_v0.17.md).
The approved [Phase 1 plan](../IMPLEMENTATION_PLAN_Phase1.md) controls execution and review gates.
The developer approved the schema choices below on 3 November 2026.

F-04 adds database structure and fictional fixtures for the first dining workflow.
Voyage owns ships, voyages, and permanent cabins. Passenger owns booking groups, passengers, and cabin assignments.
F-04 adds no HTTP endpoints, frontend screens, authentication, reservation operations, or movement workflows.
Other modules must continue to use owner-provided Java APIs when later tasks introduce cross-module queries.

## Schema

Use one `public` schema. Each table has an `id uuid` primary key with default `uuidv7()`.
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

Within one transaction, allocate the primary passenger UUID, insert the group, and insert its passengers.
Enforce primary-passenger membership at commit. Reject a missing primary passenger or a primary passenger from another group.
An invalid transaction must leave no partial group or passenger records.

Derive each passenger's voyage through the booking group. Do not add a direct voyage column to the passenger table.
References use exact, case-sensitive comparison in F-04. No booking-reference parser or login normalization belongs to this task.

### Participation and physical location

The Phase 1 fields represent participation and location independently.
`participation_active = true` represents continuing voyage participation. `onboard = true` represents physical presence aboard.
Neither field changes the other field. Voyage status also remains independent.
An active participant can be ashore. An inactive participant is ineligible for participation-dependent reservations.

These values do not define the complete reservation eligibility calculation.
F-04 must not calculate adult status or decide whether an ashore passenger can reserve.
The adult threshold and age reference date remain open product decisions in PRD §23.
Detailed movement states, boarding confirmation, early disembarkation, and transitions remain Phase 2 work.

### Cabin assignment history

An assignment is active when `ended_at IS NULL`.
A partial unique index on `passenger_id` must reject two active assignments, including concurrent inserts.
Permit multiple passengers in one cabin and passengers from one group in different cabins.
Do not constrain earlier closed assignments to a cabin's current occupants.

The singleton ship and foreign keys ensure each assignment's cabin belongs to the passenger voyage's ship.
Verify that invariant through the passenger-to-group-to-voyage relationship.
Do not add redundant voyage or ship columns to assignments.

For fixture transfers, close the earlier assignment and insert the new assignment in one transaction.
Keep the earlier row. A failed replacement must roll back both changes.
F-04 exposes no assignment deletion or correction operation. A later operational feature must define its own history and audit contract.

## Migrations and fictional fixtures

Keep the completed V1 migration unchanged. Add `V2__create_voyage_and_passenger_foundation.sql` for the approved schema.
Add foreign keys for the circular group relationship after both tables exist.
Do not insert fictional records in production migrations.

Put reusable fixtures under `backend/src/test/resources/fixtures/`.
Use the same fixture source for disposable database tests and an explicit Docker-based local fixture loader.
Do not copy fixtures into main resources or the runtime image.
The loader must require the local Compose database and refuse a nonempty foundation dataset.
It must load all fixtures in one transaction. It must not run automatically at backend startup.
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

## Implementation verification

Run database tests against disposable PostgreSQL 18 through Docker Compose.
Verify migration application, repeat startup, rollback, and checksum protection.
Update existing migration tests for the new business tables and migration count.
Move their intentionally invalid migration after the latest real migration so the rollback test remains meaningful.

Verify these cases with actual database writes:

1. Accept the fictional dataset and verify all fixture variations.
2. Reject a second ship, orphan references, duplicate booking references, and duplicate cabin labels within the ship.
3. Reject invalid voyage dates, unsupported voyage status, blank required text, and invalid assignment intervals.
4. Reject a missing primary passenger at commit and a primary passenger from another group.
5. Reject concurrent active assignments for one passenger. Accept shared cabins and split groups.
6. Preserve the earlier assignment after a transfer. Roll back a transfer when its replacement fails.
7. Verify independent participation and location values and passengers on distinct voyages.
8. Verify the default runtime database contains schema only and the runtime artifact contains no fixtures.
9. Verify explicit local loading, refusal of a nonempty dataset, and rollback after fixture failure.

Run module-boundary verification and the applicable existing CI verification after implementation.
Record executed commands, counts, failures, and manual local-loading steps in the F-04 completion report.
This contract specifies verification requirements. The task report records actual results.

## Approval record

The developer approved this contract and authorized implementation on 3 November 2026.
Approval includes the schema, minimal Phase 1 state representation, constraints, and local/test fixture mechanism.
Contract approval authorizes F-04 implementation only. Task completion still requires a separate result review before commit or publication.
