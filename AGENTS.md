# AGENTS.md — Cruise Portal

## Project Overview

Cruise Portal provides passenger services and selected crew operations for one ship across multiple voyages. Follow the scope and data restrictions of the active implementation phase. The approved TDD defines the technology stack and architecture.

## Sources of Truth

- `PRD_v*.md`: Product behavior, business rules, phase scope, and open product decisions.
- `TDD_v*.md`: Approved technical design, architecture, and implementation constraints.
- `IMPLEMENTATION_PLAN_Phase*.md`: Tasks, execution order, acceptance checks, and approvals for the active phase.
- Approved feature contracts: Final feature-specific implementation details.

Identify the current **approved** document versions and **active phase** from document status and developer instructions; do not assume the highest version or phase number is authoritative. Ask if the applicable source is unclear. Read relevant sections as needed rather than duplicating them here.

## Agent Responsibilities

- Codex handles backend work only. It may read frontend code to inform backend design.
  Codex must not create, modify, or delete frontend files or browser tests.
- Claude Code and Antigravity handle full-stack work across frontend, backend, infrastructure, and integration.
- Keep one task, branch, and report. Only one agent writes at a time.
  Each agent records its changes and verification results under its name in the shared report.
- Keep existing approval gates. Add no handoff documents or stage approvals.
- For combined multi-agent tasks, the finishing agent handles final verification, reporting, and delivery.

## Essential Guardrails

- Do not invent missing business rules or treat examples or unfinished contracts as approved decisions.
- Before implementing a task, check whether an approved feature contract is required. If required and missing or unapproved, draft or update it using the relevant PRD, TDD, implementation plan, and existing codebase. Identify unresolved product or technical decisions without inventing solutions. Present the contract for developer review and obtain explicit approval before implementing the dependent task. Continue independent authorized work when possible.
- Follow the TDD's architecture, security, and data-consistency constraints, and the active plan's scope and verification requirements. Do not implement future-phase work without authorization.
- Follow the active implementation plan one task at a time. Respect its developer-approval gates before committing, merging, marking a task complete, or starting the next task.
- Follow the TDD §2.2 backend feature structure. Make a backend class package-private unless another package of its module uses it. Do not add an interface for a class with one implementation.

## Feature Contracts

- For tasks that need a contract, use [the contract template](docs/contracts/TEMPLATE.md).
- Keep one contract per feature or closely related workflow.
- Reference shared requirements. Retain only feature-specific details and omit inapplicable sections.
- Keep implementation history and executed test results in the task report.
- Apply the format to new contracts. Reformat existing contracts only when revising their content.

## Task Branches and Automatic Merging

Use one short-lived `task/<task-id>-<description>` branch per implementation task. Do not implement directly on `main`.
You can combine small tasks so CI runs one time. Treat them as one task with the ID `<first-id>-<last-id>`, for example `R-07.4-R-07.5`.
Contract approval authorizes implementation only. Follow this sequence:

1. Run the applicable local checks.
2. Present the Task Completion Report.
3. Obtain explicit task-completion approval in chat. This authorizes commit, push, pull request, and squash merge without separate merge approval.
4. Update the approved report and plan status. Commit, push, and open a pull request.
5. Enable squash auto-merge when available. Required PR checks must pass before GitHub merges the pull request.
6. Provide the PR link and an available GitHub Actions link. End the turn. Do not start another task in that turn, even if already authorized.

GitHub CI runs on pull requests targeting `main` and on manual dispatch.
Do not poll or wait for PR checks or merge completion unless the developer requests it.
The developer will report CI errors. CI or merge completion is not a gate for the next authorized task.

Never bypass required checks or branch protections. Obtain renewed task-completion approval for substantive corrections after approval.

Do not add `Co-authored-by` trailers or other AI attribution to commit messages, pull request titles, or pull request descriptions. Before you enable squash auto-merge, make sure that the squash commit message does not contain these trailers.

## Releases

Create a GitHub Release only when requested, and only for a commit on `main` that passed `Deploy`.

- Use SemVer (`vMAJOR.MINOR.PATCH`): increase `MAJOR` for a new phase or breaking change, `MINOR` for features or milestones, and `PATCH` for fixes or maintenance. Use `v0.x.y` with `--prerelease` before Phase 1 acceptance, and `v1.0.0` at Phase 1 acceptance.
- Check `gh release list` and commits since the previous release to select the next version, unless the developer specifies one.
- Create a draft first with `gh release create <tag> --target <deployed-sha> --generate-notes --draft` (plus `--prerelease` for `v0.x.y`), with no AI attribution. Share the draft link for review. Publish immediately only if requested.
- Keep ECR image tags as 40-character commit SHAs. Do not change versions in `pom.xml` or `package.json`.

## Verification

- Run relevant [local checks](README.md#run-checks-locally). Small changes may skip local tests if required PR CI runs the applicable tests and blocks merging on failure. Do not run concurrent copies.
- Use `verify.sh --local` for backend, database, and frontend component tests. Required PR CI runs full verification, except for documentation-only pull requests (see README).
- When a source change is complete, rebuild only the changed services in the running local stack. Do not start a stack that is not running.
- Run full `verify.sh` locally when browser tests, proxy checks, fixture loaders, their configuration, or verification tooling changes.
- Run both security scripts locally when dependencies, security tooling, or security configuration change. Required PR CI runs both scripts for every PR.
- Reject every vulnerability severity, including findings without fixes, for application dependencies (`npm` lockfiles including development dependencies, `backend.jar`, and `/opt/fixture-libs`).
- Scan OS packages (`--pkg-types os`) in the built `backend` (`runtime`) and `frontend` (`demo-runtime`) container images, save the complete JSON report, and reject any fixable `HIGH` or `CRITICAL` OS vulnerability. Missing reports, incomplete coverage, and scanner errors must fail.
- Keep coverage checks current.
- Redact all secret-scan output. Use `--redact=100` for Gitleaks. Exclude ignored local secrets from scan inputs.
- Keep application base images and scanner images pinned by digest and GitHub Actions pinned by commit.

## Technical Writing — ASD-STE100

Proactively use the `asd-ste100` skill when writing or revising technical documentation, feature contracts, and agent-facing instructions.

- Use Strict mode for instructions and error messages.
- Use STE-flavored mode for explanatory documentation and run/verification instructions.
- Use natural, concise prose for project overview and showcase content in `README.md`.
- Preserve all requirements, business rules, conditions, terminology, and technical precision.
- Never change approved decisions or invent missing rules.
- Do not apply the skill to source code.
- Skip the skill when technical writing is not involved.

## Task Reports and Documentation

Create documentation files only when explicitly requested or required by these project instructions.
Use existing documents for setup and verification instructions.

After each implementation task, maintain one **Task Completion Report** at `docs/reviews/<task-id>.md`. Include the task ID, title, and status: `Ready for review`, `Blocked`, or `Approved`.

Use this format:

1. **Summary:** Describe the implemented functionality and observable result.
2. **Changes Made:** Summarize important changes and the main affected modules or files.
3. **Automated Verification:** List executed commands, outcomes, and available test counts. Identify failed or blocked checks. Claim success only with execution evidence. Identify the exact tests executed, link to their source files, and briefly describe the behavior checked. Identify important test variations when applicable.
4. **Manual Verification:** Give prerequisites, test data, review steps, and useful expected results. Use the Docker-based local environment when applicable. Omit this section when not applicable.
5. **Issues / Review Notes:** Identify incomplete work, failed checks, untested behavior, important risks, and deviations from approved requirements. State `None` when there are no known issues.

Reporting rules:

- Record failed tests under **Automated Verification** and **Issues / Review Notes**. Use `Blocked` if failures prevent task completion.
- Normally use 100–200 words. Report actual results, not intended results.
- Reference authoritative documents instead of repeating requirements. Do not repeat full acceptance criteria. Include full logs only to explain failures.
- Update the same report after corrections. Preserve earlier verification results and their dates when they differ from current results.
- After explicit developer approval, set the status to `Approved`. Follow the approval gates in **Essential Guardrails**.
- Keep `README.md` concise and high-level: project overview, key highlights, quick-start summaries, and folder overview. Place detailed setup, operational, and verification guides in `docs/local-development.md`.

In the final chat response, briefly summarize functionality, automated verification, and blockers or important issues. State when there are no issues. Include a compact table of every file changed for the task: path, change type, and one-line purpose. Link existing files. Exclude unrelated changes. Link to the report and request developer review and approval. Do not repeat the full report.

## Credentials and Secrets

For development, deployment, or environment configuration, ask me to provide or explicitly authorize the generation of required credentials and secrets. Never independently invent, generate, or choose credential values.

You may prepare configuration templates (such as `.env.example`) with placeholders, but must ask me before populating actual credential values.

This restriction does not apply to fictional credentials used exclusively in isolated, disposable automated tests.

Store secrets securely. Never hardcode, commit, log, or expose them.
