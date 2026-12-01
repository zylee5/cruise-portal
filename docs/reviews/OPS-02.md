# OPS-02 — Demo deploy tracking tag and summary links

- **Task ID:** `OPS-02`
- **Status:** Approved
- **Branch:** `task/OPS-02-deploy-tracking-tag`

## 1. Summary

Updated the manual **Deploy** workflow so each successful demo deployment automatically moves a single `deployed/demo` Git tag to the deployed 40-character commit SHA (including rollbacks) and writes a clickable Job Summary with commit subjects, full image tags, a previous-to-deployed diff link, and a `deployed/demo` to `main` pending-commits link.

## 2. Changes Made

- [.github/workflows/deploy.yml](../../.github/workflows/deploy.yml):
  - Scoped `contents: write` (alongside `id-token: write`) to the `deploy` job only; kept `persist-credentials: false` on checkout.
  - Added the `Update the deployed/demo tag` step after public health checks pass, using `gh api` (`PATCH` with `force=true`, falling back to `POST` on first creation).
  - Updated `Write the summary` to render clickable commit links with subjects (pipe-escaped for Markdown tables), retain full 40-character image tags for rollback copy-paste, and include `compare` links for deployed and pending commits.

## 3. Automated Verification

- **1 December 2026:**
  - `bash tests/ci/quality.sh`: Passed (0 Actionlint/ShellCheck issues on [.github/workflows/deploy.yml](../../.github/workflows/deploy.yml); Terraform, ESLint, Checkstyle, and lint-rejection probes passed).
  - Local Bash dry-run of the summary formatting logic: Passed across 4 variations (new commit deploy with pipe in subject, same-commit redeploy, first deploy with `PREVIOUS_TAG=none`, and failed deploy with `TAG_UPDATED=skipped`).
  - `verify.sh` / security scans: Not run locally (workflow-only change; required PR CI runs full verification and security scans before merge).

## 4. Manual Verification

1. After merging to `main`, run **Actions → Deploy** from `main` while the demo server is running.
2. Confirm the `Update the deployed/demo tag` step succeeds and the Job Summary shows clickable commit links, full image tags, and working compare links.
3. Open `https://github.com/zylee5/cruise-portal/compare/deployed/demo...main` and confirm it shows zero pending commits right after deploy.

## 5. Issues / Review Notes

None. Live `gh api` tag creation/update executes on GitHub Actions during the next manual `Deploy` run from `main`.
