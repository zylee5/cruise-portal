# SEC-10 — Proxy headers, portal isolation, local-only OpenAPI, supply chain, and demo infrastructure hardening

**Status:** Approved
**Date:** 2026-12-02
**Sources:** [TDD v0.17 §§6.3, 8.1–8.3](../TDD_v0.17.md), [F-07 contract](F-07-staff-sessions.md), [F-09 contract](F-09-passenger-login.md), [F-10 contract](F-10-cloud-deployment.md), [AGENTS.md](../../AGENTS.md).
**Approval:** Approved by the developer in chat on 2 December 2026. Task-completion approval remains separate.

## 1. Scope

SEC-10 hardens the Nginx reverse-proxy layer, gates OpenAPI specifications to local development, pins deployed application base images with two-tier Trivy scanning, enables tamper-resistant S3 backup versioning, and replaces arbitrary `AWS-RunShellScript` execution on the GitHub deploy role with Terraform-managed custom SSM documents.

Delivered:

- **Nginx SPA security headers (`CAND-28`):** Shared `security-headers.inc` applied to SPA static responses across demo, local, and default runtime Nginx configurations, plus `server_tokens off` everywhere.
- **Portal-isolated API proxying (`CAND-29`):** Separate passenger and staff Nginx configs so each portal proxies only `/api/v1/health` and its own `/api/v1/<portal>/` prefix (returning `404` for the other portal's API), with `6m` body size on both staff menu upload paths.
- **Local-only OpenAPI gating (`CAND-31`):** Gate `/api/v1/staff/openapi` and `/api/v1/passenger/openapi` behind `cruise.openapi.enabled=false` (enabled only in `application-local.properties` and test config) inside `StaffApiFilter` and `PassengerApi`, plus explicit `404` locations in demo Nginx.
- **Container supply chain & two-tier Trivy policy (`CAND-37`):** Pin every `FROM` image in `backend/Dockerfile`, `frontend/Dockerfile`, and `tools/swagger-ui/Dockerfile` by multi-arch `@sha256:` digest; add `/opt/fixture-libs` to strict zero-CVE Trivy scanning; add OS-package Trivy scanning on built `runtime` and `demo-runtime` images gating on fixable `HIGH` and `CRITICAL` CVEs; update `AGENTS.md`, `tests/ci/security.sh`, `tests/ci/security-policy.mjs`, and `tests/ci/security-checks.sh`.
- **Backup S3 versioning (`CAND-34`):** Enable S3 versioning and 7-day noncurrent version expiration on the `backups` bucket in `infra/demo/terraform/storage.tf`, and suppress persisting `BACKUP_OBJECT` keys to the systemd journal on `cruise-portal-backup.service`.
- **Custom SSM documents replacing `AWS-RunShellScript` (`CAND-33`):** Replace `AWS-RunShellScript` in `infra/demo/terraform/deploy-role.tf` with two Terraform-managed `aws_ssm_document` Command Documents (`cruise-portal-demo-deploy` and `cruise-portal-demo-reset`), updating `infra/demo/server/send-deploy.sh` and `.github/workflows/reset-demo.yml`.

Out of scope:

- Switching Nginx containers to `nginx-unprivileged` or adding Compose `cap_drop`/`read_only` (`CAND-32`/`CAND-36`, deferred).
- Aligning `Forwarded` header stripping in `local/*.conf` and `runtime.conf` (`CAND-30`, deferred).
- Splitting `cruise-portal-github-deploy` into separate IAM roles in `infra/bootstrap/` (developer elected Terraform-managed custom SSM documents in `infra/demo/terraform/` only on 2 December 2026).

## 2. Feature Decisions

The developer selected these options during review on 2 December 2026. Explicit contract approval authorizes implementation.

1. **Nginx SPA security headers (`CAND-28`):**
   - Include a shared `security-headers.inc` inside static SPA `location /` blocks (using `always` so nested `add_header` blocks never drop headers) while keeping `/api/v1/` responses untouched so menu downloads retain `Content-Security-Policy: sandbox; default-src 'none'`:
     - `X-Frame-Options: DENY`
     - `X-Content-Type-Options: nosniff`
     - `Referrer-Policy: no-referrer`
     - `Permissions-Policy: camera=(), microphone=(), geolocation=()`
     - `Content-Security-Policy: default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'`
     - `Strict-Transport-Security: max-age=31536000; includeSubDomains` (on HTTPS / demo configs).
   - Set `server_tokens off` in `frontend/nginx/runtime.conf`, `frontend/nginx/local/passenger.conf`, and `frontend/nginx/local/staff.conf` (matching `demo`).
2. **Portal-isolated API proxying (`CAND-29`, amends F-10 Decision 3):**
   - Split `frontend/nginx/demo/default.conf` into `frontend/nginx/demo/passenger.conf` and `frontend/nginx/demo/staff.conf`, selected in `frontend/Dockerfile` via `ARG APP` (and apply the same prefix rules to `local/passenger.conf` and `local/staff.conf`):
     - Passenger Nginx proxies exact `= /api/v1/health` and `/api/v1/passenger/` only; `/api/v1/staff/` and any other `/api/v1/` path return `404`.
     - Staff Nginx proxies exact `= /api/v1/health` and `/api/v1/staff/` only (setting `client_max_body_size 6m` on both `/api/v1/staff/dining/menus/{uuid}/file` and `/api/v1/staff/dining/restaurants/{uuid}/menu-files`); `/api/v1/passenger/` and any other `/api/v1/` path return `404`.
3. **Local-only OpenAPI specifications (`CAND-31`, amends F-07, F-09, and F-10 Decision 5):**
   - Add property `cruise.openapi.enabled=false` in `application.properties`, set `cruise.openapi.enabled=true` in `application-local.properties` (and test properties where OpenAPI tests run).
   - Enforce `cruise.openapi.enabled` inside `StaffApiFilter` and `PassengerApi` before serving `/api/v1/staff/openapi` or `/api/v1/passenger/openapi`, returning `404` when disabled; conditionally disable `PortalOpenApi` / `springdoc.api-docs.enabled` when `false`.
   - Add explicit `location = /api/v1/staff/openapi` and `location = /api/v1/passenger/openapi` returning `404` in demo Nginx configs as defense in depth.
4. **Two-tier Trivy vulnerability policy & pinned Dockerfiles (`CAND-37`, amends AGENTS.md Verification):**
   - Pin every `FROM` instruction in `backend/Dockerfile`, `frontend/Dockerfile`, and `tools/swagger-ui/Dockerfile` to immutable multi-arch `@sha256:` digests.
   - Keep **strict zero-CVE** (every severity `UNKNOWN..CRITICAL`, including unfixed) for application dependencies: all five `package-lock.json` files (`npm`), `backend.jar`, and `/opt/fixture-libs` from the `fixtures` stage (`jar`).
   - Add container OS-package scanning (`--pkg-types os`) in `tests/ci/security.sh` against the built `backend` (`runtime`) and `frontend` (`demo-runtime`) images:
     - Save the complete JSON report (`UNKNOWN..CRITICAL`, including unfixed) to `reports/security/`.
     - Enforce policy failure on any **fixable `HIGH` or `CRITICAL`** OS vulnerability (fixed version present), while requiring non-empty OS package coverage.
   - Update `AGENTS.md` Verification section and `tests/ci/security-checks.sh` to reflect and test both tiers.
5. **Tamper-resistant backup S3 bucket (`CAND-34`, amends F-10 Decision 7/11):**
   - Add `aws_s3_bucket_versioning` (`status = "Enabled"`) on `aws_s3_bucket.private["backups"]` in `infra/demo/terraform/storage.tf`.
   - Extend `aws_s3_bucket_lifecycle_configuration.backups` with `noncurrent_version_expiration { noncurrent_days = 7 }` and `expired_object_delete_marker = true`.
   - Set `StandardOutput=null` on `cruise-portal-backup.service` in `infra/demo/server/deploy.sh` so randomized `BACKUP_OBJECT` keys are not persisted in `journalctl` (retaining stdout when invoked manually or under `tests/deploy/server-deploy.test.sh`).
6. **Custom SSM Command Documents replacing `AWS-RunShellScript` (`CAND-33`, amends F-10 Decision 8/9):**
   - Add two Terraform-managed `aws_ssm_document` resources (`document_type = "Command"`) in `infra/demo/terraform/deploy-role.tf` (or `ssm.tf`):
     - `cruise-portal-demo-deploy`: embeds the 7 server files (`compose.yaml`, `deploy.sh`, `reset-demo.sh`, `cloudwatch-agent.json`, `backup.sh`, `refresh-menu-identity.sh`, `staff-cli.sh`) via `filebase64(...)`, writes all 7 atomically under `umask 077` via `.new` + `chmod` + `mv -f`, and executes `deploy.sh` with strictly regex-validated parameters `DeployTag` (`^[0-9a-f]{40}$`) and `Registry` (`^[0-9]{12}\.dkr\.ecr\.ap-southeast-1\.amazonaws\.com$`).
     - `cruise-portal-demo-reset`: zero parameters; executes `bash /opt/cruise-portal/reset-demo.sh`.
   - Remove `arn:aws:ssm:<region>::document/AWS-RunShellScript` from `cruise-portal-github-deploy` in `deploy-role.tf`, granting `ssm:SendCommand` only on `local.server_arn` and the two custom document ARNs.
   - Update `infra/demo/server/send-deploy.sh` and `.github/workflows/reset-demo.yml` to invoke the custom document names and pass validated parameters (no raw shell commands sent from GitHub Actions).
   - **Operational note:** Changes to `infra/demo/compose.yaml` or `infra/demo/server/*.sh` take effect on the demo server after `terraform apply` updates the SSM document, preventing CI from pushing unreviewed root scripts.

## 3. Interfaces and Data

- **Database migrations:** None.
- **Proxy & backend routes:**
  - Cross-portal API calls (`passenger.<domain>/api/v1/staff/...`, `staff.<domain>/api/v1/passenger/...`) return `404`.
  - `/api/v1/staff/openapi` and `/api/v1/passenger/openapi` return `404` when `cruise.openapi.enabled=false` (default and `demo` profile) and `200` in `local` profile.
- **Terraform (`infra/demo/terraform/`):**
  - Requires `terraform plan` + developer-approved `terraform apply` on the `demo` stack after merge to activate S3 backup versioning and the two custom SSM documents (zero server replacement, zero downtime; no `infra/bootstrap/` changes).

## 4. Failure and Consistency Rules

- Missing Trivy reports, malformed JSON, incomplete coverage (`npm`, `backend.jar`, `fixtures`, `os`), or scanner non-zero exit codes continue to fail `tests/ci/security.sh` (fail-closed).
- Custom SSM document parameter validation runs inside AWS Systems Manager before the EC2 agent executes any step; malformed `DeployTag` or `Registry` values are rejected by SSM itself.
- Proxy `add_header` directives use `always` and live inside static SPA `location` blocks so API download headers (`CSP: sandbox; default-src 'none'`, `Cache-Control: private, no-store`) are never overwritten.

## 5. Acceptance Checks

1. **Proxy & headers (`tests/proxy/demo-proxy.test.mjs` and `proxy.test.mjs`):**
   - Both passenger and staff SPA `/` responses include `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy`, `Permissions-Policy`, `Content-Security-Policy` with `frame-ancestors 'none'`, and HSTS on demo/HTTPS, with no `Server` version token.
   - Menu file downloads on `/api/v1/` retain `Content-Security-Policy: sandbox; default-src 'none'`.
   - Cross-portal API requests (`/api/v1/staff/...` on passenger; `/api/v1/passenger/...` on staff) return `404`.
   - `/api/v1/staff/openapi` and `/api/v1/passenger/openapi` return `404` on demo and `200` on local.
2. **Backend tests:** OpenAPI tests pass with `cruise.openapi.enabled=true` and verify `404` when `cruise.openapi.enabled=false` (including under `demo` profile).
3. **Security CI (`security-checks.sh` & `security.sh`):**
   - `security-checks.sh` tests both tiers: zero-CVE rejection on `npm`/`jar` (including `fixtures`), and fixable `HIGH`/`CRITICAL` rejection vs. unfixed/low OS allowance on `os` reports, plus coverage failure probes.
   - `security.sh` passes end-to-end against pinned Dockerfiles and scans `npm`, `backend.jar`, `/opt/fixture-libs`, `backend` runtime OS, and `frontend` demo-runtime OS.
4. **Terraform & deploy scripts (`quality.sh` & `tests/deploy/server-deploy.test.sh`):**
   - `terraform fmt -check` and `terraform validate` pass; `deploy-role.tf` no longer references `AWS-RunShellScript`; `storage.tf` enables `backups` versioning and 7-day noncurrent expiration; `send-deploy.sh` and `reset-demo.yml` target the custom SSM documents and pass ShellCheck.
5. Full `verify.sh` passes (required because proxy configs and security tooling change).
