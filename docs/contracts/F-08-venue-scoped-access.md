# F-08 — Venue-scoped staff access

**Status:** Approved
**Date:** 2026-11-07
**Sources:** [PRD v1.2 §§15.3, 16, 21, 22.1](../PRD_v1.2.md), [TDD v0.17 §§2.1–2.3, 3, 3.5, 5, 6.2, 10](../TDD_v0.17.md),
[Phase 1 plan F-08](../IMPLEMENTATION_PLAN_Phase1.md#f-08--implement-venue-scoped-staff-access),
[F-05 contract](F-05-staff-authentication-audit.md), [F-06 contract](F-06-manual-staff-account-management.md), [F-07 contract](F-07-staff-sessions.md).
**Approval:** The developer approved Decisions 1–10 with the recommended option for each in chat on 7 November 2026. This approval includes the Decision 3 permission identifiers and matrix (plan gate). The developer approved the UI mock on 7 November 2026. The "Remove" button on each venue row stays a secondary button. Only the confirmation button in the dialog is red. Task-completion approval remains separate.
**Amendment:** Decision 11, bulk venue access edit. The developer chose the options, approved the UI mock, and approved the amendment in chat on 7 November 2026. The developer assigned the complete Decision 11 work, backend included, to Claude Code.
**Amendment:** Decision 12, optional venue access during account creation. The developer chose the design, approved its UI mock, and approved the amendment in chat on 7 November 2026. Decision 11 replaces the per-row "Change role" and "Remove" buttons of the first mock.
**Amendment:** Decision 13, assigned staff on the role detail page (F-08.1). The developer approved the UI mock in chat on 29 November 2026. The developer approved the amendment with option A for Decisions 13.4 to 13.8 in chat on 30 November 2026. The developer added Decision 13.10 in chat on 30 November 2026.

## 1. Scope

F-08 delivers:

- Shared venue roles. An administrator creates, changes, and deletes roles. Each role holds venue permissions.
- Venue assignments. An administrator gives a staff member one role at a restaurant or activity venue, or removes it. Assignments have no voyage and continue across voyages (PRD §§16.2, 16.5).
- An impact preview and explicit confirmation before a shared-role change (PRD §16.4).
- A public Staff & Access check that later Dining and Activity operations call for each protected venue operation.
- New administrative permissions for role management and assignment management (PRD §16.6).
- The role label in the staff user area (plan, developer decision of 5 November 2026).
- Venue assignments in the F-06 reactivation access review ([F-06 approved reactivation review](F-06-manual-staff-account-management.md#approved-reactivation-review)).

Out of scope:

- Restaurant and activity-venue management, dining sessions, and every venue operation. R-01, A-01, and later tasks add these and call the F-08 check.
- Administrative permissions for later functions: completed-voyage attendance corrections, retention, legal holds, cleanup approval, restricted records, and payment records. Their feature contracts define them (TDD §6.2).
- Session viewing and individual revocation (deferred, PRD §15.8).

Work split under `AGENTS.md`: Claude does the frontend first. Codex does the backend. Claude does integration, final verification, the report, and delivery.

### Pre-implementation baseline (7 November 2026)

- The Dining and Activity modules contain no tables, routes, or code. No restaurant or activity-venue record exists.
- `staff_admin_permission` allows only `audit.read` and `staff.accounts.manage`. Only the local setup command grants them. No screen grants them.
- `StaffAccess.requireAdministrativePermission` reads the permission from PostgreSQL at each call. A permission change therefore applies at the next check.
- TDD §2.3 lets Staff & Access call only Audit. Dining and Activity may call Staff & Access.

## 2. Feature Decisions

The developer approved the recommended option for each decision on 7 November 2026. The other options stay in this section as a record.

### Decision 1 — Venue records (blocker)

F-08 must assign staff to venues, but no venue record exists.

| Option | Rule | Effect |
|---|---|---|
| **A (recommended)** | F-08 adds minimal venue records in their owner modules: a Dining `restaurant` table and an Activity `activity_venue` table. Each has `id` and `name` only. Fictional fixtures load two restaurants and two activity venues. F-08 adds no screen or route to change them. R-01 and A-01 extend these tables. | Keeps TDD §2.1 ownership. Assignments use database foreign keys to these tables (TDD §3 permits selected cross-module foreign keys). Staff & Access does not call Dining or Activity. |
| B | Assignments store a venue type and an opaque venue UUID. No venue table exists until R-01 and A-01. | No real venue can be selected. The administrator screen for assignments cannot work until R-01. Does not fully satisfy the F-08 result. |
| C | Change the plan order. Do R-01 and A-01 venue management before F-08. | Needs a plan amendment. R-01 then has no permission to check. |

Under A, the frontend reads venue names from two read-only routes that Dining and Activity own (§3). Staff & Access returns venue IDs only, because it cannot read venue names (TDD §2.3).

### Decision 2 — Role venue type

PRD §16.5 says activity venues "use the same shared role model".

| Option | Rule |
|---|---|
| **A (recommended)** | One role table. Each role has a fixed venue type: `RESTAURANT` or `ACTIVITY_VENUE`. A role holds only permissions of its type. A role can be assigned only at a venue of its type. The type cannot change after creation. |
| B | Roles have no type. A role can hold restaurant and activity permissions. At a venue, only the permissions of that venue type apply. |

Reason for A: the impact preview and the assignment screen stay unambiguous. A role never holds a permission that has no effect at its venue.

### Decision 3 — Permission identifiers and matrix (plan gate)

Venue permissions. They apply only at a venue where the staff member has a role that holds them.

| Identifier | Venue type | PRD source | First user |
|---|---|---|---|
| `dining.reservations.access` | Restaurant | §16.3 Reservation access | R-07 |
| `dining.attendance.scan` | Restaurant | §16.3 Attendance scans | D-03, D-04 |
| `dining.menus.manage` | Restaurant | §16.3 Menu management | D-01, D-02 |
| `dining.sessions.manage` | Restaurant | §16.3 Session management | R-01 |
| `dining.late-cancellation.exception` | Restaurant | §16.3 Late cancellation exceptions | R-06 |
| `activity.sessions.manage` | Activity venue | §16.5 Session management | A-01 |
| `activity.attendance.operate` | Activity venue | §16.5 Attendance operations | A-05 |
| `activity.actual-times.confirm` | Activity venue | §16.5 Actual time confirmation | A-06 |
| `activity.attendance.correct` | Activity venue | §16.5 Applicable attendance corrections | A-06 |

Administrative permissions. They are ship-wide and never come from a venue role (PRD §16.6).

| Identifier | Status | Allows |
|---|---|---|
| `audit.read` | Existing | `GET /audit/events` |
| `staff.accounts.manage` | Existing | F-06 account routes |
| `staff.roles.manage` | New | Role list, create, preview, change, delete |
| `staff.assignments.manage` | New | Assignment read and change, venue list reads |

Matrix rules:

- A later task must name the exact permission for each protected operation in its own contract. It must not add a permission without a contract change.
- A session transfer (N-06) needs `activity.sessions.manage` at both venues (PRD §16.5).
- `staff.accounts.manage` does not imply `staff.roles.manage` or `staff.assignments.manage`. No permission implies another.
- `activity.attendance.correct` covers only corrections allowed at a venue. Completed-voyage corrections need a separate administrative permission that the A-06 contract defines.

### Decision 4 — How administrators get the new administrative permissions

| Option | Rule |
|---|---|
| **A (recommended)** | No screen grants administrative permissions in Phase 1. Extend the F-06 local setup command and the demo load. The designated demo administrator gets `staff.roles.manage` and `staff.assignments.manage` too. Audit each grant with the existing `STAFF_LOCAL_ADMIN_GRANT` action. |
| B | Add a screen and routes to grant and remove administrative permissions, under a new `staff.admin-permissions.manage` permission. Add last-holder safeguards. |

Reason for A: the PRD and plan do not ask for an administrative-permission screen. B adds new safeguard rules that the sources do not define.

### Decision 5 — Impact preview and confirmation

| Option | Rule |
|---|---|
| **A (recommended)** | The client sends the proposed role to a preview route. The server returns the affected staff, their venues, the added and removed permissions, the role `revision`, and an `impactToken`. The token is a digest of the role revision and the current assignment set of the role. The change request must include the same `expectedRevision`, `impactToken`, and `confirmed: true`. If the role or its assignments changed after the preview, the server returns `409 PREVIEW_STALE`. The client then shows a new preview. |
| B | Same flow, but check only the role revision. An assignment change after the preview does not reject the change. |

Rules for both options:

- Every role change shows a preview, including a name-only change. A role with no assignment shows "No staff affected".
- The change applies when it commits. The next permission check of each affected staff member uses it. Active sessions continue (TDD §6.2).
- Role creation needs no preview. Role deletion needs `confirmed: true` and no preview (an assigned role cannot be deleted).

### Decision 6 — Role data rules

| Item | Recommended rule |
|---|---|
| Name | 1–60 code points after trimming. No control characters. Unique within its venue type, ignoring letter case. |
| Permissions | At least one permission. Every permission must belong to the role's venue type. No duplicates. |
| Delete | Allowed only when the role has no assignment. Otherwise `409 ROLE_IN_USE` (PRD §16.4). Deletion removes the role row. Its history and audit events remain. |
| History | Keep an immutable role version (name and permission set) for each create and change. Audit events refer to the role ID and revision. |

The developer approved these values on 7 November 2026, including the minimum of one permission and the 60-character limit.

### Decision 7 — Assignment rules

| Item | Recommended rule |
|---|---|
| Cardinality | One role per staff member per venue. Unique `(staff_account_id, venue)`. Different roles at different venues are allowed. |
| Set | Set or replace the role at one venue. The role type must match the venue type. |
| Remove | Remove the role at one venue. |
| Account states | Assignments can change for `PENDING_ACTIVATION`, `ACTIVE`, and `DISABLED` accounts. Reject changes for `ARCHIVED` accounts with `409 ACCOUNT_NOT_ASSIGNABLE`. Keep existing assignments when an account changes state. |
| Effect | A `DISABLED` account cannot sign in, so its assignments give no access. Reactivation shows them in the access review. |
| Own account | An administrator can change their own assignments. Venue roles give no administrative permission, so this cannot remove administrative access. |

### Decision 8 — Venue access check for later modules

Add to the public `StaffAccess` interface:

- `VenueRef(VenueType type, UUID venueId)` record and `VenueType { RESTAURANT, ACTIVITY_VENUE }`.
- `StaffActor requireVenuePermission(VenueRef venue, String permission)`.

Rules:

- Return the actor only when the account is `ACTIVE`, the session is permanent, and the account has a role at that venue that holds the permission.
- Otherwise throw the existing access-denied exception. The route returns `403 ACCESS_DENIED`.
- Read the assignment and role from PostgreSQL at each call. Do not cache permissions in the session.
- Reject a permission identifier that is not of the venue type as a programming error.
- The caller decides whether to audit a denied venue operation. Its contract states this.

F-08 has no venue operation route. Integration tests call this interface directly.

### Decision 9 — Role label in the user area

The plan says the role replaces the Staff ID on the second line. A staff member can have several roles.

| Option | Label rule |
|---|---|
| **A (recommended)** | One distinct role name across all assignments: that name. Two or more distinct role names: "Multiple venue roles". No assignment and at least one administrative permission: "Administrator". No assignment and no administrative permission: "No venue role". |
| B | Show the role names in alphabetical order, separated by commas, truncated with an ellipsis. Same fallbacks as A. |

For both options:

- The server computes `roleLabel` and returns it from `GET /auth/session` and login. The label needs no venue names.
- A restricted session gets no `roleLabel`. The user area keeps the current Staff ID line for it.
- Keep the Staff ID accessible: put it in the user area's accessible name and in a `title` tooltip.
- The label updates at the next session read. It does not poll.

### Decision 10 — Audit

| Option | Rule |
|---|---|
| **A (recommended)** | Add these actions. Record `SUCCESS` with a null reason, or authenticated `DENIED` with `ACCESS_DENIED`, like F-06. |
| B | Audit only successful changes. |

| Action | Target type | Target ID |
|---|---|---|
| `STAFF_ROLE_CREATE` | `STAFF_ROLE` | Role UUID |
| `STAFF_ROLE_CHANGE` | `STAFF_ROLE` | Role UUID |
| `STAFF_ROLE_DELETE` | `STAFF_ROLE` | Role UUID |
| `STAFF_ROLE_IMPACT_READ` | `STAFF_ROLE` | Role UUID (the preview shows staff names) |
| `STAFF_ROLE_ASSIGNMENTS_READ` | `STAFF_ROLE` | Role UUID (Decision 13, the list shows staff names) |
| `STAFF_ASSIGNMENT_CHANGE` | `STAFF_ACCOUNT` | Staff ID |

Role list reads, venue list reads, and account assignment reads (`GET /accounts/{staffId}/assignments`) add no audit event. They show no protected identity values. Audit events never contain role names or permission lists. The role version history holds them.

### Decision 11 — Edit the venue access of one staff member in one save

The developer chose these options on 7 November 2026: all-or-nothing saving, one role selector per venue, and implementation inside F-08.

Rules:

- One request contains the complete set of venue roles that the account must have after the save. A venue that is not in the set has no role after the save.
- The server applies the complete set in one transaction. If one item fails, the server changes nothing.
- Each venue can occur only once in the set. The role type must match the venue type (Decision 7).
- A save that changes nothing returns the current list. It does not advance a revision.
- A successful save that changes something advances `assignmentRevision` by one and the account `revision` by one. The number of changed venues does not change this.
- A save records one `STAFF_ASSIGNMENT_CHANGE` event (Decision 10), not one event per venue.
- The single-venue route stays. The account page does not use it.

### Decision 12 — Optional venue access during account creation

The developer chose this design on 7 November 2026. It is a frontend change only. It uses the F-06 create route and the Decision 11 route without changes.

Rules:

- The create form shows a closed "Venue access (optional)" section only when the administrator has `staff.assignments.manage`.
- The section shows a summary: "No roles selected" or the number of selected venues. When it is open, it shows the Decision 11 venue editor without change markers. It tells the administrator that they can also set venue access later on the staff member's account page.
- The frontend first creates the account with the unchanged F-06 request. When roles are selected, it then sends one Decision 11 request with `expectedAssignmentRevision: 0`.
- If the account creation fails, the frontend sends no assignment request. The form keeps the identity values and the role choices.
- After creation, the account page shows the one-time password first, as in F-06.1. Then:
  - Roles selected and saved: the message says the number of venues. No prompt shows.
  - No roles selected: a "Set venue access" prompt shows below the password.
  - Roles selected but not saved: an error says that venue access was not saved, and the prompt shows. The editor opens with the selected roles kept where they are still valid.
- The prompt shows only on the page that opens directly after creation. It does not show on a later visit.
- An administrator without `staff.assignments.manage` sees no section and no prompt.

### Decision 13 — Assigned staff on the role detail page (F-08.1)

The [Phase 1 plan F-08.1](../IMPLEMENTATION_PLAN_Phase1.md#f-081--show-assigned-staff-on-the-role-detail-page) adds this decision. The developer approved the UI mock on 29 November 2026. The mock decided the layout, the states, and the long-value behavior. The developer removed the mock on 30 November 2026, after delivery. The delivered role page is now the reference. The developer approved option A for Decisions 13.4 to 13.8 on 30 November 2026. The other options stay as a record.

#### 13.1 to 13.3 — Approved with the mock

| Item | Rule |
|---|---|
| 13.1 Rows | One row for each staff member who has the role at one or more venues. A row shows the name, the Staff ID, the venues where the staff member has this role, and the account status. |
| 13.2 Links | A viewer with `staff.accounts.manage` can select a row to open that staff member's account page. A viewer without it sees the same rows as plain text. The account page keeps its own permission check. |
| 13.3 Account states | The list shows every account that has the role, with its status. The `assignedStaffCount` and `assignedVenueCount` values already count these accounts. |

Order: the rows are in name order, ignoring letter case, then in Staff ID order. The venues of a row are in venue-name order. When the venue names are not available, the venues are in venue-type order, then in venue ID order. The card shows all rows, with no pages and no search.

The counts move to the card heading. The venue type moves under the title. Role editing, the impact preview, deletion, and their permission rules do not change.

#### 13.4 — Read route and permission

| Option | Rule |
|---|---|
| **A (recommended)** | Add `GET /roles/{roleId}/assignments`. It needs `staff.roles.manage`, the same permission as the role detail page. |
| B | Add the same route. It accepts `staff.roles.manage` or `staff.assignments.manage`, like `GET /roles`. |

Reason for A: only `staff.roles.manage` opens the role detail page. B gives the staff list to a viewer who has no page that shows it.

#### 13.5 — Audit of the read

| Option | Rule |
|---|---|
| **A (recommended)** | Audit each read as `STAFF_ROLE_ASSIGNMENTS_READ`, target type `STAFF_ROLE`, target ID the role UUID. Record `SUCCESS`, or authenticated `DENIED` with `ACCESS_DENIED`. The event contains no name and no result. |
| B | Do not audit the read. |

Reason for A: the read returns staff names. Decision 10 audits the impact preview for this reason. F-06 audits each account-list read as `STAFF_ACCOUNT_LIST_READ`.

#### 13.6 — Venue names

Staff & Access returns venue IDs only (Decision 1). The frontend reads the venue names from `GET /dining/restaurants` and `GET /activity/venues`. These routes refuse a viewer who has `staff.roles.manage` but no venue-list access.

| Option | Rule |
|---|---|
| **A (recommended)** | Use the impact preview rule. When a venue list cannot be read, the row shows "Restaurant (name not available)" or "Activity venue (name not available)". |
| B | Widen the two venue-list routes to `staff.roles.manage`. This changes the R-01 and A-01 route permissions. |

Reason for A: the role page already uses this rule in the impact preview. B changes Dining and Activity contracts for a read-only label.

#### 13.7 — Archived accounts

No screen archives an account in Phase 1. An `ARCHIVED` account can keep an assignment (Decision 7).

| Option | Rule |
|---|---|
| **A (recommended)** | List an archived account with an "Archived" status, like the other states. The counts already include it. |
| B | Do not list an archived account. The counts then disagree with the list. |

#### 13.8 — Work split

| Option | Rule |
|---|---|
| **A (recommended)** | Claude Code does the frontend and the backend. The backend change is one read route, one audit action, and one migration. |
| B | Normal order: Claude frontend, Codex backend, Claude integration. |

#### 13.9 — Page states from the mock

- The list loads with its own request. The role form and Delete role show and work before the list loads, and when it fails.
- While the list loads, the card shows a skeleton.
- When the list fails, the card shows one Distress Red line with an alert icon: "Assigned staff could not load. Try again later." It has no retry button.
- A role with no staff shows "No staff have this role." and no count.
- The counts in the card heading come from `GET /roles`. They do not wait for the list.

#### 13.10 — Role links on the account page

- On the account page, each role name in the Venue access card is a link to that role's detail page. The link shows only when the viewer has `staff.roles.manage`. Other viewers see the role name as plain text. The role page keeps its own permission check.
- The role names in the reactivation review are plain text. The review is a dialog.
- No API changes. Each assignment already has its role ID.

## 3. Interfaces and Data

### Persistence

Final names and indexes are an implementation choice within these rules.

- Dining `restaurant` and Activity `activity_venue`: `id uuid` default `uuidv7()`, `name text` not blank, unique name. Fixture rows only in F-08 (Decision 1 A).
- `staff_role`: `id`, `venue_type`, `name`, `revision bigint`, timestamps. Unique `(venue_type, lower(name))`.
- `staff_role_permission`: `(role_id, permission)`. A check constraint limits each permission to its venue type.
- `staff_role_version`: immutable. Role ID, revision, name, permission array, actor, time. No update or delete.
- `staff_venue_assignment`: `id`, `staff_account_id`, `role_id`, `restaurant_id` nullable, `activity_venue_id` nullable. Exactly one venue column is set, and it matches the role type. Unique per staff member and venue. Foreign keys to `staff_account`, `staff_role` (`ON DELETE NO ACTION`), `restaurant`, and `activity_venue`.
- Extend the `staff_admin_permission` check with the two new administrative permissions.
- Extend the audit combination check narrowly for Decision 10.

### HTTP interfaces

All paths use `/api/v1/staff`. Writes need CSRF, a `mutationId` UUID, and, except for create, `expectedRevision`. Every route is `RENEWS` under the F-07 rule. A restricted session gets `403 PASSWORD_CHANGE_REQUIRED`.

| Method and path | Permission | Request / result |
|---|---|---|
| `GET /roles` | `staff.roles.manage` or `staff.assignments.manage` | All roles: ID, venue type, name, permissions, revision, assignment count. Includes the permission catalog by venue type. |
| `POST /roles` | `staff.roles.manage` | `venueType`, `name`, `permissions`. `201` with the role. |
| `POST /roles/{roleId}/preview` | `staff.roles.manage` | Proposed `name` and `permissions`. Returns `affected[]` (Staff ID, name, venues as type and ID), `addedPermissions`, `removedPermissions`, `revision`, `impactToken`. Changes nothing. |
| `PUT /roles/{roleId}` | `staff.roles.manage` | `name`, `permissions`, `expectedRevision`, `impactToken`, `confirmed: true`. Returns the role. |
| `POST /roles/{roleId}/delete` | `staff.roles.manage` | `expectedRevision`, `confirmed: true`. `204`. |
| `GET /accounts/{staffId}/assignments` | `staff.assignments.manage` | Assignments (venue type, venue ID, role ID, role name) and the account's `assignmentRevision`. |
| `PUT /accounts/{staffId}/assignments/{venueType}/{venueId}` | `staff.assignments.manage` | `roleId` (null removes the assignment), `expectedAssignmentRevision`. Returns the new assignment list. |
| `PUT /accounts/{staffId}/assignments` | `staff.assignments.manage` | Decision 11. `mutationId`, `expectedAssignmentRevision`, and `assignments: [{ venueType, venueId, roleId }]`, with 0–200 items. Returns the new assignment list. |
| `GET /dining/restaurants` | `staff.assignments.manage` | Owned by Dining. `{id, name}` list. R-01 can widen it. |
| `GET /activity/venues` | `staff.assignments.manage` | Owned by Activity. `{id, name}` list. A-01 can widen it. |
| `GET /roles/{roleId}/assignments` | `staff.roles.manage` | Decision 13. The staff who have the role and their venues. Changes nothing. |

Response fields that the frontend uses. The backend must return these names.

| Route | Response |
|---|---|
| `GET /roles` | `{ items: Role[] }`. `Role` = `{ id, venueType, name, permissions: string[], revision, assignedStaffCount, assignedVenueCount }`. |
| `POST /roles`, `PUT /roles/{roleId}` | One `Role`. |
| `POST /roles/{roleId}/preview` | `{ affected: [{ staffId, name, venues: [{ venueType, venueId }] }], addedPermissions, removedPermissions, revision, impactToken }`. |
| `GET` and `PUT` assignment routes | `{ items: [{ venueType, venueId, roleId, roleName }], assignmentRevision }`. |
| `GET /dining/restaurants`, `GET /activity/venues` | `{ items: [{ id, name }] }`. |
| `GET /roles/{roleId}/assignments` | `{ items: [{ staffId, name, accountState, venues: [{ venueType, venueId }] }] }`. `accountState` is `PENDING_ACTIVATION`, `ACTIVE`, `DISABLED`, or `ARCHIVED`. Items are in name order, ignoring letter case, then in Staff ID order. |

- `venueType` in a path and in a body is `RESTAURANT` or `ACTIVITY_VENUE`.
- `assignedStaffCount` counts distinct staff members. `assignedVenueCount` counts distinct venues.
- A field error uses the field names `name`, `permissions`, `venueType`, `roleId`, and `assignments` in `fields`. A repeated venue, a wrong-type role, or more than 200 items returns `400 INVALID_REQUEST` with `assignments`.

Changes to existing routes:

- `GET /auth/session` and login add `roleLabel` for a permanent session (Decision 9).
- `GET /accounts/{staffId}` adds `assignments` so the reactivation review can show them. The review replaces "No venue assignments configured." with the list, or keeps that text when the list is empty.

New errors: `404 ROLE_NOT_FOUND`, `404 VENUE_NOT_FOUND`, `409 ROLE_NAME_TAKEN`, `409 ROLE_IN_USE`, `409 PREVIEW_STALE`, `409 ACCOUNT_NOT_ASSIGNABLE`, `400 INVALID_REQUEST` with field identifiers for a wrong-type permission or role. Keep the F-06 errors `409 REVISION_CONFLICT` and `409 REQUEST_ID_REUSED`.

### Frontend

- Navigation: "Roles" for `staff.roles.manage`. A "Venue access" section on the account page for `staff.assignments.manage`. Visibility is not authorization.
- Roles page: list grouped by venue type, create form, edit form with a preview dialog that lists affected staff, venues, and added and removed permissions before "Confirm change". Delete is disabled for an assigned role, with the reason.
- Account page: a read-only list of venue roles and one "Edit venue access" button (Decision 11). The button does not show for an archived account.
- Edit venue access dialog: every restaurant and activity venue in two groups. Each venue has one selector with "No role" and the roles of its venue type. A changed venue shows "Changed from <old role>", an "Undo" action, and a stronger selector border. A count shows the number of changes. "Review changes" is disabled when nothing changed.
- Review step: "Added", "Changed" (old role to new role), and "Removed" groups. "Back" returns to the editor. "Save changes" sends one request.
- After `409 REVISION_CONFLICT`, the dialog says that someone else changed the venue access and that nothing was saved. It reloads the current roles.
- User area: `roleLabel` on the second line (Decision 9).
- Follow `DESIGN.md` and the F-06 interface patterns.

## 4. Failure and Consistency Rules

- Keep the F-06 lock order: shared staff advisory lock, session lock, then row locks. Lock roles and accounts in UUID order.
- Commit the role change, role version, receipt, and audit event together. Roll back all of them on failure. Return `503` if audit fails.
- Compute `impactToken` again after the locks. Compare it with the request.
- Delete checks for assignments under the role lock. A concurrent assignment to the role and a concurrent delete cannot both succeed. The foreign key is the last guard.
- A retry with the same `mutationId` and the same input returns the committed result. Different input returns `409 REQUEST_ID_REUSED`. Store receipts only for successful mutations, as in F-06.
- A permission or assignment change applies to the next check in every session. It does not end or change any session.
- Bulk save (Decision 11): lock the account row first, then the requested and the current roles in UUID order, then the venue rows. Check `expectedAssignmentRevision` after the account lock. Delete, change, and insert the assignments in the same transaction as the receipt and the audit event.
- Assigned staff read (Decision 13): read the role and its assignments in one transaction, without locks. Commit the `STAFF_ROLE_ASSIGNMENTS_READ` audit event before the response. Return `503` if the audit fails. A role that does not exist returns `404 ROLE_NOT_FOUND`.

## 5. Acceptance Checks

- One staff member has role X at restaurant 1 and role Y at restaurant 2. `requireVenuePermission` gives each venue its own role's permissions only.
- A check at a venue without an assignment fails. A check for a permission that the role does not hold fails. A check for a disabled account or a restricted session fails.
- A role change takes effect at the next check of an active session, with no new sign-in.
- Preview lists the correct staff, venues, and added and removed permissions. A change without `confirmed: true`, with a stale `impactToken`, or with a stale revision is rejected and changes nothing.
- Each create, change, delete, preview, and assignment change adds one audit event. A denied request adds a `DENIED` event. No event contains a role name, a permission list, or an identity value.
- Deleting an assigned role returns `409 ROLE_IN_USE`. Concurrent delete and assign leave a consistent result.
- Invalid inputs: blank or long name, duplicate name in a type, wrong-type permission, unknown permission, empty permission list, wrong-type role at a venue, unknown venue, archived account.
- Each new route needs its permission, CSRF on writes, and a permanent session. `staff.accounts.manage` alone cannot use role or assignment routes.
- Idempotent retry and `REQUEST_ID_REUSED` for role and assignment writes.
- `roleLabel` for each Decision 9 case. The Staff ID stays in the accessible name.
- Reactivation review shows assignments.
- Every new route has an F-07 classification. Spring Modulith verification passes with no new forbidden dependency.
- Regression: F-05, F-06, F-06.1–F-06.3, and F-07 tests pass.
- Bulk save (Decision 11): one save adds, changes, and removes roles at several venues. A failure on one item (unknown venue, unknown or wrong-type role, repeated venue, archived account, stale revision) changes nothing. A save with no change keeps the revisions. A successful save advances each revision by one and adds one audit event. A retry with the same `mutationId` returns the committed result.
- Bulk editor (Decision 11): the change marker, Undo, the change count, the review groups, the disabled review button with no change, and the conflict message.
- Account creation (Decision 12): the section shows only with `staff.assignments.manage`. Its summary counts the selected venues. Creation with roles sends one assignment request after creation. A failed creation sends none and keeps the choices. Each of the three outcomes shows the correct message and prompt. The prompt does not show on a later visit.
- Assigned staff (Decision 13): the route returns each staff member once, with every venue where the staff member has the role, in the specified order. A staff member with the role at two venues has one item with two venues. A role with no assignment returns an empty list. An unknown role returns `404 ROLE_NOT_FOUND`.
- Assigned staff access (Decision 13): a viewer without `staff.roles.manage` gets `403 ACCESS_DENIED`, also with `staff.assignments.manage` or `staff.accounts.manage`. A restricted session gets `403 PASSWORD_CHANGE_REQUIRED`. A read adds one `STAFF_ROLE_ASSIGNMENTS_READ` event. A denied read adds a `DENIED` event. No event contains a name or a result.
- Assigned staff page (Decision 13): rows link to the account page only for a viewer with `staff.accounts.manage`. The loading, failed, empty, and long-value states match the delivered role page. Role editing, the impact preview, and deletion pass their existing tests.

Run the applicable [local checks](../../README.md#run-checks-locally). Record actual results in the F-08 report.
