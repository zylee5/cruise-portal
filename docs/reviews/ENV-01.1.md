# ENV-01.1 — ENV-01 cutover results and stopped-server plan fix

**Status** — Approved

## Summary

The [ENV-01 report](ENV-01.md) records the cutover results and corrected commands. Terraform no longer proposes to replace the server when a plan runs while the server is stopped. See the [F-10 contract](../contracts/F-10-cloud-deployment.md), Decision 8a.

## Changes made

- [server.tf](../../infra/demo/terraform/server.tf): `ignore_changes` includes `associate_public_ip_address`.
- F-10 contract: Decision 8a rule and the ENV-01.1 scope row. Plan: the ENV-01.1 row.
- ENV-01 report: the cutover results, `terraform -chdir` commands, the server start before the plan, and a `gh variable set` command that does not need AWS credentials.

## Automated verification

27 November 2026:

- `bash tests/ci/quality.sh`: passed. `terraform fmt` and `terraform validate` passed for both stacks. ShellCheck found no issues.

## Manual verification

With the server stopped, `AWS_PROFILE=cruise-admin terraform -chdir=infra/demo/terraform plan` showed `No changes`. Before this change, the same state produced a plan that replaced the server. No `apply` is necessary, because the change only adds an ignored attribute.

## Issues / review notes

- A change to `associate_public_ip_address` in the code now has no effect on the existing server. Such a change needs a new server and developer approval (Decision 8a).
