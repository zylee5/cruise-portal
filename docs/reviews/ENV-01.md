# ENV-01 — Name the cloud environment `demo`

**Status** — Approved

## Summary

The cloud environment has one name, `demo`, in the Spring profile, Compose project, server files, Parameter Store prefix, GitHub environment, and workflows. Its files are in `infra/demo/`. Terraform tags each resource with `Environment`. The first deploy after merge deletes the old `cruise-portal-cloud` project. Support files are in folders by purpose: `tools/local/`, `tests/verify/`, `tests/proxy/`, `tests/deploy/`, and `frontend/nginx/`. See the [F-10 contract](../contracts/F-10-cloud-deployment.md), Decisions 14 and 14a.

## Changes made

- Moved `infra/main`, `infra/server`, `infra/secrets`, and `compose.cloud.yaml` into `infra/demo/`. Renamed the profile, nginx, Dockerfile-stage, and proxy-test files.
- [deploy.sh](../../infra/demo/server/deploy.sh) deletes the old project, volume, network, and files after all reads and pulls succeed, and before the new project starts.
- [put-parameters.sh](../../infra/demo/secrets/put-parameters.sh) has a one-time `copy-from-prod` command.
- Terraform: `Environment` tags, `demo` trust subject, `/cruise-portal/demo` read path, state key `demo/terraform.tfstate`.
- Decision 14a: moved the six hand-run scripts of `tests/local/` to `tools/local/`, and the rest to `tests/verify/`, `tests/proxy/`, and `tests/deploy/`. Moved the five nginx files to `frontend/nginx/` (`runtime.conf`, `local/`, `demo/`). Updated the paths in Compose, the Dockerfile, CI, and the contracts.
- CI checks both new Terraform stack paths and all shell scripts below `tests/`, `tools/`, and `infra/` (23 scripts).
- Updated the TDD §8.1, the README, and the F-10 and D-01-D-02 contracts.

## Automated verification

27 November 2026:

- `bash tests/deploy/server-deploy.test.sh` (then `tests/local/`): passed, 9 sections. New section 1a proves that the old project stops before the new one starts, and that the old volume and files are deleted. Section 2 proves that the second deploy deletes nothing.
- `bash tests/ci/quality.sh`: passed. ShellCheck found no issues. `terraform fmt` and `terraform validate` passed for `infra/bootstrap/` and `infra/demo/terraform/`.
- `bash tests/ci/verify.sh`: passed. Backend 281 tests, frontend 80 and 164 component tests, 90 browser tests, and 10 proxy tests. The 1 failed browser test is the deliberate CI failure probe. [MenuDemoSettingsTests](../../backend/src/test/java/com/cruiseportal/dining/MenuDemoSettingsTests.java) and [DemoAccountGuardTests](../../backend/src/test/java/com/cruiseportal/staffaccess/DemoAccountGuardTests.java) prove that `off` and `on` work only in the `demo` profile. [demo-proxy.test.mjs](../../tests/local/demo-proxy.test.mjs) checks the renamed nginx files.
- The local backend was rebuilt. Its health check returned `UP`.

After Decision 14a, 27 November 2026:

- `bash tests/ci/quality.sh`: passed. ShellCheck covered 23 scripts in `tests/`, `tools/`, and `infra/`.
- `bash tests/ci/verify.sh`: stopped at the developer's request before the browser, proxy, and deploy steps. Before the stop, the backend (281), frontend (80 and 164), and both fixture-loader checks passed. Pull-request CI runs the full verification.
- The local `passenger` and `staff` containers were rebuilt with `frontend/nginx/local/`. Both portals returned `200` over HTTPS, and the health check through the passenger portal returned `UP`.

## Manual verification

Do the cutover after merge, from the repository root on `main`, with the `cruise-admin` profile (`aws sso login --profile cruise-admin`):

1. Copy the parameters. Expect six `Copied` lines and six names in the list:
   `AWS_PROFILE=cruise-admin bash infra/demo/secrets/put-parameters.sh copy-from-prod`, then `... list`.
2. Bootstrap: `cd infra/bootstrap`, `AWS_PROFILE=cruise-admin terraform plan`. Expect in-place changes only: tags, the trust subject `environment:demo`, and the role description. Then `terraform apply`.
3. Demo stack: `cd ../demo/terraform`, `AWS_PROFILE=cruise-admin terraform init -migrate-state`, and answer `yes` to copy the state. Then `terraform plan`. Expect in-place tag changes and the `/cruise-portal/demo` read path, with no replacement or deletion. Then `terraform apply`, and `terraform plan` again to see no change.
4. GitHub environment:
   - `gh api -X PUT repos/zylee5/cruise-portal/environments/demo -F 'deployment_branch_policy[protected_branches]=false' -F 'deployment_branch_policy[custom_branch_policies]=true'`
   - `gh api -X POST repos/zylee5/cruise-portal/environments/demo/deployment-branch-policies -f name=main -f type=branch`
   - `gh variable set AWS_DEPLOY_ROLE_ARN --env demo --body "$(terraform -chdir=infra/bootstrap output -raw github_deploy_role_arn)"`
   - `gh api -X DELETE repos/zylee5/cruise-portal/environments/production`
5. Run the Deploy workflow from `main`. The server output must show `Old project: cruise-portal-cloud stopped and deleted.`
6. Run `Reset demo data` with `RESET`. Sign in with a published staff account and a published passenger group on both hostnames.
7. Delete the old parameters: `AWS_PROFILE=cruise-admin aws ssm delete-parameters --region ap-southeast-1 --names /cruise-portal/prod/postgres-user /cruise-portal/prod/postgres-password /cruise-portal/prod/staff-encryption-key /cruise-portal/prod/staff-matching-key /cruise-portal/prod/passenger-pin-lookup-key /cruise-portal/prod/cloudflare-tunnel-token`
8. After the next 19:30 backup, check that `BackupSuccess` is in CloudWatch (acceptance check 21).

## Issues / review notes

- Flyway migrations V14 and V15 still say "cloud profile" in comments. A change to an applied migration breaks the Flyway checksum, so they stay as they are.
- The developer approved the task in chat on 27 November 2026 and asked for the PR before the second full local run ended. Pull-request CI gives the full-verification result after Decision 14a.
- Terraform plan and apply need developer credentials. They are not run yet. Acceptance checks 18, 19, and 21 depend on the cutover.
- Between the merge and cutover step 4, the manual workflows cannot get AWS credentials. The site continues to run.
- Cutover step 4 deletes the demo database. The reset in step 6 fills it again. The backups stay readable because the keys keep their values.
- Contract cutover step 3 now also copies the `main` branch rule of the `production` environment. This keeps the existing protection.
- The old state object `main/terraform.tfstate` stays in the versioned bucket after the migration.
