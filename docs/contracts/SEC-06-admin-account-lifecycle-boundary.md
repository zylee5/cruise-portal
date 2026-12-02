# SEC-06 — Administrative account lifecycle boundary and operator CLI status controls

**Status:** Approved
**Date:** 2026-12-02
**Sources:** [PRD v1.2 §§15.1–15.7, 16.6](../PRD_v1.2.md), [TDD v0.17 §§2.1–2.3, 6](../TDD_v0.17.md), [F-06 contract](F-06-manual-staff-account-management.md), [OPS-01 contract](OPS-01-staff-operator-cli.md), [F-10 contract](F-10-cloud-deployment.md).
**Approval:** Approved by the developer in chat on 2 December 2026. Task-completion approval remains separate.

## 1. Scope

SEC-06 closes vertical privilege escalation and peer-administrator takeover through web-API password recovery and status changes, makes the server-side operator CLI the sole authority for administrative account lifecycle actions, fixes the last-administrator credential check, and fixes authorization-before-demo-guard ordering across staff administration services.

Delivered:

- Web-API refusal of `POST /api/v1/staff/accounts/{staffId}/recovery` and `POST /api/v1/staff/accounts/{staffId}/status` whenever the target account holds one or more ship-wide administrative permissions (`staff_admin_permission`).
- Two new operator CLI subcommands in `OPS-01`: `cli disable <STAFF_ID> <REASON>` and `cli reactivate <STAFF_ID>`.
- Flyway migration `V19__staff_operator_status_audit.sql` allowing `staff_status_change.changed_by` to be `NULL` for operator CLI actions and extending `audit_event`'s `audit_combination` check constraint for `STAFF_OPERATOR_DISABLE` and `STAFF_OPERATOR_REACTIVATE`.
- Staff Portal UI update in `StaffAccounts.tsx` hiding disable, reactivate, and password-recovery buttons for administrative accounts using the existing `Account controls` note pattern, and displaying `"Operator CLI"` when `lastStatusChange.changedBy` is `null`.
- Last-administrator query fix (`SEC-26`): require `staff_credential.kind = 'PERMANENT'` in `countActiveAccountAdministrators()` so `ACTIVE` accounts with expired or unactivated temporary credentials are not counted as usable administrators.
- Authorization-ordering fix (`SEC-32`): evaluate RBAC permission checks before `DemoAccountGuard` in `StaffAccountService`, `VenueRoleService`, and `AssignmentService`.

Out of scope:

- Out-of-band credential delivery or dual-custody approval for ordinary (non-administrative) crew password resets (deferred to Phase 2; ordinary crew recovery via `staff.accounts.manage` remains documented as an in-person custodian workflow in Phase 1).
- Changes to administrative identity editing (`PUT /accounts/{staffId}/identity`) or venue assignment management.
- Operator CLI audit history table for individual granted/revoked permission names (`SEC-18`, tracked separately).

## 2. Feature Decisions

The developer selected these options during review on 2 December 2026. Explicit contract approval authorizes implementation.

1. **Web-API boundary for administrative accounts (amends F-06):**
   - `StaffAccountService.issueRecovery` and `StaffAccountService.changeStatus` refuse any target account that holds one or more rows in `staff_admin_permission` (`!authorization.administrativePermissions(account.id()).isEmpty()`).
   - Refusal returns HTTP `403` with error code `ACCESS_DENIED` and records a `DENIED` row in `audit_event` (`STAFF_RECOVERY_ISSUE` or `STAFF_ACCOUNT_STATUS_CHANGE`).
   - Non-administrative crew accounts (including all five seeded demo practice accounts) keep existing web-API disable, reactivate, and recovery behavior unchanged.
2. **Operator CLI `disable` and `reactivate` subcommands (amends OPS-01):**
   - `cli disable <STAFF_ID> <REASON>` disables a `PENDING_ACTIVATION` or `ACTIVE` staff account (including `demo_guarded = true` accounts when `DEMO_ACCOUNT_GUARD=on`).
     - Validates `<REASON>` using the existing F-06 rule (`1–500` Unicode code points, non-blank, no control characters `U+0001–U+001F` or `U+007F–U+009F`).
     - Rejects unknown, `DISABLED`, or `ARCHIVED` accounts.
     - Refuses to disable the last usable `ACTIVE` permanent-credential account holding `staff.accounts.manage`.
     - Updates `staff_account.state` to `DISABLED`, inserts an immutable `staff_status_change` row with `changed_by = NULL`, revokes all active Spring sessions for the account, increments `staff_account.revision`, and appends `STAFF_OPERATOR_DISABLE` to `audit_event`.
   - `cli reactivate <STAFF_ID>` reactivates a `DISABLED` staff account (including `demo_guarded = true`).
     - Rejects unknown, `ACTIVE`, `PENDING_ACTIVATION`, or `ARCHIVED` accounts.
     - Restores state to `ACTIVE` if `activated_at IS NOT NULL`, or `PENDING_ACTIVATION` if `activated_at IS NULL`, preserving existing permissions and credentials.
     - Inserts an immutable `staff_status_change` row with `reason = NULL` and `changed_by = NULL`, revokes any residual sessions, increments `staff_account.revision`, and appends `STAFF_OPERATOR_REACTIVATE` to `audit_event`.
3. **Staff Portal display (`StaffAccounts.tsx`):**
   - Under `Account controls`, when `!own` and `account.administrativePermissions.length > 0`, show the existing `empty-note` pattern instead of action buttons: `"This account holds administrative permissions. Use the operator CLI to disable, reactivate, or reset its password."`
   - Under `Last status change`, when `account.lastStatusChange.changedBy` is `null`, display `"Operator CLI"` as the actor.
4. **Usable last-administrator safeguard (`SEC-26`):**
   - `StaffOperatorRepository.countActiveAccountAdministrators()` and `StaffAccountRepository.countActiveAccountAdministrators()` join `staff_credential c ON c.staff_account_id = a.id` and require `a.state = 'ACTIVE' AND c.kind = 'PERMANENT'` alongside `permission = 'staff.accounts.manage'`.
   - Applies to `cli revoke-admin` and `cli disable`.
5. **Authorize before `DemoAccountGuard` (`SEC-32`):**
   - Move `requireManage`, `hasAdministrativePermission`, and `requireRoleManage` ahead of `refuseGuardedAccountChange` and `refuseGuardedRoleChange` across `StaffAccountService` (`changeIdentity`, `changeStatus`, `issueRecovery`), `AssignmentService` (`replaceAll`, `changeSingle`), and `VenueRoleService` (`change`, `delete`).
   - Unauthorized callers always receive `403 ACCESS_DENIED` and log the normal `DENIED` audit event without probing target `demo_guarded` state.

## 3. Interfaces and Data

### CLI commands

| Command | Arguments | Success output (stdout) | Key rejections (stderr, exit `1`) |
|---|---|---|---|
| `cli disable` | `<STAFF_ID> <REASON>` | Confirmation naming `<STAFF_ID>`, new state `DISABLED`, and that sessions ended | Unknown, `DISABLED`, or `ARCHIVED` account; invalid reason; last usable `ACTIVE` permanent `staff.accounts.manage` administrator |
| `cli reactivate` | `<STAFF_ID>` | Confirmation naming `<STAFF_ID>` and restored state (`ACTIVE` or `PENDING_ACTIVATION`) | Unknown, `ACTIVE`, `PENDING_ACTIVATION`, or `ARCHIVED` account |

### Database migration (`V19__staff_operator_status_audit.sql`)

- `ALTER TABLE staff_status_change ALTER COLUMN changed_by DROP NOT NULL;`
  - Preserves `staff_status_actor_fk` (`REFERENCES staff_account(id) ON DELETE NO ACTION`) for non-null staff actors and preserves `staff_status_transition` and `staff_status_change_immutable`.
- Extend `audit_event`'s `audit_combination` check constraint (incremental `DO $$` pattern from `V18`) to allow:
  - Actions: `STAFF_OPERATOR_DISABLE`, `STAFF_OPERATOR_REACTIVATE`.
  - Required values: `target_type = 'STAFF_ACCOUNT'`, `target_id IS NOT NULL`, `actor_account_id IS NULL`, `outcome = 'SUCCESS'`, `reason_code IS NULL`.

### Backend query adjustment

- Update `StaffAccountRepository.findLatestStatusChange` from `JOIN staff_account a ON a.id = s.changed_by` to `LEFT JOIN staff_account a ON a.id = s.changed_by` so operator CLI status changes remain visible on the staff account detail view with `changedBy = null`.

## 4. Failure and Consistency Rules

- Every CLI command runs in one database transaction under `pg_advisory_xact_lock(6006, 1)` before locking `staff_account FOR UPDATE`. Any validation or constraint failure rolls back all changes.
- In `StaffAccountService.changeStatus` and `issueRecovery`, check order is:
  1. `requireManage` (permission check).
  2. `refuseGuardedAccountChange` (demo guard).
  3. Idempotency replay check and row lock.
  4. Account existence / state / revision / self-check / administrative-target check (checking administrative permissions inside the lock so concurrent `grant-admin` cannot race with recovery/status change).
- Error messages, logs, and audit events never contain plaintext credentials or decrypted identity fields.

## 5. Acceptance Checks

1. A staff administrator holding `staff.accounts.manage` (alone or with other admin permissions) receives `403` when calling `POST /accounts/{staffId}/recovery` or `POST /accounts/{staffId}/status` targeting any account holding any `staff_admin_permission`, with a `DENIED` audit row and no credential/state mutation.
2. Web-API disable, reactivate, and recovery continue to succeed on non-administrative accounts (including demo practice accounts).
3. `cli disable <STAFF_ID> <REASON>` disables `ACTIVE` and `PENDING_ACTIVATION` accounts (including `demo_guarded=true`), revokes sessions, writes `staff_status_change` (`changed_by IS NULL`) and `STAFF_OPERATOR_DISABLE`, and fails on invalid reason, `DISABLED`/`ARCHIVED` accounts, or the last usable permanent `staff.accounts.manage` admin.
4. `cli reactivate <STAFF_ID>` restores `DISABLED` accounts to `ACTIVE` (if previously activated) or `PENDING_ACTIVATION` (if never activated), writes `staff_status_change` (`changed_by IS NULL`, `reason IS NULL`) and `STAFF_OPERATOR_REACTIVATE`, and preserves permissions.
5. `cli revoke-admin` and `cli disable` refuse to remove/disable the last `ACTIVE` permanent-credential `staff.accounts.manage` administrator even when another `ACTIVE` administrator exists with an expired or unactivated `TEMPORARY` credential.
6. With `DEMO_ACCOUNT_GUARD=on`, a staff account without the required administrative permission calling `changeIdentity`, `changeStatus`, `issueRecovery`, `VenueRoleService`, or `AssignmentService` against a guarded target receives `403 ACCESS_DENIED` (not `DEMO_ACCOUNT_PROTECTED`).
7. Staff account detail API and `StaffAccounts.tsx` display `"Operator CLI"` for operator-initiated status changes and show the `Account controls` CLI note instead of action buttons for administrative accounts.
8. `MigrationTests`, `ModuleArchitectureTests`, `StaffOperatorCliTests`, `StaffAccountManagementTests`, `DemoAccountGuardTests`, and frontend `StaffAccounts.test.tsx` pass.
