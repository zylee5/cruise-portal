# OPS-01 — Staff operator CLI

- **Task ID:** `OPS-01`
- **Status:** Approved
- **Branch:** `task/OPS-02-deploy-tracking-tag` (combined with `OPS-02` in PR #84)
- **Contract:** [OPS-01-staff-operator-cli.md](../contracts/OPS-01-staff-operator-cli.md)

## 1. Summary

Added a production non-web operator CLI to the backend runtime image (`java -jar app.jar cli <subcommand>`) for Day-0 administrator bootstrap (`bootstrap-admin`), administrative-permission grants and revokes (`grant-admin`, `revoke-admin`), and break-glass password recovery (`reset-password`). Replaced the test-only local reset script with unified wrapper scripts for local development and the demo server, and documented CLI usage and all five valid administrative permissions in [README.md](../../README.md).

## 2. Changes Made

- **Backend CLI & migration:** [CruisePortalApplication.java](../../backend/src/main/java/com/cruiseportal/CruisePortalApplication.java), [StaffOperatorCli.java](../../backend/src/main/java/com/cruiseportal/staffaccess/api/StaffOperatorCli.java), [StaffOperatorCommand.java](../../backend/src/main/java/com/cruiseportal/staffaccess/operator/StaffOperatorCommand.java), [StaffOperatorService.java](../../backend/src/main/java/com/cruiseportal/staffaccess/operator/StaffOperatorService.java), [StaffOperatorRepository.java](../../backend/src/main/java/com/cruiseportal/staffaccess/operator/StaffOperatorRepository.java), and [V18__staff_operator_cli_audit.sql](../../backend/src/main/resources/db/migration/V18__staff_operator_cli_audit.sql).
- **Wrappers, deploy & cleanup:** Added [tools/local/staff-cli.sh](../../tools/local/staff-cli.sh) and [infra/demo/server/staff-cli.sh](../../infra/demo/server/staff-cli.sh), updated [send-deploy.sh](../../infra/demo/server/send-deploy.sh), deleted `tools/local/reset-staff-password.sh`, and removed `STAFF_RESET_ID` from [StaffFixtureLoader.java](../../backend/src/test/java/com/cruiseportal/fixtures/StaffFixtureLoader.java).
- **Tests & documentation:** Added [StaffOperatorCliTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/api/StaffOperatorCliTests.java), updated [MigrationTests.java](../../backend/src/test/java/com/cruiseportal/MigrationTests.java), [HealthTests.java](../../backend/src/test/java/com/cruiseportal/HealthTests.java), [server-deploy.test.sh](../../tests/deploy/server-deploy.test.sh), [OPS-01-staff-operator-cli.md](../contracts/OPS-01-staff-operator-cli.md), and [README.md](../../README.md).
- **CI security follow-up:** Reworded line 85 of [OPS-01-staff-operator-cli.md](../contracts/OPS-01-staff-operator-cli.md) to clear a Gitleaks `generic-api-key` false positive, and overrode `cross-spawn` to `7.1.0` in [tests/quality/package.json](../../tests/quality/package.json) / [tests/quality/package-lock.json](../../tests/quality/package-lock.json) to resolve `CVE-2026-137199`.

## 3. Automated Verification

- **1 December 2026:**
  - `bash tests/ci/quality.sh`: Passed (0 Checkstyle violations; ShellCheck on all scripts including both `staff-cli.sh` wrappers, ESLint, Terraform, Actionlint, and rejection probes passed).
  - `bash tests/deploy/server-deploy.test.sh`: Passed (10/10 checks in [server-deploy.test.sh](../../tests/deploy/server-deploy.test.sh), confirming `/opt/cruise-portal/staff-cli.sh` is shipped with mode `0500` and invokes the deployed `backend` runtime image with `--no-deps -T`).
  - `bash tests/ci/verify.sh --local`: Passed — 323 backend tests (0 Checkstyle violations; includes 5 integration tests in [StaffOperatorCliTests.java](../../backend/src/test/java/com/cruiseportal/staffaccess/api/StaffOperatorCliTests.java) covering `help`/usage, `bootstrap-admin` with `PASSPORT` expiry warning and `NATIONAL_ID` without expiry, duplicate/second-bootstrap rejection, idempotent `grant-admin`, last-admin protection on `revoke-admin`, and `reset-password` across `ACTIVE`/`demo_guarded`/`DISABLED`/`ARCHIVED` states plus session revocation; 1 module boundary test in [ModuleArchitectureTests.java](../../backend/src/test/java/com/cruiseportal/ModuleArchitectureTests.java); 6 migration tests in [MigrationTests.java](../../backend/src/test/java/com/cruiseportal/MigrationTests.java); 4 startup/health tests in [HealthTests.java](../../backend/src/test/java/com/cruiseportal/HealthTests.java)), 80 passenger tests, and 172 staff tests.
  - Smoke-tested the rebuilt local `backend` runtime image (`bash tools/local/staff-cli.sh help` and `bash tools/local/staff-cli.sh grant-admin STAFF-999999 audit.read`): verified clean usage output and database-backed exit code `1` with `ERROR: Staff account not found: STAFF-999999`.
- **1 December 2026 (after CI security follow-up on PR #84):**
  - `bash tests/ci/security-checks.sh`: Passed (15/15 policy and scanner-failure checks).
  - `bash tests/ci/security.sh`: Passed (0 Gitleaks source/history findings; 0 Trivy npm and runtime-JAR findings after overriding `cross-spawn` to `7.1.0`).
  - `bash tests/ci/quality.sh`: Passed (0 Checkstyle violations; ESLint, ShellCheck, Terraform, Actionlint, and rejection probes passed).

## 4. Manual Verification

1. Ensure the local stack is running (`backend` is already rebuilt and running).
2. Run `bash tools/local/staff-cli.sh help` — expected: lists all 4 commands and 5 valid administrative permissions.
3. On an existing demo dataset, run `bash tools/local/staff-cli.sh grant-admin STAFF-000002 audit.read`, verify the chip appears in the Staff Portal (`https://localhost:5174`), then revoke it with `bash tools/local/staff-cli.sh revoke-admin STAFF-000002 audit.read`.
4. To test Day-0 bootstrap on an empty database, reset the volume (`docker compose down -v && docker compose up -d`), run `bash tools/local/staff-cli.sh bootstrap-admin`, enter identity details at the prompts, and sign in at `https://localhost:5174` with the printed Staff ID and one-time password to activate the account.

## 5. Issues / Review Notes

None.
