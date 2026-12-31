# OPS-03 — Pause demo server automatic startup

- **Task ID:** `OPS-03`
- **Status:** Approved
- **Branch:** `task/OPS-03-pause-demo-auto-start`

## 1. Summary

Stopped the demo EC2 server and temporarily disabled weekday automatic startup while keeping weekday 20:00 automatic shutdown enabled as a safety net. Disabled `cruise-portal-backup-stale` alarm actions so the parked server does not trigger false backup-age emails after 74 hours, and added a short paused-server note to the README.

## 2. Changes Made

- [infra/demo/terraform/schedule.tf](../../infra/demo/terraform/schedule.tf): Added explicit `state` on `aws_scheduler_schedule.server`, setting `cruise-portal-server-start` to `DISABLED` and keeping `cruise-portal-server-stop` `ENABLED`.
- [infra/demo/terraform/monitoring.tf](../../infra/demo/terraform/monitoring.tf): Set `actions_enabled = false` on `cruise-portal-backup-stale` while automatic startup is paused.
- [README.md](../../README.md): Added a brief note under **Try the demo** stating the live demo server is paused and started on demand.

## 3. Automated Verification

- **31 December 2026 (Antigravity):**
  - `terraform fmt -check -recursive -diff infra`: Passed (no formatting diffs).
  - `terraform -chdir=infra/demo/terraform validate -no-color`: Passed (`Success! The configuration is valid.`).
  - `AWS_PROFILE=cruise-admin terraform -chdir=infra/demo/terraform plan -no-color` and `apply -auto-approve -no-color`: Passed (`0 added, 2 changed, 0 destroyed` — in-place updates to `aws_scheduler_schedule.server["start"]` and `aws_cloudwatch_metric_alarm.backup_stale`).
  - Full `verify.sh` / security scans: Not run locally (small Terraform and documentation change; required PR CI runs full verification and security scans before merge).

## 4. Manual Verification

- **31 December 2026:**
  - Ran GitHub Actions **Start or stop server** (`stop`) on `main` (run `52927496030`): succeeded.
  - `aws ec2 describe-instances` confirmed `cruise-portal-server` is `stopped`.
  - `aws scheduler list-schedules` confirmed `cruise-portal-server-start` is `DISABLED` and `cruise-portal-server-stop` is `ENABLED`.
  - `aws cloudwatch describe-alarms` confirmed `cruise-portal-backup-stale` has `ActionsEnabled: False`.

## 5. Issues / Review Notes

None. To re-enable automatic weekday startup later, revert `state` to `"ENABLED"` in `schedule.tf`, set `actions_enabled = true` (or remove the override) in `monitoring.tf`, update `README.md`, and run `terraform apply`.
