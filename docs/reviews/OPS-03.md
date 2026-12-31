# OPS-03 — Pause demo server automatic startup

- **Task ID:** `OPS-03`
- **Status:** Approved
- **Branch:** `task/OPS-03-pause-demo-auto-start`

## 1. Summary

Stopped the demo EC2 server and temporarily disabled weekday automatic startup while keeping weekday 20:00 automatic shutdown enabled as a safety net. Disabled `cruise-portal-backup-stale` alarm actions so the parked server does not trigger false backup-age emails after 74 hours, and added a short paused-server note to the README. Also patched newly published Java and npm dependency CVEs that blocked PR #88 CI (`Security` job).

## 2. Changes Made

- [infra/demo/terraform/schedule.tf](../../infra/demo/terraform/schedule.tf): Added explicit `state` on `aws_scheduler_schedule.server`, setting `cruise-portal-server-start` to `DISABLED` and keeping `cruise-portal-server-stop` `ENABLED`.
- [infra/demo/terraform/monitoring.tf](../../infra/demo/terraform/monitoring.tf): Set `actions_enabled = false` on `cruise-portal-backup-stale` while automatic startup is paused.
- [README.md](../../README.md): Added a brief note under **Try the demo** stating the live demo server is paused and started on demand.
- [backend/pom.xml](../../backend/pom.xml): Bumped `spring-boot-starter-parent` from `4.1.2` to `4.1.3` (updating `spring-security` to `7.1.3`) and pinned `tomcat.version` to `11.0.29` (fixes `CVE-2026-118028`, `CVE-2026-59414`, `CVE-2026-59273`).
- [frontend/passenger/package.json](../../frontend/passenger/package.json), [frontend/passenger/package-lock.json](../../frontend/passenger/package-lock.json), [frontend/staff/package.json](../../frontend/staff/package.json), [frontend/staff/package-lock.json](../../frontend/staff/package-lock.json): Bumped `vite` to `8.3.8` and `parse5` to `8.1.1` (fixes `CVE-2026-140097`, `CVE-2026-133245`).
- [tests/quality/package.json](../../tests/quality/package.json), [tests/quality/package-lock.json](../../tests/quality/package-lock.json): Bumped `minimatch` override to `11.0.31` (updating `@isaacs/nonrecursive-glob-match` to `1.1.14`; fixes `CVE-2026-162207`..`162249`).

## 3. Automated Verification

- **31 December 2026 (initial run, Antigravity):**
  - `terraform fmt -check -recursive -diff infra` and `terraform -chdir=infra/demo/terraform validate -no-color`: Passed.
  - `AWS_PROFILE=cruise-admin terraform -chdir=infra/demo/terraform plan -no-color` and `apply -auto-approve -no-color`: Passed (`0 added, 2 changed, 0 destroyed`).
  - PR #88 CI run `52930742690`: `Code quality` passed; `Security` failed on 10 npm and 3 Java dependency CVEs published since 10 December.
- **31 December 2026 (after dependency patches, Antigravity):**
  - `bash tests/ci/security.sh`: Passed (Gitleaks source & history: 0 findings; `npm`: 0 findings; `jar`: 0 findings; `fixtures`: 0 findings; `os` backend-runtime: 0 blocking of 55; `os` frontend-runtime: 0 blocking of 6).
  - `bash tests/ci/security-checks.sh`: Passed ([security-policy.test.mjs](../../tests/ci/security-policy.test.mjs): 16 passed; synthetic secret rejected and redacted; Trivy error probe failed as expected).
  - `bash tests/ci/quality.sh`: Passed (Actionlint, ShellCheck, Terraform fmt & validate for both stacks, ESLint, Checkstyle, and lint-rejection probes).
  - `bash tests/ci/verify.sh --local`: Passed (backend: 340 passed; passenger: 81 passed across 6 files; staff: 176 passed across 8 files).

## 4. Manual Verification

- **31 December 2026:**
  - Ran GitHub Actions **Start or stop server** (`stop`) on `main` (run `52927496030`): succeeded.
  - `aws ec2 describe-instances` confirmed `cruise-portal-server` is `stopped`.
  - `aws scheduler list-schedules` confirmed `cruise-portal-server-start` is `DISABLED` and `cruise-portal-server-stop` is `ENABLED`.
  - `aws cloudwatch describe-alarms` confirmed `cruise-portal-backup-stale` has `ActionsEnabled: False`.

## 5. Issues / Review Notes

None. To re-enable automatic weekday startup later, revert `state` to `"ENABLED"` in `schedule.tf`, set `actions_enabled = true` (or remove the override) in `monitoring.tf`, update `README.md`, and run `terraform apply`.
