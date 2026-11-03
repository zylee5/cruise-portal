# Continuous integration and task merging

The [workflow](../.github/workflows/ci.yml) runs only on pushes to `main` and manual dispatch.
Task-branch pushes and pull-request events do not start CI runs.
It has three independent checks: **Code quality**, **Build and verify**, and **Security**.
Each job runs on Ubuntu 24.04 with read-only repository permissions. Checkout does not retain credentials.
CI does not deploy applications or require production secrets.

## Run the checks locally

Prerequisites: Docker with Compose, Bash, and internet access for image and database downloads.
Run these commands from the repository root, one command at a time:

```sh
bash tests/ci/quality.sh
bash tests/ci/verify.sh
bash tests/ci/security-checks.sh
bash tests/ci/security.sh
```

Do not run concurrent local copies. The build checks use the `cruise-portal-ci` and `cruise-portal-ci-proxy` projects.
They use fictional test credentials, temporary PostgreSQL storage, and no published application ports.
They do not use the developer's `.env` file or application database volume.

Code quality checks include ESLint, Checkstyle, Actionlint, and ShellCheck. Disposable fixtures check rejection of lint violations.
See the [lint-tool notes](../tests/quality/README.md) for dependency constraints and temporary workarounds.

Build verification runs backend, component, browser, and proxy tests. Browser checks wait for healthy responses through both portals.
Three disposable mutations check rejection of a failed JUnit test, an invalid migration, and a forbidden module dependency.
Another fixture checks report retention and preservation of exit code 73 after container removal.
A forced browser failure checks saved JUnit, HTML, screenshots, and traces after container removal.

## Security policy

Gitleaks checks tracked working files and Git history. Ignored local files are excluded from the source copy.
Use `--redact=100` for all Gitleaks commands. Never publish raw secret values.
Trivy scans all four npm lockfiles, including development dependencies, and runtime libraries in the packaged backend JAR.
The npm scan uses filesystem mode. The JAR scan uses rootfs mode because filesystem mode excludes Java archives.
Coverage checks reject omitted lockfiles and unrecognized archives. See [Trivy coverage](https://trivy.dev/docs/latest/coverage/language/).

Every vulnerability finding blocks the check, regardless of severity or available fixes.
Missing reports, malformed reports, incomplete coverage, and scanner errors also fail.
The scanner collects the complete vulnerability report before the policy evaluates it. Its collection exit code does not determine policy success.
No exception lists or automatic dependency upgrades are configured. Report blockers for developer review.

Scanner images and utility containers use immutable digests in `tests/ci/tools.sh`.
GitHub Actions use exact commit hashes. No additional scanner credentials are required.
The disposable input directories are removed after scanning. The named Trivy cache retains only public scanner databases.

## Reports

Local reports are in the ignored `reports/` directory. Each script replaces its own previous results.
Maven and Vitest produce JUnit reports. Playwright produces JUnit and HTML reports, screenshots, and traces for failures.
The collector copies reports before removing stopped containers. A collection or cleanup failure cannot make a failed command pass.
Deliberate rejection tests use separate report directories under `expected-failures/` and `quality/java-fixture/`.
Their expected failures do not count as application test failures.

GitHub uploads available reports after success or failure. Artifact retention is 14 days, subject to repository limits.
Abrupt runner loss can prevent collection. See [GitHub artifacts](https://docs.github.com/en/actions/tutorials/store-and-share-data).

## Task approval and auto-merge

1. Use a short-lived `task/<task-id>-<description>` branch.
2. Implement the task. Run the applicable local checks.
3. Present its completion report. Obtain explicit developer approval before committing or publishing changes.
4. Update the approved report and task status. Commit, push, and open a pull request.
5. Squash-merge the approved pull request. Use auto-merge when GitHub offers it. No separate merge approval is required.
6. Confirm the completed merge. GitHub deletes the merged task branch.
7. Provide the GitHub Actions page or run link and stop. Inspect CI results only when the developer explicitly requests it.

Do not poll or wait for post-merge CI results. CI completion is not a gate for the next authorized task.

Request renewed review for substantive changes after approval. Do not bypass failed checks.
Task approval occurs in chat. GitHub requires no independent reviewer approval for this solo workflow.
Only enable auto-merge after chat approval, because GitHub cannot enforce that chat approval itself.


The developer approved post-merge GitHub CI on 3 November 2026.
GitHub CI runs after a task pull request merges into `main`, or through manual dispatch.
No GitHub CI checks are required before merging. Local verification before task approval remains required.
The [ruleset payload](../.github/main-ruleset.json) retains active enforcement, pull requests, squash merges, and resolved conversations.
It also retains zero independent reviewer approvals, an empty bypass list, and force-push/deletion protection for `main`.
Removing required status checks also removes their strict up-to-date-branch requirement.

The JSON payload does not update GitHub automatically. Apply the same change in the live ruleset before merging under this policy.
For the existing `main-quality-gates` ruleset, clear **Require status checks to pass** and save the change.
Keep the other configured rules. Verify the saved ruleset before publication or merge.
