# OPS-01 — Staff operator CLI

**Status:** Approved
**Date:** 2026-12-01
**Sources:** [PRD v1.2 §§15.1–15.7, 16.6, 21](../PRD_v1.2.md), [TDD v0.17 §§2.1–2.3, 3.5, 5–6](../TDD_v0.17.md), [F-05 contract](F-05-staff-authentication-audit.md), [F-06 contract](F-06-manual-staff-account-management.md), [F-08 contract](F-08-venue-scoped-access.md), [R-01 contract](R-01-restaurants-and-dining-sessions.md), [F-10 contract](F-10-cloud-deployment.md).
**Approval:** Approved by the developer in chat on 1 December 2026. Task-completion approval remains separate.
**Amendment:** [SEC-06](SEC-06-admin-account-lifecycle-boundary.md) (approved 2 December 2026): adds `cli disable <STAFF_ID> <REASON>` and `cli reactivate <STAFF_ID>` (`V19`), makes the operator CLI the sole lifecycle authority for accounts holding administrative permissions, and requires `staff_credential.kind = 'PERMANENT'` in the last-administrator safeguard for `revoke-admin` and `disable`.

## 1. Scope

OPS-01 adds a production operator CLI to the backend runtime image for initial administrator bootstrap, administrative-permission management, and break-glass password recovery.

Delivered:

- Non-web CLI execution mode in the backend runtime artifact (`java -jar app.jar cli <subcommand> ...`) that runs without starting the HTTP server, executes one database transaction, and exits with code `0` (success) or `1` (failure).
- Four operator subcommands: `bootstrap-admin`, `grant-admin`, `revoke-admin`, and `reset-password`.
- Flyway migration `V18__staff_operator_cli_audit.sql` extending `audit_event`'s `audit_combination` check constraint for null-actor operator actions.
- Local wrapper script `tools/local/staff-cli.sh` replacing `tools/local/reset-staff-password.sh`, and removal of the `STAFF_RESET_ID` password-reset branch from `StaffFixtureLoader`.
- Demo server wrapper script `infra/demo/server/staff-cli.sh`, shipped to `/opt/cruise-portal/staff-cli.sh` (mode `0500`) by `infra/demo/server/send-deploy.sh` and verified in `tests/deploy/server-deploy.test.sh`.
- Updated [README.md](../../README.md) documenting CLI usage for local and demo environments and listing all valid administrative permissions.

Out of scope:

- Staff Portal UI or HTTP endpoints to grant or revoke administrative permissions (administrative permissions remain read-only in the Staff Portal).
- Web setup wizards, OIDC/SSO integration, email/SMS credential delivery, or dual-custody approval flows.
- Changes to `DemoSeeder`, `tools/local/load-demo-data.sh`, `infra/demo/server/reset-demo.sh`, `dev-panel`, or CI `staff-loader` fixture loading.

## 2. Feature Decisions

The developer selected these options during pre-contract review on 1 December 2026. Explicit contract approval authorizes implementation.

1. **Ownership of administrative permissions (Option A):** The operator CLI owns Day-0 bootstrap and all `staff_admin_permission` grants and revokes. The Staff Portal keeps administrative permissions read-only.
2. **Initial permissions for `bootstrap-admin`:** Grant all five approved administrative permissions: `audit.read`, `staff.accounts.manage`, `staff.roles.manage`, `staff.assignments.manage`, and `dining.restaurants.manage`.
3. **Bootstrap guard:** `bootstrap-admin` refuses to run if any staff account in state `ACTIVE` or `PENDING_ACTIVATION` already holds `staff.accounts.manage`. If an initial administrator loses or expires their temporary password before activating, the operator uses `reset-password`.
4. **Identity input for `bootstrap-admin`:** Read identity fields interactively from standard input (never from command-line arguments, so personal identity data does not appear in process lists or shell history). Prompt for: full name, date of birth (`YYYY-MM-DD`), document type (`PASSPORT` or `NATIONAL_ID`), issuing country (ISO 3166-1 alpha-2), document number, and expiration date (`YYYY-MM-DD`, required for `PASSPORT`, optional for `NATIONAL_ID`). Validate and encrypt using `StaffIdentityProtection` (F-06 rules). Reject duplicate identities without override.
5. **Account state for `bootstrap-admin`:** Create the account in state `PENDING_ACTIVATION` with a server-generated 20-character temporary password (`XXXXX-XXXXX-XXXXX-XXXXX`, 24-hour expiry, F-06.1 rules). Print the Staff ID and temporary password once to standard output. The administrator activates the account by setting a permanent password at first sign-in.
6. **Initial identity attribution:** Set `staff_identity_version.changed_by` to the bootstrapped account's own UUID (satisfying the `staff_identity_actor_fk` constraint without relaxing existing schema rules).
7. **`reset-password` scope:** Accept any existing staff account in state `PENDING_ACTIVATION`, `ACTIVE`, or `DISABLED` (matching F-06.1). Reject unknown or `ARCHIVED` accounts. Preserve account state, replace the credential with a generated 24-hour temporary password, revoke all active Spring sessions for that account, increment `staff_account.revision`, and print the temporary password once.
8. **`DEMO_ACCOUNT_GUARD` behavior:** Operator CLI commands represent server-operator actions and are not blocked by `DEMO_ACCOUNT_GUARD=on`.
9. **Wrapper scripts and retirement of `reset-staff-password.sh`:**
   - Local: add `tools/local/staff-cli.sh` invoking `docker compose run --rm --no-deps backend cli "$@"`. Delete `tools/local/reset-staff-password.sh` and remove the `STAFF_RESET_ID` path from `StaffFixtureLoader`.
   - Demo server: add `infra/demo/server/staff-cli.sh` invoking `docker compose --env-file /opt/cruise-portal/demo.env -f /opt/cruise-portal/compose.yaml run --rm --no-deps backend cli "$@"`. Ship it with mode `0500` in `infra/demo/server/send-deploy.sh`.
   - Both wrappers pass `-T` only when standard input is not a terminal, so interactive prompts work in a terminal and piped input works in automated checks.

## 3. Interfaces and Data

### CLI commands

| Command | Arguments / Input | Success output (stdout) | Key rejections (stderr, exit `1`) |
|---|---|---|---|
| `cli bootstrap-admin` | No positional args; interactive prompts on stdin | `Staff ID: STAFF-xxxxxx`, granted permissions, one-time temporary password with 24h expiry notice, and passport-expiration warning if applicable | Active or pending `staff.accounts.manage` account already exists; invalid or duplicate identity; missing/invalid key files |
| `cli grant-admin` | `<STAFF_ID> <PERMISSION...>` | Confirmation listing newly granted and already-held permissions | Unknown or `ARCHIVED` account; unknown permission name; missing arguments |
| `cli revoke-admin` | `<STAFF_ID> <PERMISSION...>` | Confirmation listing revoked and not-held permissions | Unknown or `ARCHIVED` account; unknown permission name; would remove `staff.accounts.manage` from the last `ACTIVE` account administrator |
| `cli reset-password` | `<STAFF_ID>` | One-time temporary password with 24h expiry notice | Unknown or `ARCHIVED` account; missing or extra arguments |

### Valid administrative permissions

| Permission | Scope |
|---|---|
| `audit.read` | Read central audit records (F-05) |
| `staff.accounts.manage` | Create, view, edit identity, disable/reactivate, and issue recovery passwords for staff accounts (F-06) |
| `staff.roles.manage` | Create, preview, edit, and delete shared venue roles (F-08) |
| `staff.assignments.manage` | Manage staff venue assignments and view venue lists (F-08) |
| `dining.restaurants.manage` | Create and edit restaurants and manage all dining sessions (R-01) |

### Database migration (`V18__staff_operator_cli_audit.sql`)

Extend `audit_event`'s `audit_combination` check constraint (using the incremental `DO $$` pattern from `V17`) to allow:

- Actions: `STAFF_OPERATOR_BOOTSTRAP`, `STAFF_OPERATOR_ADMIN_GRANT`, `STAFF_OPERATOR_ADMIN_REVOKE`, `STAFF_OPERATOR_PASSWORD_RESET`.
- Required values: `target_type = 'STAFF_ACCOUNT'`, `target_id IS NOT NULL`, `actor_account_id IS NULL`, `outcome = 'SUCCESS'`, `reason_code IS NULL`.
- Preserve all existing `STAFF_LOCAL_*` actions for historical compatibility and test fixtures.

### Module boundaries (TDD §§2.1–2.3)

- `CruisePortalApplication.main` detects `args.length > 0 && "cli".equals(args[0])` and starts a non-web Spring context (`WebApplicationType.NONE`, `spring.flyway.enabled=false`, `spring.task.scheduling.enabled=false`, banner and console info logs disabled so stdout contains only CLI output), invokes a public entry point in `com.cruiseportal.staffaccess.api`, closes the context, and exits with the returned code.
- Operator CLI service logic stays inside `staffaccess` and writes audit events exclusively through `com.cruiseportal.audit.api.AuditTrail` (never directly to `audit_event`).

## 4. Failure and Consistency Rules

- **Atomicity:** Each CLI command runs in one database transaction. Any validation, constraint, or database error rolls back all changes.
- **Locking:** Every mutating command acquires the shared staff advisory lock `pg_advisory_xact_lock(6006, 1)` before locking `staff_account` rows (`FOR UPDATE`). `bootstrap-admin` also locks `staff_account` in `EXCLUSIVE` mode so concurrent bootstrap runs cannot both succeed.
- **Idempotency and revisions:**
  - `grant-admin` deduplicates permission arguments, inserts with `ON CONFLICT DO NOTHING`, and increments `staff_account.revision` and writes one `STAFF_OPERATOR_ADMIN_GRANT` audit event only for each permission newly added.
  - `revoke-admin` deduplicates permission arguments, verifies that removing `staff.accounts.manage` from an `ACTIVE` account keeps at least one other `ACTIVE` account with `staff.accounts.manage`, and increments `staff_account.revision` and writes one `STAFF_OPERATOR_ADMIN_REVOKE` audit event only for each permission actually removed.
- **Secret and PII hygiene:** Error messages, audit events, and logs must never contain plaintext temporary passwords, encryption keys, matching keys, or decrypted identity fields. Temporary passwords appear once on stdout only.
- **Clean runtime startup:** Normal `java -jar app.jar` startup behavior does not change.

## 5. Acceptance Checks

- `bootstrap-admin` on an empty database creates a `PENDING_ACTIVATION` account with encrypted identity, all five administrative permissions, a 24-hour temporary credential, and a `STAFF_OPERATOR_BOOTSTRAP` audit row; the account can sign in, must change password, and then has full administrative access.
- `bootstrap-admin` fails with no changes when an `ACTIVE` or `PENDING_ACTIVATION` account already holds `staff.accounts.manage`, or when supplied identity fields are invalid or duplicate.
- `grant-admin` grants valid permissions, rejects invalid permission names and unknown/`ARCHIVED` accounts, is idempotent on already-held permissions, increments `revision`, and writes `STAFF_OPERATOR_ADMIN_GRANT` audit rows.
- `revoke-admin` removes held permissions, increments `revision`, writes `STAFF_OPERATOR_ADMIN_REVOKE` audit rows, and rejects removing `staff.accounts.manage` from the last `ACTIVE` account administrator (rolling back the entire command).
- `reset-password` works on `PENDING_ACTIVATION`, `ACTIVE`, and `DISABLED` accounts (including accounts with `demo_guarded = true` when `DEMO_ACCOUNT_GUARD=on`), rejects unknown/`ARCHIVED` accounts, revokes active sessions, increments `revision`, preserves account state, and writes `STAFF_OPERATOR_PASSWORD_RESET`.
- `ModuleArchitectureTests` and `MigrationTests` pass with the new CLI entry point and `V18`.
- `tests/deploy/server-deploy.test.sh` verifies that `send-deploy.sh` ships `infra/demo/server/staff-cli.sh` to `/opt/cruise-portal/staff-cli.sh` with mode `0500` and that ShellCheck passes on both wrapper scripts.
- Existing local verification (`quality.sh`, `verify.sh --local`, `server-deploy.test.sh`) passes with no regressions.
