# F-10 — Early cloud deployment of the M1–M3 MVP

**Status:** Approved
**Date:** 2026-11-24
**Sources:** [TDD v0.17 §§1.2, 6.3, 7.2, 8.1–8.3, 10](../TDD_v0.17.md), [Phase 1 plan F-03, F-10, C-02, and section 4](../IMPLEMENTATION_PLAN_Phase1.md), [D-01-D-02 contract Decision 9](D-01-D-02-dining-menus.md), [F-05 contract](F-05-staff-authentication-audit.md), [F-09 contract](F-09-passenger-login.md), [README](../../README.md).
**Approval:** The developer approved this contract in chat on 24 November 2026. The approval authorizes the F-10.1 to F-10.9 tasks, one at a time, with the open items below. The developer approved Decision 8a in chat on 25 November 2026. The developer selected the custom-domain route in chat on 25 November 2026 and asked to commit this revision as the first part of F-10.6 (Decisions 1, 2, 3, and 12). On 26 November 2026, the developer approved in chat the public demo design for F-10.8 (Decisions 5, 10, and 13, and F-10.10) and the corrected trust subject of Decision 8.

On 27 November 2026, the developer approved the backup archive, success signal, and one-time restore procedure for F-10.9 (Decisions 7 and 11).

**ENV-01 revision (Decision 14, the ENV-01 scope row, Failure rules 5 to 7, and Acceptance checks 17 to 21):** The developer approved this revision in chat on 27 November 2026. The approval authorizes ENV-01.

**ENV-01 extension (Decision 14a and Acceptance check 22):** The developer approved this extension in chat on 27 November 2026.

## 1. Scope

This contract moves F-10 and part of C-02 before M4. It deploys the accepted M1–M3 functions to the cloud with fictional data only.

The work is divided into these tasks. Each task has its own branch, report, and approval. The developer works through them one step at a time.

| Task | Result |
|---|---|
| F-10.0 | This contract and the plan, TDD, and D-01-D-02 amendments. Documents only. |
| F-10.1 | The developer prepares the AWS and Cloudflare accounts. The developer checks the new-account credits on the AWS Billing Credits page and records the amount and end date in the report. No other repository change. |
| F-10.1.1 | Menu-file storage moves from Cloudflare R2 to AWS S3 (Decision 6a). Documents only. |
| F-10.2 | Terraform bootstrap: state storage and the GitHub deploy role. |
| F-10.3 | Terraform main stack: network, server, server schedule, ECR, menu-file bucket, backup bucket, budget. |
| F-10.4 | Backend cloud profile, the cloud-only scan setting, AWS S3 access through the menu role, the server Compose file, and the ARM64 image. |
| F-10.5 | Cloud secrets in AWS Systems Manager Parameter Store. |
| F-10.6 | The hosting moves from Cloudflare Pages to the server behind a custom domain (Decisions 1, 2, 3, and 12). Cloudflare and the frontends: the domain, the tunnel with two public hostnames, the frontend containers on the server, and the nginx API proxy. |
| F-10.7 | Manual deploy workflow and manual server start and stop workflow. |
| F-10.8 | One demo seeder for local and cloud, the published demo accounts and their guard, the scheduled and manual reset, the README demo guide, and a smoke test of the deployed site (Decisions 5, 10, and 13). |
| F-10.9 | Backups, monitoring, the budget alert, and one restoration test (C-02 subset). |
| ENV-01 | The cloud environment gets the name `demo` in all configuration, folders, workflows, and AWS tags (Decision 14). It runs before F-10.10, so that the public repository has the final names. |
| ENV-01.1 | ENV-01 cutover results in the report and corrected cutover commands. Terraform ignores the server public-address value while the server is stopped (Decision 8a). |
| F-10.10 | The repository becomes public after a full-history secret and personal-data scan. The developer changes the setting. |

Excluded:

- M4 and M5 functions and C-01. Each later feature deploys through the F-10.7 workflow after its merge.
- The notification-failure alarm. It belongs to C-02 after N-01.
- Real data, ship-local deployment, and the Phase 2 and Phase 3 functions.
- Final Phase 1 acceptance. C-03 does not change.

## 2. Feature Decisions

### Decision 1 — Hosting

| Component | Selection |
|---|---|
| Passenger SPA | An nginx container on the server, at `passenger.<domain>` through the tunnel (Decision 12) |
| Staff SPA | A separate nginx container on the server, at `staff.<domain>` through the tunnel |
| Backend and database | Docker Compose with Spring Boot and PostgreSQL 18 on one EC2 `t4g.small` (ARM64) in `ap-southeast-1` |
| Database disk | Encrypted EBS `gp3` volume |
| Menu files | Private AWS S3 bucket in the same region (Decision 6a) |
| Images | Amazon ECR |
| Backups | Private, encrypted AWS S3 bucket |

This follows TDD §8.1.1. On 25 November 2026, the developer moved the SPAs from Cloudflare Pages to the server (Decision 3). The developer changed the region from `us-east-1` to `ap-southeast-1` on 24 November 2026 for lower latency from UTC+8. The server size stays `t4g.small` because the cloud does not run ClamAV (Decision 6). Measure memory use after F-10.8. Increase the size only with developer approval.

### Decision 1a — Server running hours

Developer decision, 24 November 2026, to keep the monthly cost near USD 15:

- The server runs Monday to Friday, 08:30 to 20:00, in the `Asia/Kuala_Lumpur` timezone.
- Two Amazon EventBridge Scheduler schedules start and stop the EC2 instance at these times. A scheduler role has permission to start and stop this instance only.
- A manual GitHub Actions workflow, `Start or stop server`, starts or stops the server at other times. It needs the input `start` or `stop`.
- The containers use a restart policy. They start again when the server starts. The tunnel connects again without action.
- When the server is stopped, both hostnames show a Cloudflare error page. Nothing loads until the server starts.
- The server uses an automatically assigned public IPv4 address. AWS releases it when the server stops, so it costs nothing while stopped. The tunnel does not need a fixed address.

Expected cost at these hours, at approximate `ap-southeast-1` on-demand prices: about USD 10 to 11.50 a month. The domain costs about USD 10 a year in addition (Decision 12). The server and its IPv4 address cost about USD 6.50. The disk, metrics, alarms, and storage cost the remainder. New-account credits are expected to cover this cost until about May 2027 (F-10.1).

### Decision 2 — Backend connection

- A `cloudflared` container on the server runs a named Cloudflare Tunnel. The tunnel makes outbound connections only.
- The tunnel has two public hostnames:
  - `passenger.<domain>` goes to `http://passenger:8080` on the Compose network.
  - `staff.<domain>` goes to `http://staff:8080` on the Compose network.
- The backend and PostgreSQL get no public hostname.
- The EC2 security group has no inbound rules. Port 22 and port 8080 are closed to the internet.
- The server keeps a public IPv4 address for outbound traffic only (TDD §8.1.1).
- The backend container publishes no host port. Only containers on the Compose network can reach it.
- Administrators use AWS Systems Manager. There is no SSH access.

### Decision 3 — Same-origin proxy mechanism (gate of F-10)

**Selected (developer decision, 25 November 2026; amended by [SEC-10](SEC-10-proxy-supply-chain-and-demo-infra-hardening.md) on 2 December 2026):** Each SPA nginx container serves its portal SPA with security headers (`frontend/nginx/security-headers.inc` + HSTS) and forwards only `/api/v1/health` and its own `/api/v1/<portal>/` prefix (`passenger.conf` / `staff.conf`) to `backend:8080` on the Compose network, returning `404` for cross-portal `/api/v1/` paths and `/api/v1/<portal>/openapi`. Each SPA and its API use one hostname.

The developer replaced the earlier selection: Cloudflare Pages with a Workers VPC Service binding. Reasons:

- Cloudflare does not document a Workers VPC Service binding for Pages Functions (U1). The earlier route needed a test and possibly a workaround.
- With a domain, the tunnel can serve the hostnames directly. This route has no beta service and no unresolved item.
- The route reuses the nginx proxy that local Compose already tests. Domains, DNS, TLS, and reverse proxies are common practice.

U1 is closed. It is no longer necessary.

### Decision 4 — Proxy forwarding rules

These rules apply to the cloud nginx configuration of each SPA (Decision 3).

1. Forward only requests whose path starts with `/api/v1/`. Serve the SPA for all other paths.
2. Forward the method, path, query, and body without change. The body limit must permit a 5 MB menu file plus the multipart overhead.
3. Forward the `Cookie`, `Content-Type`, `Accept`, and `X-CSRF-TOKEN` request headers.
4. Delete every `Forwarded` and `X-Forwarded-*` header that the browser sends.
5. Set `X-Forwarded-Host` to the SPA hostname and `X-Forwarded-Proto` to `https`. Cloudflare ends HTTPS at its edge. The tunnel carries the request to nginx.
6. Set `X-Forwarded-For` to the value of `CF-Connecting-IP` only. The login limits of F-05 and F-09 use this address. Cloudflare sets `CF-Connecting-IP` at its edge, and only `cloudflared` can reach nginx.
7. Return the backend status, body, and `Set-Cookie` headers without change. The backend sets no `Domain` attribute. Each cookie stays host-only on its own SPA hostname (TDD §6.3).
8. The backend keeps `server.forward-headers-strategy=framework`. This is safe only because Decision 2 makes nginx the only path to the backend.

The local nginx configuration does the same job, except rule 6: locally, no Cloudflare edge exists. Keep the two configurations in agreement for all other rules.

### Decision 5 — Public access

- Both SPAs are public. Cloudflare Access does not protect them.
- The cloud nginx configurations have no `/docs` route and block `/api/v1/staff/openapi` and `/api/v1/passenger/openapi` with `404` (in addition to `cruise.openapi.enabled=false` in the backend, `SEC-10`). A request to `/docs` gets the SPA or `404`. It never gets the API reference (Swagger UI).
- Developer decision, 26 November 2026: anyone who reads the public GitHub README can use the demo. The README publishes the demo credentials of Decision 10. These credentials are fictional and give access to fictional data only. They are not secrets.
- The published accounts have the guard of Decision 13.
- The README states that the demo is shared, that visitors can see the changes of other visitors, the server running hours (Decision 1a), and the reset times (Decision 10).
- When the server is stopped, Cloudflare shows a page that gives the running hours, if the Cloudflare Free plan permits a custom page for this error. If it does not, the README is the only notice.

### Decision 6 — Malware scan in the cloud

The `demo` profile disables only the ClamAV step. The size, type, and parse checks continue. The exact rule is in [D-01-D-02 Decision 9](D-01-D-02-dining-menus.md#decision-9--file-handling), amended on 24 November 2026.

### Decision 6a — Menu-file storage in AWS S3

Developer decision, 24 November 2026: keep menu files in a private AWS S3 bucket, not in Cloudflare R2.

- Terraform creates the bucket in `ap-southeast-1` in the main stack (F-10.3). The bucket has encryption, blocked public access, and a policy that refuses connections without HTTPS.
- The backend uses short-lived credentials for a dedicated menu role. This role can list the menu bucket and read, write, and delete its objects. Only the backend receives these credentials.
- The backend change (F-10.4):
  - The storage region becomes a setting. The code no longer fixes it to `us-east-1`.
  - When the endpoint setting is empty, the client uses the standard AWS endpoint of the region.
  - When the access key settings are empty, the client uses the AWS profile for menu storage.
  - Local Compose keeps SeaweedFS, its endpoint, and its keys. Local behavior does not change.
- The storage rules of [D-01-D-02 Decision 9](D-01-D-02-dining-menus.md#decision-9--file-handling) and TDD §7.2 do not change. Only the backend serves files. The bucket stays private.
- Cost: less than USD 0.05 a month at demo volume.

### Decision 7 — Configuration and secrets

- The backend uses a new Spring profile, `demo` (named `cloud` before ENV-01). The `local` profile does not change.
- Keep these values as `SecureString` parameters in Parameter Store under `/cruise-portal/demo/`:
  - The PostgreSQL user and password.
  - The staff identity encryption key, the staff identity matching key, and the passenger PIN lookup key.
  - The Cloudflare Tunnel token.
- The server reads the parameters through its instance role at deploy time. Secret files get mode `0400` and are mounted read-only, as in local Compose. No secret goes into an image, the repository, or a log.
- GitHub keeps the AWS deploy role ARN as an environment variable in the `demo` environment. GitHub needs no Cloudflare token.
- The developer must authorize the generation of each secret value before it is generated (AGENTS.md).
- Put the PostgreSQL dump and the three key files in one archive. Upload the archive to the private backup bucket with SSE-S3 encryption. A restored database needs these keys to match staff identities and passenger PINs.

### Decision 8 — Terraform

- **Bootstrap stack (F-10.2).** The developer applies it once with administrator credentials. It creates:
  - An S3 state bucket with versioning, encryption, blocked public access, and S3 native state locking.
  - The GitHub OIDC identity provider.
  - The deploy role. Its trust policy permits only the `demo` environment of this repository. The repository uses GitHub immutable subject claims, so the subject is `repo:zylee5@76907194/cruise-portal@1436882683:environment:demo` (corrected on 26 November 2026, F-10.8. Environment renamed in ENV-01).
- **Main stack (F-10.3).** It uses the bootstrap state bucket and creates:
  - A VPC with one public subnet and an internet gateway.
  - The security group with no inbound rules.
  - The EC2 instance on an Amazon Linux 2023 ARM64 image, with an encrypted EBS volume.
  - An instance role with only these permissions: Systems Manager core, ECR pull, Parameter Store read for `/cruise-portal/demo/`, permission to assume the menu role, S3 write for the backup bucket, and CloudWatch agent.
  - An ECR repository. Its lifecycle rule keeps at least the current and the previous backend image.
  - F-10.6 adds an ECR repository for each SPA image, with the same rules. The instance role can pull from these repositories too.
  - The private menu-file bucket of Decision 6a.
  - The private backup bucket with encryption and a 7-day expiry rule.
  - An AWS Budgets monthly budget of USD 15, with alerts at 80% and 100%. The budget sends email only. It does not stop spending.
  - The two server schedules and the scheduler role of Decision 1a.
- Terraform does not manage Cloudflare resources in this task. F-10.6 records them in its report.
- Use exact provider versions and commit the lock file.

### Decision 8a — Main stack details

Developer decisions, 25 November 2026 (F-10.3):

- The developer applies the main stack from a workstation with administrator credentials. GitHub Actions does not run Terraform.
- The main stack keeps its state in the bootstrap state bucket, under its own key.
- The server disk is the root volume: encrypted `gp3`, 20 GiB. The database uses this disk.
- A first-boot script installs only Docker and a pinned Docker Compose plugin. The script checks the plugin checksum. Later tasks install all other software.
- Terraform reads the latest Amazon Linux 2023 ARM64 image when it creates the server. Terraform ignores later image and first-boot script changes. A new image release must not replace the server or delete the database.
- ENV-01.1 (developer decision, 27 November 2026): Terraform also ignores `associate_public_ip_address` on the server. A stopped server has no public address. AWS then reports the value as `false`, and a plan proposed to replace the server. The server keeps its automatically assigned address when it runs (Decision 1a). A change to this setting needs a new server and developer approval.
- The server requires IMDSv2 with a hop limit of one. Application containers use the Compose bridge and cannot obtain the host identity.
- The server has termination protection.
- The host renews the menu credentials before expiration. It replaces the credential file atomically. A failed renewal preserves the previous file.
- The budget measures cost before credits. With credits included, the cost is zero and no alert is sent.
- The deploy role gets its permissions in F-10.7, when the workflows exist. The main stack holds these permissions.
- CI runs `terraform fmt -check` and `terraform validate` for each stack in `infra/` (folders changed in Decision 14).
- The developer supplies the alert email address in an ignored `terraform.tfvars` file (U2). The address does not go into the repository.

### Decision 9 — Deploy workflow

- A new GitHub Actions workflow starts only by manual dispatch, from `main`, in the `demo` environment.
- It builds the backend runtime image for `linux/arm64` from the existing Dockerfile on a GitHub `ubuntu-24.04-arm` runner and pushes it to ECR with the full commit SHA as its tag. An image tag that already exists is not built again.
- When the server is stopped, the workflow fails before the image build and tells the developer to start the server first.
- It deploys through Systems Manager Run Command using the Terraform-managed custom document `cruise-portal-demo-deploy` (`infra/demo/terraform/ssm.tf`, `SEC-10`) rather than `AWS-RunShellScript`. The document embeds the 7 server files via `filebase64(...)` and accepts only strictly regex-validated `DeployTag` and `Registry` parameters. Changes to `infra/demo/compose.yaml` or `infra/demo/server/*` take effect on the demo server after `terraform apply`. The script reads the parameters, pulls the images, and runs `docker compose up`. It changes nothing when a parameter read or an image pull fails.
- Flyway runs at backend start, as it does locally.
- The script checks `/api/v1/health` on the Compose network. The workflow then checks it through both public hostnames. The workflow fails when a check does not pass within a set time.
- It builds the passenger and staff runtime images for `linux/arm64` and pushes them to ECR with the commit SHA as their tag. The server runs them with the backend.
- An optional `image_tag` input deploys an earlier image again without a build. It records the previous image tag in the job summary for recovery. A revert to an earlier image does not undo a migration (TDD §8.1.1).
- Pull-request CI does not change. F-03 now permits this separate deploy workflow.

### Decision 10 — Demo data

Developer decision, 26 November 2026. This decision replaces the earlier fixture-loader workflow.

- **One demo seeder.** A single `DemoSeeder` builds one coherent fictional dataset. Local development and the cloud use the same seeder. Developer decision, 26 November 2026 (option A):
  - F-10.8 removes the parts that exist only for the local demo: `load-staff-data.sh`, `load-fictional-data.sh`, `load-dining-data.sh`, `load-m3-data.sh`, `complete-staff-data.sh`, the M3 fixture loader and its test, the `passenger-loader` service and Dockerfile target, and the README sections that load demo data. One `load-demo-data.sh` runs the seeder locally.
  - The SQL fixtures and the staff and passenger PIN fixture code that automated tests use stay as test fixtures. They are not demo data. A later task can move the tests to the seeder.
- **The seeder is not in the backend runtime image** (plan F-04: test-only data is not published to production). It is in a separate `fixtures` image, built by the Deploy workflow for `linux/arm64` with the same tag as the deployed images, in a fourth ECR repository.
- **Content:**
  - One ship and one voyage that is always active: from the day before the reset to three days after it, in ship-local dates.
  - Two published account sets (developer decision, 26 November 2026: a second set avoids a wait when a login limit restricts an account). Staff IDs, passwords, booking references, and PINs are fixed and documented in the README. Each set has:
    - An administrator: `audit.read`, `staff.accounts.manage`, `staff.roles.manage`, `staff.assignments.manage`, and `dining.restaurants.manage`.
    - A restaurant manager: `dining.sessions.manage`, `dining.menus.manage`, and `dining.reservations.access` at one restaurant.
    - An entry host: `dining.attendance.scan` and `dining.reservations.access` at one restaurant.
    - Its own booking group with two adults and one minor who cannot reserve alone.
  - Issue passenger sign-in credentials only to the published groups and the published ineligible passenger. Background passengers keep cruise cards and dining records.
  - Practice staff accounts that are not published and have no guard. Visitors can edit, disable, and reassign them.
  - One published ineligible passenger who cannot sign in, to show the sign-in rule of F-09 (developer decision, 26 November 2026).
  - Other booking groups.
- **Names (developer decision, 26 November 2026):** the developer approved the names in chat. Names of people, the ship, restaurants, and venues are natural names. They do not contain words such as "Demo", "Test", or "Fictional". All data stays fictional. The README states this. Do not use the names of known real persons.
- The staff portal has no audit screen. The administrator keeps `audit.read`, and no published account has `audit.read` only.
  - Dining sessions across the whole day (breakfast, lunch, dinner, and a late session), so that entry check-in is possible at any time while the server runs.
  - Reservations in every state, menus, and background data, so that every screen has content.
- **Behavior:** the seeder replaces the demo dataset in one transaction. It retains storage cleanup records until deletion succeeds. A failed run changes nothing. The audit log and the history tables are append-only, and their triggers refuse deletion. Only the seeder sets `session_replication_role = replica` for its own transaction, so that it can empty these tables. The application never does this (developer decision, 26 November 2026). The seeder also restarts the Staff ID sequence, so the published Staff IDs stay the same after each reset.
- During reset, retain pending object deletions and queue all remaining menu files in the same transaction. The cleanup worker retries deletions after commit.
- **Reset schedule:** a systemd timer on the server runs the seeder at 08:35, 12:35, and 16:35 `Asia/Kuala_Lumpur` on running days. The README publishes these times. A reset ends all sessions.
- **Manual reset:** the workflow `Reset demo data` runs only from `main`, in the `demo` environment, with the input `RESET`. It runs the same server script through Systems Manager.
- **Logs:** published credentials can appear in the README only. The seeder output contains no password or PIN.
- The developer reviews the published credential values in F-10.8 before they go into the README.

### Decision 11 — Backups and monitoring now (C-02 subset)

- A systemd timer runs `pg_dump` at 19:30 `Asia/Kuala_Lumpur` on each day that the server runs at that time (`StandardOutput=null` on `cruise-portal-backup.service` so randomized object keys are not persisted in `journalctl`, `SEC-10`). The backup script uploads the archive as specified in Decision 7. The `backups` bucket enables S3 versioning and expires current and noncurrent versions after seven days (`SEC-10`).
- This changes "daily" in TDD §8.3 to "each running day". The data cannot change while the server is stopped, so no change goes without a backup for more than one running day.
- After S3 accepts the archive, the backup script publishes `BackupSuccess` in the `CruisePortal` namespace. The backup alarm checks the last 74 completed clock hours and treats missing data as breaching.
- The CloudWatch agent sends memory use and root disk use for the EC2 instance.
- The status, disk, and memory alarms treat missing data as not breaching. A stopped server does not send an alarm.
- Alarms send email through SNS to an address that the developer supplies in F-10.9. The alarms are:
  - EC2 status check failure.
  - Disk use above 80%.
  - Memory use above 90%.
  - No successful backup in 74 hours. This covers the weekend, from Friday 19:30 to Monday 19:30.
- For the F-10.9 restore test, the developer runs the backup script once on the server before task approval. The developer uses workstation AWS administrator credentials to download the archive. Restore the dump in a disposable PostgreSQL 18 container with no published port. Check representative demo rows and the three key files. Remove the test container and local copy, then record the result.
- The monthly restoration schedule and the notification-failure alarm stay in C-02.

### Decision 12 — Domain

Developer decision, 25 November 2026:

- The project uses one domain: `moonvoyager.dev`. The developer registered it with Cloudflare Registrar for one year on 25 November 2026. The developer decides about renewal before the domain expires.
- Cloudflare DNS holds the domain. The tunnel creates the `passenger` and `staff` records.
- Cloudflare gives HTTPS to both hostnames. HTTP requests redirect to HTTPS.
- Each SPA keeps its own hostname, so each session cookie stays host-only (TDD §6.3).
- The domain is not a secret. It can go into the repository after registration.
- When the domain expires, both hostnames stop working. The AWS resources continue to run and cost money until the developer stops them.

### Decision 13 — Guard for the published demo accounts

Developer decision, 26 November 2026. This rule applies only in the cloud demo, with the setting `DEMO_ACCOUNT_GUARD=on`.

- The backend accepts `on` only when the `demo` profile is active. With `on` in any other profile, the backend does not start. The default is `off`.
- The seeder marks each published staff account as guarded.
- For a guarded account, the backend refuses these actions with a clear error, and records the refusal in the audit log:
  - A password change by the account holder.
  - Disable, reactivation, or a temporary password issued by an administrator.
  - A change to the identity details, roles, permissions, or venue assignments of the account (U6, closed).
  - A change to, or the deletion of, a role that a published account holds. Role previews stay available. Practice accounts have their own roles.
  - A menu file upload by any staff account (amended 2 December 2026 by [SEC-05](SEC-05-menu-upload-hardening.md): when `DEMO_ACCOUNT_GUARD=on`, menu file uploads are refused globally after checking `dining.menus.manage`, regardless of `staff_account.demo_guarded`, with message `"File uploads are blocked in the public demo. The seeded menus stay available."`).
- A password change by the account holder is possible only for a temporary password (F-05 and F-06). The published accounts have permanent passwords, so the guard does not need a separate rule for it.
- The refusal uses the error code `DEMO_ACCOUNT_PROTECTED` (HTTP 403). The audit log records it with the action `DEMO_ACCOUNT_GUARD`. The upload refusal record is written in a separate transaction, so that it stays when the request rolls back.
- All other actions stay available. Visitors can still edit shared data. The scheduled reset repairs it.
- Tests prove that the guard never applies with `off`, and that `on` fails outside the `demo` profile.
- Login limits do not change (F-05 and F-09). The second account set lets a visitor continue when an account is restricted.

### Decision 14 — Environment names, folders, and tags (ENV-01)

Developer decision, 27 November 2026: the project has two environments with these names:

- `local`: the Docker Compose stack on the developer workstation. Its names do not change.
- `demo`: the cloud server of this contract, with fictional data that resets. The name `prod` stays free for a later production environment with real users.

Before ENV-01, the cloud environment had three names: `cloud`, `production`, and `prod`. ENV-01 replaces each of them with `demo`:

| Item | Before | After |
|---|---|---|
| Spring profile | `cloud`, `application-cloud.properties` | `demo`, `application-demo.properties` |
| Profile checks in the backend (Decisions 6 and 13) | `Profiles.of("cloud")` | `Profiles.of("demo")` |
| Server Compose file | `compose.cloud.yaml` | `infra/demo/compose.yaml` |
| Compose project | `cruise-portal-cloud` | `cruise-portal-demo` |
| Server environment file | `/opt/cruise-portal/cloud.env` | `/opt/cruise-portal/demo.env` |
| Frontend nginx files | `cloud-nginx.conf`, `cloud-proxy-headers.inc` | `frontend/nginx/demo/default.conf`, `frontend/nginx/demo/proxy-headers.inc` (Decision 14a) |
| Frontend Dockerfile stage | `cloud-runtime` | `demo-runtime` |
| Proxy test | `tests/local/cloud-proxy.test.mjs` | `tests/proxy/demo-proxy.test.mjs` (Decision 14a) |
| Parameter Store prefix (Decision 7) | `/cruise-portal/prod/` | `/cruise-portal/demo/` |
| Secrets script | `infra/secrets/put-prod-parameters.sh` | `infra/demo/secrets/put-parameters.sh` |
| GitHub environment (Decisions 7, 8, 9, and 10) | `production` | `demo` |
| Workflow concurrency group | `production-server` | `demo-server` |

ENV-01 also writes the new names into these documents:

- The other decisions and sections 3 to 5 of this contract.
- TDD §8.1. ENV-01 also adds the two environment names to it.
- The README and the active plan.

These names do not change:

- The `local` profile and the root `compose.yaml`. Decision 14a moves the files of `tests/local/`.
- The AWS resource names, for example `cruise-portal-server` and the ECR repositories. They do not contain an environment name. A change to many of these names makes Terraform replace the resource. The `Environment` tag identifies the environment instead.
- The server folder `/opt/cruise-portal`, the systemd units, the image tags, and the domain hostnames.
- The approved task reports in `docs/reviews/`. They are historical records.

**Folder layout.** Each cloud environment gets one folder below `infra/`. Shared account setup stays in `infra/bootstrap/`. The main stack of Decisions 6a, 8, and 8a becomes the demo stack:

| Before | After |
|---|---|
| `infra/bootstrap/` | `infra/bootstrap/` (no change) |
| `infra/main/` | `infra/demo/terraform/` |
| `infra/server/` | `infra/demo/server/` |
| `infra/secrets/` | `infra/demo/secrets/` |
| `compose.cloud.yaml` | `infra/demo/compose.yaml` |

CI runs `terraform fmt -check` and `terraform validate` for `infra/bootstrap/` and each `infra/<environment>/terraform/` folder. ShellCheck covers every shell script below `infra/`.

**Terraform state.** The demo stack moves its state from the key `main/terraform.tfstate` to `demo/terraform.tfstate` in the same bucket. The developer runs `terraform init -migrate-state` once. The bucket has versioning, so the previous state stays recoverable. The bootstrap state key does not change.

**Tags.** The AWS provider default tags get an `Environment` tag:

| Stack | `Project` | `Stack` | `Environment` | `ManagedBy` |
|---|---|---|---|---|
| Bootstrap | `cruise-portal` | `bootstrap` | `shared` | `terraform` |
| Demo | `cruise-portal` | `demo` | `demo` | `terraform` |

The server root volume gets the same tags. A tag change updates each resource in place. `terraform plan` must show no resource replacement and no deletion.

**Deploy role trust (Decision 8).** The trust subject changes from `...:environment:production` to `repo:zylee5@76907194/cruise-portal@1436882683:environment:demo`. Only the `demo` environment can assume the deploy role.

**Cutover.** The developer does these steps after the ENV-01 pull request merges. The task report gives the exact commands.

1. Copy each parameter from `/cruise-portal/prod/` to `/cruise-portal/demo/` with the same value and type. Do not generate a new value. The backups need the same three key files (Decision 7).
2. Migrate the demo stack state (see Terraform state). Apply the bootstrap stack, then the demo stack.
3. Create the `demo` GitHub environment with the same deployment branch rule as `production`: the `main` branch only. Copy the `AWS_DEPLOY_ROLE_ARN` variable to it. Delete the `production` environment.
4. Run the Deploy workflow. The deploy script stops the old `cruise-portal-cloud` project and deletes its containers, network, and database volume. Then it starts the `cruise-portal-demo` project. The new database is empty until step 5. Flyway creates the schema.
5. Run the `Reset demo data` workflow. The demo data returns.
6. Do the smoke checks of the task report. Then delete the `/cruise-portal/prod/` parameters.

The deploy script deletes the old project only when it exists. A later deploy does nothing for it.

### Decision 14a — Folders for scripts, test stacks, and nginx files (ENV-01)

Developer request, 27 November 2026: put each support file in a folder that states its purpose. ENV-01 moves the files below. The file contents change only where a path or a file name changes.

**Developer tools.** A developer runs these scripts by hand on the `local` environment. They go from `tests/local/` to `tools/local/`, next to `tools/swagger-ui/`:

| File | Purpose |
|---|---|
| `prepare-staff-secrets.sh`, `prepare-passenger-secret.sh`, `prepare-staff-tls.sh` | First-time local setup (README) |
| `load-demo-data.sh` | Replace the local data with the demo dataset (Decision 10) |
| `reset-staff-password.sh` | Issue a temporary staff password locally (F-06) |
| `make-menu-samples.sh` | Write menu upload sample files (D-01-D-02) |

**Test folders.** The remaining files of `tests/local/` go to one folder for each kind of check. `tests/local/` is then deleted:

| Folder | Files | Purpose |
|---|---|---|
| `tests/verify/` | `compose.verify.yaml`, `test.env`, `load-menu-data.sh`, `verify-fictional-data.sh` | The disposable verification stack and its fixture checks |
| `tests/proxy/` | `compose.proxy.yaml`, `proxy-server.mjs`, `proxy.test.mjs`, `demo-proxy.test.mjs` | The local and demo nginx proxy tests |
| `tests/deploy/` | `server-deploy.test.sh` | The demo server script test |

`tests/ci/`, `tests/e2e/`, and `tests/quality/` do not change.

**nginx files.** The five nginx files go from `frontend/` to `frontend/nginx/`, with one folder for each environment:

| Before | After | Use |
|---|---|---|
| `frontend/nginx/runtime.conf` | `frontend/nginx/runtime.conf` | The default of the `runtime` image stage. The local Compose file replaces it. |
| `frontend/nginx/local/passenger.conf` | `frontend/nginx/local/passenger.conf` | Local HTTPS for the passenger portal |
| `frontend/nginx/local/staff.conf` | `frontend/nginx/local/staff.conf` | Local HTTPS for the staff portal |
| `frontend/nginx/demo/default.conf` | `frontend/nginx/demo/default.conf` | Both SPA images on the demo server (Decisions 3 and 4) |
| `frontend/nginx/demo/proxy-headers.inc` | `frontend/nginx/demo/proxy-headers.inc` | The forwarding headers of Decision 4 |

**Not moved.**

- Files that a tool reads from a fixed place: the root `compose.yaml`, `.env.example`, `README.md`, `AGENTS.md`, `CLAUDE.md`, `PRODUCT.md`, `DESIGN.md`, and the `.github/`, `.codex/`, `.vscode/`, and `.impeccable/` folders.
- Each `Dockerfile`, `.dockerignore`, and package file. They stay next to the code that they build.
- `backend/` build files, `backend/src/main/resources/`, and `backend/src/test/resources/`. Maven reads them from these places.
- `docs/` and `docs/design/`. Approved task reports link to these paths. A move breaks the links.

**References.** ENV-01 changes every path in the scripts, Compose files, CI scripts, the CI workflow, the README, and the D-01-D-02, F-06, and F-10 contracts. ShellCheck covers every shell script below `tests/` and `tools/`. Approved task reports keep the old paths.

### Open items

| ID | Item | Blocks |
|---|---|---|
| U1 | Closed on 25 November 2026. The SPAs no longer use Cloudflare Pages (Decision 3). | Nothing. |
| U2 | Budget and alarm email address. The developer supplies it. Keep it out of the repository. F-10.3: the developer keeps it in an ignored `terraform.tfvars` file (Decision 8a). | F-10.3 budget alert, F-10.9 |
| U3 | Which agent writes the Terraform and the backend changes. The developer decides at each step. F-10.2: Claude (developer decision, 24 November 2026). F-10.3: Claude (developer decision, 25 November 2026). | F-10.3 to F-10.5 |
| U6 | Closed on 26 November 2026. The guard also refuses identity, role, permission, and venue-assignment changes to the published accounts. Practice accounts stay editable (Decision 10). | Nothing. |
| U5 | Closed on 25 November 2026. The developer registered `moonvoyager.dev` (Decision 12). | Nothing. |
| U4 | Closed on 24 November 2026. New-account credits are expected to cover the demo cost until about May 2027. See the [F-10.1 report](../reviews/F-10.1.md). | Nothing. |

## 3. Interfaces and Data

### Server configuration

| Setting | Cloud value or source |
|---|---|
| `SPRING_PROFILES_ACTIVE` | `demo` |
| `MENU_STORAGE_ENDPOINT` | Empty: the standard AWS S3 endpoint of the region |
| `MENU_STORAGE_REGION` | `ap-southeast-1` (new setting, F-10.4) |
| `MENU_STORAGE_BUCKET` | The menu-file bucket name from the Terraform output |
| `MENU_STORAGE_ACCESS_KEY`, `MENU_STORAGE_SECRET_KEY` | Empty. The menu role grants access. |
| `MENU_MALWARE_SCAN` | `off` (D-01-D-02 Decision 9) |
| `POSTGRES_USER`, `POSTGRES_PASSWORD` | Parameter Store |
| `STAFF_IDENTITY_ENCRYPTION_KEY_FILE`, `STAFF_IDENTITY_MATCHING_KEY_FILE`, `PASSENGER_PIN_LOOKUP_KEY_FILE` | Files from Parameter Store, mounted read-only |
| `STAFF_IDENTITY_ZONE` | The ship timezone of the fictional voyage, as in local `.env` |

### Services on the server

| Service | Published host port |
|---|---|
| `postgres` | None |
| `backend` | None |
| `passenger` | None |
| `staff` | None |
| `cloudflared` | None |

F-10.6 adds the `passenger` and `staff` services. The cloud Compose file does not include `menu-storage`, `clamav`, the test services, or `staff-docs`.

## 4. Failure and Consistency Rules

- A deploy that fails its health check leaves the job failed. The developer starts the deploy workflow again with the previous image tag. A migration that already ran stays applied.
- The reset workflow deletes all demo data. It runs only with the `RESET` input and only in the `demo` environment.
- A failed backup upload does not delete the earlier backups. The 74-hour backup alarm reports it.
- A failed parameter read stops the deploy before the running containers change.
- ENV-01: The deploy script reads and checks all parameters and pulls all images before it stops the old project. A failure before that point leaves the old project running.
- ENV-01: The deploy script stops the old project before it starts the new project. Two tunnel connectors must not run at the same time, and the 2-GiB server must not run two stacks.
- ENV-01: A failed start of the new project leaves the job failed and the site unavailable. The developer runs the Deploy workflow again. The old database volume is gone, so recovery is a new deploy and a reset, not a return to the old project.

## 5. Acceptance Checks

1. `terraform plan` shows no change after `apply` for both stacks.
2. The security group has no inbound rules. A connection to ports 22 and 8080 on the public address fails.
3. The deploy role cannot be assumed from a branch or a pull request. It can be assumed only from the `demo` environment.
4. The deployed backend image is `linux/arm64` and its tag is the deployed commit SHA.
5. Through each SPA hostname, over HTTPS, these work:
   - Staff and passenger sign-in.
   - The session cookie is `Secure`, `HttpOnly`, `SameSite=Lax`, and host-only.
   - A state-changing request without `X-CSRF-TOKEN` gets `403`.
6. A passenger cookie does not authenticate a staff request, and a staff cookie does not authenticate a passenger request.
7. A request with a false `X-Forwarded-For` header does not change the address that the login limits use.
8. `/docs` on the staff hostname does not show the API reference.
9. A staff member publishes a menu PDF in the cloud. The file record shows that the malware scan was skipped. A file with too many pages still fails with `TOO_MANY_PAGES`.
10. A second deploy of the same commit runs no new migration and passes the health check.
11. The reset workflow and the scheduled reset restore the fictional data. No password or PIN appears in an Actions log or in the server output.
12. One backup restores into an isolated database.
13. The Gitleaks and dependency scans pass for every F-10 pull request.
14. An HTTP request to each hostname redirects to HTTPS. The backend and PostgreSQL have no public hostname.
15. Each published account can sign in through its hostname. A guarded action fails with the guard error, and the same action succeeds locally without the guard.
16. The schedules start the server at 08:30 and stop it at 20:00 `Asia/Kuala_Lumpur` on weekdays. After a scheduled start, sign-in works without a deploy. A stopped server sends no alarm.
17. ENV-01: No tracked file outside `docs/reviews/` uses the old names of Decision 14 for the cloud environment. General explanations can still use the words "cloud" and "production".
18. ENV-01: `terraform plan` for each stack shows only tag changes, the trust-subject change, and the parameter-path change. It shows no resource replacement and no deletion. After `apply`, `terraform plan` shows no change.
19. ENV-01: The deploy role can be assumed only from the `demo` environment. A job in another environment fails to get AWS credentials.
20. ENV-01: The server-deploy test proves two results. The first deploy deletes the old project, its volume, `cloud.env`, and `compose.cloud.yaml`. A second deploy succeeds and does not try to delete them again.
21. ENV-01: After the cutover, each published account can sign in through its hostname, and the backup job publishes `BackupSuccess`.
22. ENV-01: `tests/local/` does not exist, and no tracked file outside `docs/reviews/` refers to a path that Decision 14a moves. Full local verification passes, and the local stack starts with the moved nginx files.
