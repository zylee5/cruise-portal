# SEC-06 — Administrative account lifecycle boundary and operator CLI status controls

**Status** — Ready for review

## Summary

Web-API password recovery and status changes now refuse any target account holding one or more `staff_admin_permission` rows (`403 ACCESS_DENIED` with `DENIED` audit logging). The operator CLI gained `disable` and `reactivate` subcommands (`V19`), the last-administrator safeguard now requires a `PERMANENT` credential, RBAC permission checks run before `DemoAccountGuard` across staff admin services, and the Staff Portal hides lifecycle controls for administrative accounts while rendering `"Operator CLI"` for operator-initiated status changes.

## Changes made

- Added `V19__staff_operator_status_audit.sql` dropping `NOT NULL` on `staff_status_change.changed_by` and extending `audit_event`'s `audit_combination` check constraint with `STAFF_OPERATOR_DISABLE` and `STAFF_OPERATOR_REACTIVATE`.
- Enforced the administrative-target `403 ACCESS_DENIED` boundary inside the account row lock in `StaffAccountService.changeStatus` and `issueRecovery`.
- Moved permission checks ahead of `DemoAccountGuard` in `StaffAccountService`, `VenueRoleService`, and `AssignmentService`.
- Updated `StaffAccountRepository.countActiveAccountAdministrators` and `StaffOperatorRepository.countActiveAccountAdministrators` to join `staff_credential` with `kind = 'PERMANENT'`, and switched `StaffAccountRepository.findLatestStatusChange` to `LEFT JOIN`.
- Added `cli disable <STAFF_ID> <REASON>` and `cli reactivate <STAFF_ID>` to `StaffOperatorCommand`, `StaffOperatorService`, and `StaffOperatorRepository`.
- Updated `StaffAccounts.tsx` to display `"Operator CLI"` when `lastStatusChange.changedBy` is `null` and show the operator-CLI note instead of status/recovery buttons for administrative accounts.
- Amended [F-06](../contracts/F-06-manual-staff-account-management.md), [OPS-01](../contracts/OPS-01-staff-operator-cli.md), and [README.md](../../README.md).

## Automated verification

`bash tests/ci/verify.sh --local` passed on 2 December 2026: 329 backend tests, 80 passenger component tests, and 174 staff component tests (0 failures).

- [StaffOperatorCliTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/api/StaffOperatorCliTests.java): verifies `cli disable` and `cli reactivate` across `ACTIVE`, `PENDING_ACTIVATION`, `demo_guarded`, invalid reasons, `DISABLED`/`ARCHIVED`/unknown rejections, `changed_by IS NULL` status history, `STAFF_OPERATOR_DISABLE`/`STAFF_OPERATOR_REACTIVATE` audit rows, and `PERMANENT`-credential last-administrator protection for `revoke-admin` and `disable`.
- [StaffAccountManagementTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/StaffAccountManagementTests.java): verifies `403 ACCESS_DENIED` and `DENIED` audit rows when targeting administrative accounts via `/status` or `/recovery`, while ordinary crew recovery and operator-CLI `lastStatusChange` (`changedBy: null`) work.
- [DemoAccountGuardTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/DemoAccountGuardTests.java): verifies unauthorized callers receive `403 ACCESS_DENIED` before `DemoAccountGuard` across identity, status, recovery, role, and assignment endpoints.
- [MigrationTests.java](../../backend/src/test/java/com/cruiseportal/MigrationTests.java) & [HealthTests.java](../../backend/src/test/java/com/cruiseportal/HealthTests.java): verify V19 migration application and clean schema state.
- [StaffAccounts.test.tsx](../../frontend/staff/src/features/staff-accounts/StaffAccounts.test.tsx): verifies administrative accounts show the CLI note without action buttons and render `"Operator CLI"` for null `changedBy`.

## Issues / review notes

None. Full verification (`verify.sh`, `quality.sh`, `security.sh`) runs at the end of the SEC-05–SEC-10 sequence.
