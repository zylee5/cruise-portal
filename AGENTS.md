# AGENTS.md — Cruise Portal

## Project Overview

Cruise Portal provides passenger services and selected crew operations for one ship across multiple voyages. Follow the scope and data restrictions of the active implementation phase. The approved TDD defines the technology stack and architecture.

## Sources of Truth

- `PRD_v*.md`: Product behavior, business rules, phase scope, and open product decisions.
- `TDD_v*.md`: Approved technical design, architecture, and implementation constraints.
- `IMPLEMENTATION_PLAN_Phase*.md`: Tasks, execution order, acceptance checks, and approvals for the active phase.
- Approved feature contracts: Final feature-specific implementation details.

Identify the current **approved** document versions and **active phase** from document status and developer instructions; do not assume the highest version or phase number is authoritative. Ask if the applicable source is unclear. Read relevant sections as needed rather than duplicating them here.

## Essential Guardrails

- Do not invent missing business rules or treat examples or unfinished contracts as approved decisions.
- Before implementing a task, check whether an approved feature contract is required. If required and missing or unapproved, draft or update it using the relevant PRD, TDD, implementation plan, and existing codebase. Identify unresolved product or technical decisions without inventing solutions. Present the contract for developer review and obtain explicit approval before implementing the dependent task. Continue independent authorized work when possible.
- Follow the TDD's architecture, security, and data-consistency constraints, and the active plan's scope and verification requirements. Do not implement future-phase work without authorization.
- Follow the active implementation plan one task at a time. Respect its developer-approval gates before committing, merging, marking a task complete, or starting the next task.

## Feature Contracts

- For tasks that need a contract, use [the contract template](docs/contracts/TEMPLATE.md).
- Keep one contract per feature or closely related workflow.
- Reference shared requirements. Retain only feature-specific details and omit inapplicable sections.
- Keep implementation history and executed test results in the task report.
- Apply the format to new contracts. Reformat existing contracts only when revising their content.

## Task Branches and Automatic Merging

Use one short-lived `task/<task-id>-<description>` branch per implementation task. Do not implement directly on `main`.
Contract approval authorizes implementation only. Follow this sequence:

1. Run the applicable local checks.
2. Present the Task Completion Report.
3. Obtain explicit task-completion approval in chat. This authorizes commit, push, pull request, and squash merge without separate merge approval.
4. Update the approved report and plan status. Commit, push, and open a pull request.
5. Squash-merge the pull request. Use auto-merge when available, after task-completion approval.
6. Check that the pull request merged.
7. Provide a GitHub Actions link and end the turn. Do not start another task in that turn, even if already authorized.

GitHub CI runs after merges into `main` and on manual dispatch. Do not require GitHub CI checks before merging.
Do not poll or wait for CI results unless the developer explicitly requests it.
CI completion is not a gate for the next authorized task.

Never bypass required checks or branch protections. Obtain renewed task-completion approval for substantive corrections after approval.

## Verification

- Run applicable [local checks](README.md#run-checks-locally). Do not run concurrent copies.
- Reject every vulnerability severity, including findings without fixes. Missing reports, incomplete coverage, and scanner errors must fail.
- Scan all npm lockfiles, including development dependencies, and runtime JAR libraries. Keep coverage checks current.
- Redact all secret-scan output. Use `--redact=100` for Gitleaks. Exclude ignored local secrets from scan inputs.
- Keep scanner images pinned by digest and GitHub Actions pinned by commit.

## UI/UX Design — Impeccable

Proactively use the globally installed Impeccable skill for tasks involving meaningful frontend UI/UX work.

- Read `PRODUCT.md` and `DESIGN.md` when available.
- Use `shape` before implementing substantial new screens or interaction workflows.
- Follow approved design decisions in `DESIGN.md`.
- Use `critique`, `audit`, `harden`, and `polish` when relevant to improve implemented interfaces.
- Document approved reusable design decisions in `DESIGN.md`.
- Skip Impeccable for backend-only, infrastructure, database, and other non-UI tasks.
- Keep design work within the active task scope and existing developer approval process.

## Technical Writing — ASD-STE100

Proactively use the `asd-ste100` skill when writing or revising technical documentation, feature contracts, and agent-facing instructions.

- Use Strict mode for instructions and error messages.
- Use STE-flavored mode for explanatory documentation.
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
3. **Automated Verification:** List executed commands, outcomes, and available test counts. Distinguish passed, failed, and skipped checks. Identify applicable tests that could not run and explain why. Claim success only with execution evidence. Identify the exact tests executed, link to their source files, and briefly describe the behavior checked. Identify important test variations when applicable.
4. **Manual Verification:** Give prerequisites, test data, review steps, and useful expected results. Use the Docker-based local environment when applicable. Omit this section when not applicable.
5. **Issues / Review Notes:** Identify incomplete work, failed checks, untested behavior, important risks, and deviations from approved requirements. State `None` when there are no known issues.

Reporting rules:

- Record failed tests under **Automated Verification** and **Issues / Review Notes**. Use `Blocked` if failures prevent task completion.
- Normally use 100–200 words. Report actual results, not intended results.
- Reference authoritative documents instead of repeating requirements. Do not repeat full acceptance criteria. Include full logs only to explain failures.
- Update the same report after corrections. Preserve earlier verification results and their dates when they differ from current results.
- After explicit developer approval, set the status to `Approved`. Follow the approval gates in **Essential Guardrails**.
- Limit `README.md` to the application description, run instructions, and a high-level overview of project folders.

In the final chat response, briefly summarize functionality, automated verification, and blockers or important issues. State when there are no issues. Include a compact table of every file changed for the task: path, change type, and one-line purpose. Link existing files. Exclude unrelated changes. Link to the report and request developer review and approval. Do not repeat the full report.

## Credentials and Secrets

For development, deployment, or environment configuration, ask me to provide or explicitly authorize the generation of required credentials and secrets. Never independently invent, generate, or choose credential values.

You may prepare configuration templates (such as `.env.example`) with placeholders, but must ask me before populating actual credential values.

This restriction does not apply to fictional credentials used exclusively in isolated, disposable automated tests.

Store secrets securely. Never hardcode, commit, log, or expose them.
