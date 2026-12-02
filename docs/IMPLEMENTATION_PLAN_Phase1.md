# CRUISE PASSENGER AND CREW OPERATIONS PORTAL

## PHASE 1 IMPLEMENTATION PLAN

**Document version:** 1.11

**Status:** Approved for execution.  
**Source documents:** PRD v1.2 and TDD v0.17  
**Scope:** Phase 1 passenger-services MVP with fictional data  
**Language:** ASD-STE100 Simplified Technical English style

---

# 1. PURPOSE AND EXECUTION RULES

This plan gives Codex the order of work for Phase 1. The result must be a working passenger-services portal. The portal must use fictional passenger and voyage data.

The PRD controls product behavior, business rules, and phase scope. The TDD controls approved technical decisions and system boundaries. A feature contract defines the remaining implementation details for the applicable feature. The implementation plan does not replace these documents.

Follow these rules:

1. Do one task at a time. Start the next task only after the developer approves the current task.
2. Prefer a small, complete user workflow. Include the necessary frontend, backend, database, security, and tests in the same task. A foundation task can be technical when an end-to-end user workflow is not practical.
3. Make each task reviewable. Codex must give the developer a short result summary, test results, and manual test steps when applicable.
4. **Automated testing:** Codex must write and maintain appropriate automated tests as part of each implementation task. Tests must cover applicable successful behavior, invalid inputs, authorization rules, edge cases, and important failure conditions. Run relevant local checks before requesting developer approval. Small changes may skip local tests if required PR CI runs the applicable tests and blocks merging on failure. Full PR CI must pass before merging. Existing tests must continue to pass.
5. Use an approved feature contract before a task that needs final SQL, API, permission, state, or retry rules. Do not treat an example in the TDD as an approved final contract.
6. Do not invent a missing business rule. Stop the affected task until the required decision is approved in the correct document. Continue with independent tasks when possible.
7. Keep the application in a working state after each accepted task. Do not weaken existing checks to make a task pass.
8. The developer reviews the result, asks for corrections if necessary, and approves the commit or merge. Mark a task complete only after this approval.
9. Use Docker Compose for local development and verification. Run the application components and required services in containers. Finish the functional Phase 1 tasks locally before cloud deployment. Deploy the complete MVP in M6, then verify it in the cloud before final acceptance. Developer amendment, 24 November 2026: deploy the accepted M1–M3 functions early, before M4, as the [early cloud deployment](#early-cloud-deployment-of-m1m3) section states. Later features deploy after their merge.

**Task notation:** Each task has a checkbox, an expected result, acceptance checks, and document references. A task lists a dependency or a decision gate only when it is useful. The task order gives the normal dependency order.

**Common checks:** For each applicable task, check the approved module boundaries, authorization, database consistency, error responses, and regression behavior. Run checks in Docker locally or through required PR CI. Use real PostgreSQL integration tests when database behavior is important. Use browser end-to-end tests when a user workflow is important. Keep test credentials and seed data out of production.

**Phase boundary:** Phase 1 can use simulated cruise-card scans and fictional passengers who already completed boarding. Fictional passengers use individual, already-activated PINs and represent completed first-login credential setup. Temporary-PIN issue and mandatory first-login PIN change belong to Phase 2. The system must still check passenger eligibility and onboard state. Do not implement real pre-check-in, identity OCR, physical card issue, gangway confirmation, cloud-to-ship synchronization, supervised children's activities, or the Phase 3 retention and restricted-export functions in this plan. Keep the approved later-phase architecture constraints.

---

# 2. IMPLEMENTATION MILESTONES

Follow the order in PRD Section 22.5.

| Milestone | Expected working result |
|---|---|
| **M1. Foundation** | The project runs locally with Docker Compose. Fictional voyage data, passenger login, staff login, access checks, and essential audit records work. Cloud deployment comes in M6. |
| **M2. First dining reservation workflow** | A passenger can find a dining session, make a valid reservation, and manage it under the approved rules. |
| **M3. Remaining dining functions** | Staff can manage menus and record dining attendance. The system controls walk-ins, capacity, and manual no-show releases. |
| **M4. Ordinary activity services** | Passengers can find, save, and reserve ordinary activities. Staff can manage sessions and record attendance. The passenger itinerary includes dining and activity items. |
| **M5. Notifications, reminders, and manual payments** | Operational changes send the required messages. Reminders and announcements work. The system records external payments and applies paid-admission rules. |
| **M6. Dashboard, deployment, and completion** | The dashboard works locally. The complete Phase 1 MVP is then deployed to the cloud and passes functional, security, and recovery checks. |

Milestone boundaries do not authorize incomplete business behavior. For example, a feature that requires a notification must not silently omit that notification. Implement that operation after the required notification capability is available.

---

# 3. IMPLEMENTATION TASKS

## M1. MINIMUM FOUNDATION AND FICTIONAL TEST RECORDS

### F-01 — Create the runnable project skeleton

- [x] **Task complete** — Developer approved on 31 October 2026. See [review record](reviews/F-01.md).
- **Result:** Run one Spring Boot modular monolith and two separate React applications. A basic request from each frontend must reach the backend.
- **Acceptance checks:** Both applications start. The backend health check works. The ten approved modules exist. `ApplicationModules.verify()` reports no invalid dependency or cycle.
- **References:** TDD 1, 2, 5, 8.1, 9.

### F-02 — Establish Docker-based local development and database migrations

- [x] **Task complete** — Developer approved on 2 November 2026. See [review record](reviews/F-02.md).
- **Result:** A developer can start both frontends, the Spring Boot backend, PostgreSQL, and necessary local services with Docker Compose. Flyway applies versioned SQL migrations.
- **Acceptance checks:** A clean Docker Compose start succeeds. Both frontend-to-backend requests work locally. Migrations run against PostgreSQL 18. A second start does not repeat a completed migration. The local stack supports the required same-origin API and session behavior. Add a containerized S3-compatible storage service when file features need it. Keep secrets out of the repository and keep settings separate for local and cloud environments.
- **References:** TDD 1.1-1.2, 3, 6.3, 8.1, 9.

### F-03 — Establish continuous integration

- [x] **Task complete** — Developer approved on 3 November 2026. See [review record](reviews/F-03.md).
- **Result:** GitHub Actions checks the backend, both frontends, database migrations, and module boundaries.
- **Acceptance checks:** CI passes on an approved change and fails on a test failure, invalid migration, or forbidden module dependency. Database-dependent integration tests use a containerized PostgreSQL instance. The `Code quality`, `Build and verify`, and `Security` checks must pass. Lint checks cover both frontends, browser tests, backend Java, workflow files, and shell scripts. Security checks redact secrets and reject every vulnerability severity, including findings without available fixes. Scanner errors must fail. Retain test, lint, browser-failure, and redacted security reports for 14 days. Report collection and cleanup must preserve failures. Use immutable scanner and action references. CI does not deploy the application to the cloud or require production secrets. Developer amendment, 24 November 2026: pull-request CI stays the same. A separate manual deploy workflow is permitted ([F-10 contract](contracts/F-10-cloud-deployment.md) Decision 9).
- **Merge workflow:** Use a short-lived `task/` branch and a pull request. Explicit task approval authorizes commit, publication, and squash auto-merge without a separate merge approval. Developer-approved CI policy revision, 6 November 2026: run full CI on pull requests targeting `main` and manual dispatch. Require successful `Code quality`, `Build and verify`, and `Security` checks from GitHub Actions before merging. Require an up-to-date branch and resolved conversations. Require zero independent reviewer approvals. Block force pushes and deletion. Configure no bypass actors. Enable squash auto-merge and provide the PR link. Do not poll or wait for checks or merge completion unless the developer requests it. The developer will report CI errors. CI or merge completion is not a gate for the next authorized task.
- **Initial rollout:** After task approval, publish the workflow and establish successful GitHub runs. Activate the reviewed merge rules before enabling auto-merge. See the [F-03 rollout](reviews/F-03.md#initial-github-rollout) for settings and verification steps.
- **References:** TDD 2.2, 8.1, 9.

### F-03.1 — Require PR CI and reduce routine local verification

- [x] **Task complete** — Developer approved on 6 November 2026. See [review record](reviews/F-03.1.md).
- **Result:** Full PR CI blocks failing merges. Routine local verification runs backend, database, and frontend component tests. Browser, proxy, fixture, and security checks run in required PR CI. Run affected checks locally when their tooling or configuration changes. Dependency changes require local security checks. Small changes can use required PR CI instead of local tests.
- **Scope:** Developer authorized this policy and tooling update on 6 November 2026.
- **Acceptance checks:** Both verification modes pass. Local mode builds only test images and runs backend, database, and frontend component tests. It does not start application or proxy services. Full mode retains runtime builds, browser, proxy, fixture, failure, and report-retention checks. Invalid options fail before setup. PR and manual triggers run full CI. The active ruleset requires all three checks before auto-merge.
- **Rollout:** After task approval, publish the PR. Check the configured job names and GitHub Actions source. Update the existing ruleset with the reviewed payload before enabling auto-merge. Preserve existing protections. Check the saved ruleset. Enable squash auto-merge and provide the PR link without waiting for checks or merge completion.
- **References:** [CI workflow](../.github/workflows/ci.yml), [ruleset payload](../.github/main-ruleset.json), [verification policy](../AGENTS.md#verification).

### F-03.2 — Stop automatic post-merge CI

- [x] **Task complete** — Developer approved on 6 November 2026. See [review record](reviews/F-03.2.md).
- **Scope:** Developer requested this trigger update on 6 November 2026.
- **Result:** Full CI runs on pull requests targeting `main` and manual dispatch. Merges into `main` do not start another run.
- **Acceptance checks:** Remove only the push trigger. Keep all three job definitions, PR checks, manual dispatch, and merge protections.
- **References:** [CI workflow](../.github/workflows/ci.yml), [merge policy](../AGENTS.md#task-branches-and-automatic-merging).

### F-03.3 — Skip full verification for documentation-only pull requests

- [x] **Task complete** — Developer approved on 12 November 2026. See [review record](reviews/F-03.3.md).
- **Scope:** Developer requested this change on 12 November 2026.
- **Result:** A pull request that changes only documentation skips the full verification step. The "Build and verify" check still runs and reports success, so it can be a required check.
- **Acceptance checks:** A change is documentation-only when every changed file is under `docs/` or `.impeccable/`, or ends in `.md`. Any other changed file runs full verification. Manual dispatch always runs full verification. Code quality and Security run on every pull request.
- **References:** [CI workflow](../.github/workflows/ci.yml), F-03.2.

### F-04 — Establish fictional ship, voyage, and passenger data

- [x] **Task complete** — Developer approved on 3 November 2026. See [review record](reviews/F-04.md).
- **Result:** The application has basic records for one ship, multiple voyages, cabins, booking groups, and voyage-specific passengers. Fictional records support the first dining workflow.
- **Acceptance checks:** Database constraints protect the approved relationships and cabin assignment history. Test data includes an active onboard passenger, an ineligible passenger, and booking groups with more than one passenger. Passenger participation and onboard location remain separate values. Test-only data is not published to production.
- **References:** PRD 3, 22.1; TDD 3.1, 8.1.

### F-05 — Implement staff login and essential audit records

- [x] **Task complete** — Developer approved on 4 November 2026. See [review record](reviews/F-05.md).
- **Result:** A fictional authorized staff member can log in and log out. Protected staff actions create the required central audit records.
- **Acceptance checks:** Staff login uses Staff ID and password. The backend uses the approved password protection, server sessions, cookies, CSRF checks, and rate limits. A user without the required access cannot use a protected operation. Audit records identify the applicable actor and action without recording secrets.
- **Decision gate:** Approve the required authentication and audit feature contract.
- **References:** PRD 15.1, 15.7, 16.1, 21; TDD 2.1, 5, 6.

### F-06 — Implement manual staff account management

- [x] **Task complete**
- **Result:** An authorized administrator can create a staff account and manage its applicable status and credentials.
- **Acceptance checks:** The system creates an immutable Staff ID. It protects current and previous identity data. Disabling an account ends its active sessions. Temporary recovery credentials expire after 24 hours and require a password change. Required actions create audit records.
- **Scope limit:** Do not implement CSV import, advanced duplicate review, employee return processing, or scheduled document-expiration warnings in Phase 1. Developer-approved F-06 scope, 4 November 2026: include a nonblocking creation-time warning for passports expiring within three months or already expired. Do not provide account archiving or archived-account restoration in F-06. Retain the existing `ARCHIVED` state and historical preservation rules.
- **References:** PRD 15, 21; TDD 3.5, 6.2.

### UI-01 — Apply the Bridge at Dusk design to the staff portal

- [x] **Task complete** — Developer approved on 5 November 2026. See [review record](reviews/UI-01.md).
- **Result:** The staff portal uses the visual system in [DESIGN.md](../DESIGN.md). Signed-in staff use a sidebar shell and a user area. The existing F-05 and F-06 functions do not change.
- **Scope:** Developer-approved scope, 5 November 2026:
  - Restyle the sign-in screen, the mandatory password-change screen, and all F-06 screens.
  - Add a sidebar. Show only the destinations that exist and that the user is authorized to use. At this time, the only destination is Staff accounts.
  - Show the sidebar shell for staff without account-management access. The sidebar shows no destination that the user is not authorized to use. Keep the existing signed-in confirmation as the page content.
  - Show the mandatory password-change screen without the sidebar shell.
  - Add a user area. It shows avatar initials, the staff name, and the Staff ID. The Staff ID stays on the second line until F-08 adds roles.
  - At narrow widths, open the sidebar as a drawer from a menu button.
  - Use sentence case for headings. Add an error color pair to DESIGN.md.
  - Do not add dashboard content, notifications, a greeting, or a voyage selector. C-01 and N-01 own these functions.
- **Acceptance checks:** Existing F-05 and F-06 tests pass. Test changes are limited to sentence-case heading text, the new Sign out location, and opening the drawer at narrow widths. The application bundles all fonts locally. Status and error states do not use color alone. The drawer is keyboard-operable, contains focus while open, closes with Escape, and returns focus to the menu button. The npm dependency scan passes.
- **Decision gate:** Approve the UI-01 amendments to the F-05 and F-06 contracts.
- **References:** DESIGN.md; [F-05 contract](contracts/F-05-staff-authentication-audit.md); [F-06 contract](contracts/F-06-manual-staff-account-management.md); PRD 15.

### UI-02 — Improve staff account wording and presentation

- [x] **Task complete** — Developer approved on 6 November 2026. See [review record](reviews/UI-02.md).
- **Result:** The F-06 screens give clearer messages and easier navigation. Account rules, APIs, and data do not change.
- **Scope:** Developer-approved scope, 5 November 2026, from the UI-01 critique:
  - Apply the approved copy changes. Split empty-field and too-long validation messages. Give the passport warning its actual case and date.
  - Use one date format. Do not label times as ship time until the ship-local timezone decision is approved.
  - Make the Staff ID the link to each account. Remove the repeated View details column. Below 640 px, show each account as a card.
  - Add a breadcrumb, the staff name in Edit and History headings, Cancel on identity forms, and one back route to the account.
  - Sort issuing countries by name. Show an Expired chip for expired documents. Mask document numbers, with a control to show them.
  - Align the error summary with the form. Reduce the sidebar illustration on short screens. Add a Close button to the drawer. Add a show control to the password-change fields. Correct undersized text and targets.
  - Change the backend messages for `INVALID_REQUEST`, `REVISION_CONFLICT`, and `REQUEST_ID_REUSED`. Status codes and error codes do not change.
- **Acceptance checks:** Existing F-05 and F-06 behavior passes. Tests change only where approved wording, headings, controls, or navigation change. Masked values never appear in the page until the user shows them.
- **References:** DESIGN.md; [F-06 contract](contracts/F-06-manual-staff-account-management.md); [UI-01 critique](reviews/UI-01.md).

### F-06.1 — Generate temporary passwords and make account actions safer

- [x] **Task complete** — Developer approved on 6 November 2026. See [review record](reviews/F-06.1.md).
- **Result:** The system generates each temporary password and shows it one time with a copy action. Administrators cannot disable or reset their own account. Reactivation and temporary-password issue become separate steps.
- **Decision gate:** Approve the F-06 contract amendment. Check PRD 15.5 and 15.7 before drafting.
- **References:** PRD 15.3, 15.5, 15.7; F-06 contract.

### F-06.2 — Show account sign-in status and identity change history

- [x] **Task complete** — Developer approved on 6 November 2026. See [review record](reviews/F-06.2.md).
- **Result:** The account detail shows sign-in status, created by and at, last sign-in, and last status change. Disabling requires a reason. Pending accounts show when the temporary password expired. Identity history shows the changed fields as a timeline.
- **Decision gate:** Approve the F-06 contract amendment, including any migration and audit reads.
- **References:** PRD 15.3, 15.8, 21; F-06 contract.

### F-06.3 — Find staff accounts

- [x] **Task complete**
- **Result:** Administrators can search accounts by name or Staff ID, filter by status, and see which accounts have an expired temporary password or an expired or expiring document.
- **Decision gate:** Approve the F-06 contract amendment for the list API.
- **References:** PRD 15; F-06 contract.

### F-07 — Implement independent staff inactivity timers

- [x] **Task complete** — Developer approved on 7 November 2026. See [review record](reviews/F-07.md).
- **Scope:** Developer approved this split and its documentation update on 6 November 2026. See the [approved scope review](reviews/F-07-scope.md).
- **Result:** Each staff session expires after 30 minutes without a qualifying foreground action. An approved action restarts only that session's timer.
- **Acceptance checks:** Test action renewal, expiry at exactly 30 minutes, and independent sessions. Background polling, background requests, and downloads do not restart the timer. An activity update cannot restore an expired or revoked session. Existing logout, account disabling, password reset, and authorization checks continue to work.
- **Decision gate:** Approve the list of qualifying foreground actions and the staff-session feature contract before implementation.
- **Deferred indefinitely:** Session viewing and individual revocation, including their APIs and screens, have no assigned implementation phase or date. They do not block later tasks, F-10 deployment, or C-03 acceptance. Their future requirements remain in PRD 15.8. Do not mark these functions complete.
- **References:** PRD 15.8; TDD 6.2, 10.

### F-08 — Implement venue-scoped staff access

- [x] **Task complete** — Developer approved on 7 November 2026. See [review record](reviews/F-08.md).
- **Result:** An administrator can manage shared restaurant and activity roles, permissions, and staff assignments. Protected staff operations use these permissions.
- **Acceptance checks:** A staff member can have different roles at different venues. An operation at an unassigned venue fails. A shared-role change shows its affected staff, venues, and permission changes before confirmation. The change takes effect immediately and creates an audit record. The system does not delete a role that is still assigned.
- **Decision gate:** Approve the Phase 1 permission identifiers and matrix in the relevant feature contract.
- **User area:** Developer decision, 5 November 2026: when F-08 adds roles, show the role of the signed-in user on the second line of the staff user area. This role replaces the Staff ID on that line. Define the role-label rule in the F-08 contract.
- **References:** PRD 16; TDD 2.1-2.3, 3.5, 6.2.

### F-09 — Implement fictional passenger login

- [x] **Task complete** — Developer approved on 8 November 2026. See [review record](reviews/F-09.md).
- **Result:** A fictional passenger can log in with a booking reference and individual PIN. The system identifies one passenger and shows that passenger's basic voyage information.
- **Acceptance checks:** Fictional passengers have individual, already-activated PINs. Their records represent completed first-login PIN changes. The backend stores PIN hashes and uses the approved credential protection, session security, and login limits. One passenger cannot access another passenger's private data. Passenger authentication does not depend on a cloud identity provider. Phase 1 does not implement temporary-PIN issue or mandatory first-login PIN change.
- **Decision gates:** Approve PIN generation, within-group collision handling, failed-attempt attribution, and passenger inactivity time. Do not add a third login field.
- **References:** PRD 7.1, 7.3, 22.1-22.2; TDD 3.1, 6.1, 10.


### F-09.1 — Fix the login limit for a booking group without PINs

- [x] **Task complete** — Developer approved on 8 November 2026. See [review record](reviews/F-09.1.md).
- **Result:** A booking group without active passenger PINs gets the same login failure limit as an unknown booking reference: 10 failures. One failed attempt no longer restricts the reference. The local certificate script keeps its serial file in `.local/tls/`.
- **Scope:** Developer authorized this correction on 8 November 2026, after one failure before PIN issue restricted `FICTIONAL-NOV-001`.
- **Acceptance checks:** A group with zero active credentials is restricted at the 10th failure, not the 1st. Groups with credentials keep the limit of 10 × active credentials. The response for such a group equals the response for an unknown reference. The certificate script creates no file in the repository root.
- **References:** [F-09 contract Decision 3](contracts/F-09-passenger-login.md#decision-3--failed-attempt-attribution-tdd-61), [F-09 review record](reviews/F-09.md).

## M2. FIRST DINING RESERVATION WORKFLOW

The first end-to-end business workflow is a dining reservation. Start with a complimentary session. Add paid reservations when the Payment module is ready in M5. Do not use an unpaid or temporary implementation to bypass approved rules.

### R-01 — Manage a restaurant and its dining sessions

- [x] **Task complete** — Developer approved on 10 November 2026. See [review record](reviews/R-01.md).
- **Result:** Authorized staff can manage the restaurant and voyage-specific dining sessions needed for reservations.
- **Acceptance checks:** Session times, capacity, and booking settings are saved and shown correctly. Sessions for the same restaurant cannot overlap. Unauthorized staff cannot change a restaurant. The application uses the correct ship-local schedule context.
- **Developer decisions, 8 November 2026:** Each restaurant has a complimentary or paid setting and a default access type. A session has a meal period and can replace the access type (PRD 9.1-9.2). A new administrative permission controls restaurant creation and change. The existing venue permission controls sessions. Staff cannot change the time of a session or delete it after it has active reserved places. Those changes need notifications (PRD 13.5). N-05.1 adds them.
- **Fixture change:** Set fictional voyage dates relative to the load date. Add one eligible minor and one more adult to the active booking group. Add restaurant and session fixtures.
- **Decision gate:** Approve the final session schema, API, and overlap rule in the feature contract.
- **References:** PRD 3, 8.1, 9.1; TDD 3.2-3.3, 5.

### R-01.1 — Repeat and copy dining sessions

- [x] **Task complete** — Developer approved on 10 November 2026. See [review record](reviews/R-01.1.md).
- **Result:** In one step, authorized restaurant staff can add one new session on more than one voyage date. They can also copy the sessions of one date to other dates. Staff see the result for each date or session before the system saves.
- **Acceptance checks:** Each added session is an ordinary dining session with its own history and audit event. The system skips each date or session that breaks a session rule and names the reason. The system checks each date again when it saves. A retry with the same mutation ID does not add sessions again.
- **Developer decision, 10 November 2026:** The developer approved the [session repeat and copy mock](design/session-repeat-mockup/index.html). The developer approved the PRD 9.1 decision and the R-01.1 contract on 10 November 2026.
- **Decision gate:** The PRD 9.1 decision and the [R-01.1 contract](contracts/R-01.1-repeat-and-copy-dining-sessions.md) are approved (10 November 2026).
- **Dependencies:** R-01.
- **References:** PRD 8.1, 9.1-9.2; TDD 3.2-3.3, 4.1, 5; R-01 contract.

### R-02 — Show available dining sessions to a passenger

- [x] **Task complete** — Approved on 10 November 2026 under the developer's delegated approval. See [review record](reviews/R-02.md).
- **Result:** A logged-in passenger can see the applicable dining sessions and their reservation availability.
- **Acceptance checks:** The list uses the current ship-local day and the next two days. It does not extend beyond the voyage end. The display distinguishes open, full, not-yet-open, closed, and walk-in-only sessions. It shows the number of remaining places. An unapproved timezone change does not shift existing schedules.
- **Developer decision, 10 November 2026:** The developer approved the [passenger dining mock](design/R-02-R-07-dining-mockup/index.html) for R-02 to R-07. An approved feature contract still controls the final API, state, and retry rules.
- **Decision gate:** The [R-02 contract](contracts/R-02-passenger-dining-sessions.md) is approved (10 November 2026).
- **References:** PRD 7.2, 8.1, 9.1-9.2; TDD 3.3, 5.

### R-03 — Create an individual dining reservation

- [x] **Task complete** — Approved on 10 November 2026 under the developer's delegated approval. See [review record](reviews/R-03.md).
- **Result:** An eligible adult passenger can reserve one place in a complimentary dining session and see the saved result.
- **Acceptance checks:** The backend checks login identity, adult eligibility, voyage participation, voyage status, reservation time, and capacity. Duplicate active places are rejected across reservation records. The backend applies the dining reservation limits: no overlapping places, and one complimentary place for each meal period on each date (PRD 8.2). Concurrent requests cannot exceed capacity. A failed write does not leave partial records. The system records the applicable state history.
- **Decision gate:** The adult age threshold and reference date are approved in PRD 8.2 (8 November 2026). The [R-03 contract](contracts/R-03-individual-dining-reservation.md) is approved (10 November 2026).
- **Developer decision, 8 November 2026:** Passenger reservation writes use the existing `mutationId` receipt pattern for retries. Do not add an `Idempotency-Key` header.
- **Developer decision, 10 November 2026:** The developer approved the [passenger dining mock](design/R-02-R-07-dining-mockup/index.html) for R-02 to R-07. An approved feature contract still controls the final API, state, and retry rules.
- **References:** PRD 7.3, 8.1-8.2, 9.4, 22.1; TDD 3.2-3.3, 4.1, 5.

### R-04 — Create a group dining reservation

- [x] **Task complete** — Approved on 10 November 2026 under the developer's delegated approval. See [review record](reviews/R-04.md).
- **Result:** An eligible adult can reserve places for eligible passengers in the same booking group.
- **Acceptance checks:** The backend checks each selected passenger. One reservation has individual attendee records. The system saves the original creator and current manager. Duplicate places, dining-limit failures, and over-capacity requests fail safely. A failure for one attendee rejects the complete request. A passenger from another booking group cannot be added.
- **Dependencies:** R-03 and the approved adult eligibility decision.
- **Decision gate:** The [R-04 contract](contracts/R-04-group-dining-reservation.md) is approved (10 November 2026).
- **Developer decision, 10 November 2026:** The developer approved the [passenger dining mock](design/R-02-R-07-dining-mockup/index.html) for R-02 to R-07. An approved feature contract still controls the final API, state, and retry rules.
- **References:** PRD 8.2, 8.4; TDD 3.2, 4.1, 5.

### R-05 — Transfer dining reservation management

- [x] **Task complete** — Approved on 10 November 2026 under the developer's delegated approval. See [review record](reviews/R-05.md).
- **Result:** A reservation manager can transfer management to an eligible adult attendee.
- **Acceptance checks:** The original creator remains in history. Only an eligible adult attendee can become the new manager. A minor cannot become the manager. Unauthorized transfers and transfers after the scheduled start fail.
- **Scope limit:** Integrate automatic succession caused by permanent early disembarkation when Phase 2 implements that workflow.
- **Decision gate:** The [R-05 contract](contracts/R-05-transfer-dining-management.md) is approved (10 November 2026).
- **Developer decision, 10 November 2026:** The developer approved the [passenger dining mock](design/R-02-R-07-dining-mockup/index.html) for R-02 to R-07. An approved feature contract still controls the final API, state, and retry rules.
- **References:** PRD 8.2, 8.4; TDD 3.2-3.3.

### R-06 — Change or cancel a dining reservation

- [x] **Task complete** — Approved on 10 November 2026 under the developer's delegated approval. See [review record](reviews/R-06.md).
- **Result:** An authorized manager can add or remove eligible attendees and cancel a reservation. An adult attendee can remove themselves.
- **Acceptance checks:** The system applies the approved cutoff rules, capacity rules, permissions, and state changes. If the manager withdraws, the system applies the PRD successor rule. If no eligible adult attendee remains, the system cancels the reservation and keeps its history (PRD 8.4). Freed places become available correctly. A cancellation does not erase required history. Two concurrent changes cannot exceed capacity.
- **Decision gate:** The complimentary dining cutoffs are approved in PRD 8.3 (8 November 2026). The paid-dining cutoff belongs to the payment tasks. The PRD 8.4 no-eligible-adult decision is approved (10 November 2026). The [R-06 contract](contracts/R-06-change-or-cancel-dining-reservation.md) is approved (10 November 2026).
- **Notifications:** N-01 adds the notifications for removal by a manager, for cancellation, and for cancellation when no eligible adult attendee remains (PRD 13.5). R-06 does not wait for N-01.
- **Developer decision, 10 November 2026:** The developer approved the [passenger dining mock](design/R-02-R-07-dining-mockup/index.html) for R-02 to R-07. An approved feature contract still controls the final API, state, and retry rules.
- **References:** PRD 8.3-8.4; TDD 3.2-3.3, 4.1, 10.

### R-07 — Show dining reservations and the passenger itinerary

- [x] **Task complete** — Approved on 10 November 2026 under the developer's delegated approval. See [review record](reviews/R-07.md).
- **Result:** A passenger can view their own confirmed dining items and the dining reservations that they manage. Authorized restaurant staff can view the reservations of a session.
- **Acceptance checks:** My Itinerary shows only the passenger's own confirmed attendance items. Managed Reservations is a separate view. A manager who is not an attendee does not appear as an attendee. The passenger cannot see an unrelated group's private reservations. The staff view is read-only and needs `dining.reservations.access` at the restaurant.
- **Developer decision, 10 November 2026:** The developer approved the [passenger dining mock](design/R-02-R-07-dining-mockup/index.html) for R-02 to R-07. An approved feature contract still controls the final API, state, and retry rules.
- **Decision gate:** The [R-07 contract](contracts/R-07-dining-itinerary-and-managed-reservations.md) is approved (10 November 2026).
- **References:** PRD 7.4; TDD 2.1, 7.3.

### R-07.1 — Let reservation-only staff reach their restaurant

- [x] **Task complete** — Approved on 10 November 2026 under the developer's delegated approval. See [review record](reviews/R-07.1.md).
- **Result:** A staff member who holds only `dining.reservations.access` at a restaurant sees it, reads its sessions without edit controls, and opens the session reservations.
- **Acceptance checks:** Either permission shows the restaurant. Session writes still need `dining.sessions.manage`. The two permissions stay separate.
- **Developer decision, 10 November 2026:** The developer selected the rule in chat after reviewing the R-07 gap, and rejected a merge of the two permissions. See [R-07 contract Amendment 1](contracts/R-07-dining-itinerary-and-managed-reservations.md).
- **Dependencies:** R-07.
- **References:** R-01 Decision 5; R-07 Decision 6; F-08 Decision 8.

### R-07.3 — Polish passenger dining

- [x] **Task complete** — Approved on 11 November 2026 by the developer in chat. See [review record](reviews/R-07.3.md).
- **Result:** After a reservation, "See in My plans" opens the plans tab that holds the reservation. Passenger dining screens get small display fixes that the developer reported.
- **Acceptance checks:** "See in My plans" opens Itinerary when the viewer attends and Managed when the viewer does not. A closed session does not show "Booking closes". A list-page message shows once and clears on the next navigation. The dining-limit alert groups the people who have the same conflict. A manager who transfers and loses access sees a message that names the reservation.
- **Developer decision, 11 November 2026:** The developer reported the issues and approved the routing rule in chat. See [R-07 contract Amendment 2](contracts/R-07-dining-itinerary-and-managed-reservations.md) [R-04 contract Amendment 1](contracts/R-04-group-dining-reservation.md), and [R-05 contract Amendment 1](contracts/R-05-transfer-dining-management.md).
- **Dependencies:** R-07.2.
- **References:** R-07 Decision 5; R-06 contract §2.

### R-07.4-R-07.5 — Polish staff access messages, the staff reservations page, and the full seat bar

- [x] **Task complete** — Approved on 11 November 2026 by the developer in chat. See [review record](reviews/R-07.4-R-07.5.md).
- **Result:** Staff access messages use plain language. Staff without session management cannot open the session and copy forms. The staff reservations page shows capacity and reservations in one card. A full passenger session shows a filled seat bar.
- **Acceptance checks:** Session writes still need `dining.sessions.manage` on the server. The reservations page shows names only (R-07 Decision 4). A session with 0 seats left shows a 100% bar.
- **Developer decision, 11 November 2026:** The developer reported the issues, approved the changes in chat, and combined the two tasks into one pull request.
- **Dependencies:** R-07.3.
- **References:** R-07 Decisions 4 and 6.

### R-07.6 — Update the staff reservations browser test after R-07.4

- [x] **Task complete** — Developer approved on 12 November 2026. See [review record](reviews/F-03.3.md).
- **Result:** The R-07 browser test checks the capacity line of the R-07.4 reservations card, not the removed "Reserved places" label. Full verification passes again.
- **Acceptance checks:** Only the test assertion changes. The page and its behavior do not change.
- **Developer decision, 12 November 2026:** The developer asked to put this fix in the F-03.3 pull request, so that CI runs one time.
- **Dependencies:** R-07.4-R-07.5.
- **References:** [review record](reviews/F-03.3.md).

## M3. REMAINING DINING FUNCTIONS

**Combined task D-01-D-05, 14 November 2026:** The developer allowed Claude to combine the M3 tasks and to approve the M3 documents for the developer. D-01 to D-05 are one task with one branch, one [review record](reviews/D-01-D-05.md), and one pull request. The [D-01-D-02 contract](contracts/D-01-D-02-dining-menus.md) and the [D-03-D-05 contract](contracts/D-03-D-05-dining-entry.md) are approved. The [M3 mock](design/M3-dining-mockup/index.html) is the approved visual reference. PRD §§8.5, 9.3, and 9.5 record the product decisions.

### D-01 — Publish structured dining menus

- [x] **Task complete** — Approved on 14 November 2026 under the developer's instruction to complete M3. See [review record](reviews/D-01-D-05.md).
- **Result:** Authorized staff can manage structured restaurant menus. Passengers can view the applicable published menu.
- **Acceptance checks:** The system supports permanent, daily breakfast, daily lunch, daily dinner, and session-specific menus. Published daily menus follow the current-day-plus-two-days window. Session-specific changes apply only to the intended session.
- **References:** PRD 9.5-9.6; TDD 3.2, 5.

### D-02 — Publish dining menu files and addenda

- [x] **Task complete** — Approved on 14 November 2026 under the developer's instruction to complete M3. See [review record](reviews/D-01-D-05.md).
- **Result:** Authorized staff can publish or replace menu PDF/image files and add visible addenda. Passengers can view the published result.
- **Acceptance checks:** Uploads use private S3-compatible storage. The backend checks file access, file types, content, sizes, and malware risk. It uses safe file names and response headers. A failed replacement keeps the earlier file available. Temporary and unused files follow the approved cleanup rules. The system does not expose private files through a public bucket.
- **Decision gate:** Approve file metadata, upload, and retrieval contracts before coding. Approved on 14 November 2026 in the [D-01-D-02 contract](contracts/D-01-D-02-dining-menus.md).
- **References:** PRD 9.5-9.6, 21.2; TDD 6.3, 7.2.

### D-03 — Record reserved dining attendance

- [x] **Task complete** — Approved on 14 November 2026 under the developer's instruction to complete M3. See [review record](reviews/D-01-D-05.md).
- **Result:** Authorized restaurant staff can scan a fictional cruise-card credential and record a passenger's dining entry.
- **Acceptance checks:** The scan uses the common frontend scanner abstraction and backend validation. Permission and restaurant assignment checks work. Duplicate scans do not create duplicate attendance. A confirmed reservation does not by itself count as attendance. The system does not report entry totals as exact live occupancy.
- **References:** PRD 9.3, 16.3, 22.1; TDD 3.2, 7.4.

### D-04 — Admit permitted dining walk-ins

- [x] **Task complete** — Approved on 14 November 2026 under the developer's instruction to complete M3. See [review record](reviews/D-01-D-05.md).
- **Result:** Restaurant staff can admit a permitted walk-in and use the same session capacity as reservations.
- **Acceptance checks:** The system distinguishes reservable, permitted-walk-in, and walk-in-only service. Reserved attendees are not counted a second time as walk-ins. Concurrent admissions and reservations cannot exceed capacity. A staff member cannot admit a walk-in at an unauthorized restaurant. A complimentary walk-in counts toward the meal-period limit in PRD 8.2. A paid walk-in does not.
- **References:** PRD 9.2-9.4; TDD 3.2, 4.1.

### D-05 — Apply dining no-show and late-admission rules

- [x] **Task complete** — Approved on 14 November 2026 under the developer's instruction to complete M3. See [review record](reviews/D-01-D-05.md).
- **Result:** Authorized staff can release an unused individual place after the dining grace period and admit a late passenger when the rules permit it.
- **Acceptance checks:** The 15-minute no-show grace period and 30-minute normal late-admission cutoff work as separate rules. The system does not release a place automatically at the cutoff. Late admission requires available capacity. Authorized exceptions and applicable state changes create the required audit and history records.
- **References:** PRD 8.5, 9.4; TDD 3.2-3.3, 4.1.

### UI-03 — Make the staff sign-in match the passenger sign-in

- [x] **Task complete** — Developer approved on 24 November 2026. See [review record](reviews/UI-03.md).
- **Result:** The staff sign-in uses the same layout, controls, and error presentation as the passenger sign-in.
- **Scope:** Developer-approved scope, 15 November 2026, from the sign-in critique:
  - Show "Staff portal" below the wordmark in the brand panel. Use "Sign in" as the page heading.
  - Show the password control as a "Show password" text control next to the field label. The password field uses the full width.
  - Check for empty fields before the request. Show the error summary and field messages, not the browser messages.
  - At 900 px and below, show the passenger horizon band with the illustration. The card overlaps the band.
  - Remove the empty space below the Sign in button.
- **Acceptance checks:** The F-05 sign-in, CSRF, and failure-message behavior does not change. The server continues to check all values. Tests change only for the heading text and the new empty-field check.
- **References:** DESIGN.md; [F-05 contract](contracts/F-05-staff-authentication-audit.md); [F-09 contract](contracts/F-09-passenger-login.md).

### UI-04 — Show places and times in dining rows and itinerary cards

- [x] **Task complete** — Approved. See [review record](reviews/UI-04.md).
- **Result:** Each passenger dining row shows only facts about the sitting: admission type, booking deadline, menu link, seats left, and the action button. Each itinerary card shows the restaurant as its title, the meal period, the times, and the status.
- **Scope:** Developer-approved scope, 26 November 2026, from the dining row critique:
  - Remove the row line that says who has seats or who manages the reservation.
  - Remove the row line about the passenger's own meal-limit or overlap conflict.
  - Keep "My reservation" on booked rows, the reason on the passenger's unavailable row in the reserve sheet, and the manager on the reservation page.
  - Itinerary cards (developer decision, 26 November 2026): remove the attendees and the manager. Show the restaurant as the title and the meal period below it. The Managed tab does not change.
- **Acceptance checks:** The API does not change. The R-03 and R-04 reservation rules and sheet behavior do not change. Tests change only for the removed row lines.
- **References:** DESIGN.md; [R-03 contract](contracts/R-03-individual-dining-reservation.md) and [R-07 contract](contracts/R-07-dining-itinerary-and-managed-reservations.md) Amendment UI-04; [R-04 contract](contracts/R-04-group-dining-reservation.md).

### UI-05 — Put the passenger card titles in order and reset the dining day at sign-out

- [x] **Task complete** — Developer approved on 30 November 2026. See [review record](reviews/UI-05.md).
- **Result:** The voyage card shows the ship name above the route, without "Aboard". The reservation page shows the restaurant as its title and the meal below it. A new sign-in opens What's on at the first day.
- **Scope:** Developer decisions, 30 November 2026:
  - Voyage card: remove "Aboard". Show the ship name as a small label above the route. The route stays the title.
  - Reservation page: show the restaurant as the title and the meal, date, and times below it (R-03 Amendment UI-05). The Reserve sheet does not change.
  - Dining day: the session end removes the kept What's on day. A refresh or a return from a reservation keeps the day (R-07.3).
- **Acceptance checks:** The API does not change. No reservation rule changes.
- **References:** DESIGN.md; [R-03 contract](contracts/R-03-individual-dining-reservation.md) Amendment UI-05; [R-07 contract](contracts/R-07-dining-itinerary-and-managed-reservations.md) Decision 1; [R-07.3 review](reviews/R-07.3.md).

## EARLY CLOUD DEPLOYMENT OF M1–M3

Developer decision, 24 November 2026: deploy the accepted M1–M3 functions to the cloud before M4. This brings F-10 and part of C-02 forward. It uses fictional data only. The [F-10 contract](contracts/F-10-cloud-deployment.md) gives the decisions, open items, and acceptance checks. The developer approves each task separately and works through them one step at a time.

| Task | Result | Status |
|---|---|---|
| F-10.0 | Plan, contract, TDD, and D-01-D-02 amendments | [x] Approved on 24 November 2026. See [review record](reviews/F-10.0.md). |
| F-10.1 | AWS and Cloudflare accounts prepared by the developer, and new-account credits checked | [x] Approved on 24 November 2026. See [review record](reviews/F-10.1.md). |
| F-10.1.1 | Menu-file storage moves from Cloudflare R2 to AWS S3 (documents only) | [x] Approved on 24 November 2026. See [review record](reviews/F-10.1.1.md). |
| F-10.2 | Terraform bootstrap: state storage and GitHub deploy role | [x] Approved on 25 November 2026. See [review record](reviews/F-10.2.md). |
| F-10.3 | Terraform main stack: network, server, weekday server schedule, ECR, menu-file bucket, backup bucket, budget | [x] Approved on 25 November 2026. Apply deferred to before F-10.7. See [review record](reviews/F-10.3.md). |
| F-10.4 | Backend cloud profile, cloud-only scan setting, S3 access through the server role, server Compose file, ARM64 image | [x] Approved on 25 November 2026. See [review record](reviews/F-10.4.md). |
| F-10.5 | Cloud secrets in Parameter Store | [x] Approved on 25 November 2026. See [review record](reviews/F-10.5.md). |
| F-10.6 | Hosting moves from Cloudflare Pages to the server behind a custom domain. Domain, Cloudflare tunnel with two public hostnames, frontend containers on the server, nginx API proxy | [x] Approved on 25 November 2026. See [review record](reviews/F-10.6.md). |
| F-10.7 | Manual deploy workflow and manual server start and stop | [x] Approved on 26 November 2026. See [review record](reviews/F-10.7.md). |
| F-10.8 | Public demo: one demo seeder, published accounts with a guard, scheduled and manual reset, README demo guide, smoke test | [x] Approved on 26 November 2026. See [review record](reviews/F-10.8.md). |
| F-10.8.1 | Reset timer schedule fix | [x] Approved on 26 November 2026. See [review record](reviews/F-10.8.1.md). |
| F-10.9 | Backups, monitoring, budget alert, one restoration test | [x] Approved on 27 November 2026. See [review record](reviews/F-10.9.md). |
| SEC-01 | Limit demo passenger sign-in to published groups | [x] Approved. See [review record](reviews/SEC-01.md). |
| SEC-02 | Separate host and application cloud permissions | [x] Approved. See [review record](reviews/SEC-02.md). |
| SEC-03 | Bound login work and isolate staff password checks | [x] Approved. See [review record](reviews/SEC-03.md). |
| SEC-04 | Check menu upload access early and retain reset cleanup records | [x] Approved. See [review record](reviews/SEC-04.md). |
| ENV-01 | Cloud environment named `demo`: configuration, `infra/<environment>/` folders, workflows, and the `Environment` tag. Support files in folders by purpose (F-10 contract, Decisions 14 and 14a) | [x] Approved on 27 November 2026. Cutover done on 27 November 2026. See [review record](reviews/ENV-01.md). |
| ENV-01.1 | ENV-01 cutover results, corrected cutover commands, and no server replacement from a plan while the server is stopped | [x] Approved on 27 November 2026. See [review record](reviews/ENV-01.1.md). |
| F-10.10 | Public repository after a full-history secret and personal-data scan | [ ] |

- **Decision gate:** The F-10 contract is approved. U1 is closed (25 November 2026). U5, the domain name, blocks F-10.6 only.
- **Scope limit:** Do not deploy M4 or M5 functions until they are accepted. C-01, C-03, the notification-failure alarm, and the monthly restoration schedule stay in M6.

## Source organization before M4

### ORG-01 — Organize application source by feature

- [x] Group related staff and passenger workflow files and component tests. Start with staff menus.
- [x] Rename the Passenger Plans Java package to `passengerplans` and update the module architecture test.
- [x] Group cohesive Dining implementation classes in private subpackages where package access permits.
- **Verification:** Build both apps. Run the component, backend, and database tests. Preserve the existing HTTP contracts and module dependencies.
- **Approval:** Codex approved these documentation changes on the developer’s behalf on 27 November 2026. The developer approved task completion on 27 November 2026. See the [task report](reviews/ORG-01.md). TDD §§1.1 and 2 govern this task.

## Backend architecture before M4

The [backend architecture assessment](design/backend-architecture-assessment.md) gives the reasons, the evidence and the full acceptance checks for tasks ARC-01 to ARC-16 (assessment §9.1). TDD §§2.2, 4.3, 5 and 6 govern them.

- **Delivery:** Deliver the 16 tasks as the 8 combined tasks below (developer decision, 28 November 2026). Each combined task has one branch, one pull request and one report at `docs/reviews/<combined-id>.md`. The report has a separate section for each task ID.
- **Owner:** Any agent can do a task in this section, unless the task names an owner (developer decision, 28 November 2026). The AGENTS.md rules for one writer at a time and one shared report still apply.
- **Order:** Deliver the combined tasks in the order below. One writer works at a time.
- **Migration rules:** Move a class only in the task that extracts its capability. Until ARC-16 is complete, each route has exactly one dispatcher. An automated test fails when a route has two dispatchers or none.
- **Decision gate for M4:** Developer decision, 28 November 2026. Start A-01 only after each combined task in this section is approved, or is closed with recorded evidence.
- **Naming and data rules:** Each combined task from ARC-05 applies the TDD §2.2 naming and data decisions to the capabilities that it extracts or moves. Existing code follows these decisions only when a task extracts or moves its capability. The task report states the result for each decision, or the reason for each exception. This also applies when the developer rejects ARC-05. A validation error keeps the current response: `fields` names the first invalid field in the declaration order of the request record (developer decision, 29 November 2026). The ARC-15-ARC-16 report lists the data rules that the portal authentication routes and the two-phase upload do not follow.
- **Pilot rejection:** If the developer rejects ARC-05, close the Spring MVC part of ARC-06 to ARC-16 as "not adopted" with the reason. The later combined tasks then extract services and repositories behind the current handlers, with the same grouping.

### ARC-01-ARC-02 — Request-edge corrections

- [x] **Task complete** — Developer approved on 28 November 2026. See [review record](reviews/ARC-01-ARC-02.md).
- **Result:** Framework authorization denies every path that no chain permits, and each unexpected `503` writes one sanitized log line (ARC-01). ARC-02 is closed: on 28 November 2026 the developer selected decision Q3 option B, and F-09 §4 records the accepted difference. ARC-02 needs no code change.
- **Acceptance checks:** A path outside both API prefixes is denied with `403` (decision Q2), and the health endpoint and proxy tests pass. A forced failure logs only the request ID, route template, exception class and SQLState.
- **Decision gate:** Decision Q2.
- **References:** F-05; F-09; TDD 6.2, 8.2.

### ARC-03-ARC-04 — Reservation services, repositories and set-based reads

- [x] **Task complete** — Developer approved on 28 November 2026. See [review record](reviews/ARC-03-ARC-04.md).
- **Result:** Dining reservation commands, views and SQL are in separate service and repository classes in `dining.reservation` (ARC-03). The passenger dining window and reservation views use a fixed number of queries (ARC-04). HTTP behavior does not change.
- **Acceptance checks:** Existing reservation and concurrency tests pass. Responses are equal for a fixture. A rejected attendee change leaves no new row. The report records query counts for 1 and 30 sessions before and after. If the first counts show no fan-out, ARC-04 closes with those counts and no code change.
- **References:** TDD 2.2, 4.1, 4.3, 7.3; R-02; R-07.

### ARC-03.1 — Reservation service names

- [x] **Task complete** — Developer approved on 28 November 2026. See [review record](reviews/ARC-03.1.md).
- **Result:** The reservation services are `ReservationCommandService` and `ReservationQueryService`. TDD §2.2 records the naming rule for controllers, services and repositories, and the data rule for HTTP records, domain records and errors (developer decisions, 28 November 2026). Later ARC tasks and M4 use these rules. HTTP behavior does not change.
- **Acceptance checks:** No class uses the old names. Existing reservation tests and `ModuleArchitectureTests` pass.
- **References:** TDD 2.2; backend architecture assessment §8.2.

### ARC-05 — Spring MVC read pilot

- [x] **Task complete** — Developer approved on 29 November 2026 and accepted Spring MVC for ARC-06 to ARC-16. See [review record](reviews/ARC-05.md).
- **Result:** `GET /api/v1/passenger/me/itinerary` and `GET /api/v1/staff/dining/sessions/{sessionId}/reservations` run through Spring MVC inside the portal request adapters.
- **Acceptance checks:** Use the real filter chains. Cover success, anonymous access, a cookie of the other portal, revoked and expired sessions, a wrong method and an unknown path. Status, JSON, headers, renewal and OpenAPI are equal to the baseline. An injected commit failure sends no success response. Each route has exactly one dispatcher. Health and public routes still work.
- **Decision gate:** Approved on 29 November 2026: Spring MVC accepted for ARC-06 to ARC-16. `springdoc-openapi` v3.x (3.1.x–3.2.x) supports Spring Boot 4.1.x (decision Q11, applied in ARC-16).
- **References:** TDD 4.3, 5, 6.2.

### ARC-06-ARC-08 — Passenger portal on Spring MVC

- [x] **Task complete** — Developer approved on 29 November 2026. See [review record](reviews/ARC-06-ARC-08.md).
- **Result:** Every passenger route except the portal authentication routes runs through Spring MVC controllers, services and repositories.
- **Acceptance checks:** The ARC-05 checks apply to each route. CSRF is checked before each mutation. Success, replay, rejected writes and an injected commit failure give the same results as before. A rejected write still renews the session. Two concurrent requests for the last seat on PostgreSQL give one allocation. Existing R-03 to R-07 tests pass. The ARC-03 reservation code follows the TDD §2.2 data decision: write services do not receive the raw request body, and reservation and session responses use response records. Developer decision, 29 November 2026: `ReservationRepository` computes the idempotency digest from typed domain command fields using PostgreSQL `jsonb_build_object(...)`, matching pre-ARC-06 `payload_digest` bytes and verified by a PostgreSQL parity test.
- **References:** TDD 4.1, 4.3; R-02 to R-07; D-01-D-02.

### ARC-09-ARC-10 — Staff access split and lock containment

- [x] **Task complete** — Developer approved on 29 November 2026. See [review record](reviews/ARC-09-ARC-10.md).
- **Result:** Staff session storage, login, password change, authorization and the audit read are separate classes in `staffaccess` capability packages (ARC-09). Object storage calls run outside the shared staff advisory lock, a staff request that waits too long for the lock returns `503`, and the entry page read takes no session row lock (ARC-10).
- **Acceptance checks:** The full backend suite passes with no change to test expectations after the split. With a 10-second storage delay, other staff requests do not wait for it. A lock wait over the limit returns `503 SERVICE_UNAVAILABLE`. Passenger reads are not affected. The report records lock waits and pool use before and after. The upload order still agrees with D-01-D-02.
- **Decision gate:** Decision Q8.
- **References:** TDD 2.2, 4.3; F-06 §4; D-01-D-02; D-03-D-05.

### ARC-11-ARC-12 — Staff administration on Spring MVC

- [x] **Task complete** — Developer approved on 29 November 2026. See [review record](reviews/ARC-11-ARC-12.md).
- **Result:** Staff accounts, password change, roles, assignments, the audit read and venue lists run through Spring MVC controllers, services and repositories. The `StaffVenueDirectory` registration is removed.
- **Acceptance checks:** The ARC-05 checks apply to each route. Account receipts, impact previews and audit events are unchanged. Module verification passes.
- **References:** TDD 2.2, 4.3, 6.2; F-05 to F-08.

### ARC-13-ARC-14 — Dining sessions and entry on Spring MVC

- [x] **Task complete** — Developer approved on 29 November 2026. See [review record](reviews/ARC-13-ARC-14.md).
- **Result:** Restaurants, dining sessions, batch create, session reservations and dining entry run through Spring MVC controllers, services and repositories.
- **Acceptance checks:** The ARC-05 checks apply to each route. Each batch item keeps its own savepoint, and batch results are unchanged for a fixture. Entry keeps the passenger lock before the session lock. Existing entry concurrency tests pass.
- **References:** TDD 3.2, 4.1, 4.3; R-01; R-01.1; D-03-D-05.

### ARC-12.1 — Spring MVC corrections

- [x] **Task complete** — Developer approved on 29 November 2026. See [review record](reviews/ARC-12.1.md).
- **Scope:** Developer request, 29 November 2026, after the audit of ARC-05 to ARC-12. Do this task after ARC-13-ARC-14 and before ARC-15-ARC-16.
- **Result:**
  1. When a Spring MVC route cannot send a format that the `Accept` header permits, it returns `406 NOT_ACCEPTABLE` with the shared error body. The message is "This resource is available as JSON only." The route does not return `503` and it writes no failure log line.
  2. Only the client-input exceptions that the handler names give `400 INVALID_REQUEST`. Another `IllegalArgumentException` gives `503 SERVICE_UNAVAILABLE` and one sanitized log line.
  3. The upload recheck compares the CSRF token in constant time.
  4. The passenger reservation request records use Bean Validation. Bean Validation runs before the controller method, so it applies only where validation comes before the service rules. The staff routes keep their manual checks in the services, because F-06 requires authorization before validation. Rules that Bean Validation cannot express, such as cross-field rules and state rules, stay as manual checks.
- **Developer decisions, 29 November 2026:**
  - A validation error names one field in `fields`: the first invalid field in the declaration order of the request record. A field of a nested record follows the position of its parent field.
  - Bean Validation applies to the passenger reservation routes only. A staff route uses manual validation after authorization, as the TDD §2.2 exception permits. A passenger route has no denied audit event and checks the body before the service rules, so its responses do not change.
  - A request that does not accept the response format gets `406`. This changes decision Q1 for this case only. The rule applies to the Spring MVC routes only. The portal authentication routes and `/openapi` stay in the portal adapters and always send JSON.
  - `HEAD` and `OPTIONS` on Spring MVC routes return `200`. This difference stays until the Q1 review after ARC-16.
  - The upload writes the staged object to object storage before the second check. D-01-D-02 records this order.
- **Acceptance checks:** A request with `Accept: text/html` to each Spring MVC route family returns `406` with the shared error body. The request writes no failure log line and no stack trace. Requests with `Accept: application/json` or `*/*` are unchanged. The menu file download still sends its file types. An `IllegalArgumentException` from controller code gives `503` and one sanitized log line. A malformed `Content-Type` header gives `400 INVALID_REQUEST`. Existing tests that check `fields` pass with no change to their expected values. A request with two invalid fields gets the first field in declaration order. Both security scripts pass after the validation dependency is added.
- **References:** TDD 2.2, 4.3; decision Q1; ARC-01; ARC-05; ARC-10; D-01-D-02; F-07.

### ARC-15-ARC-16 — Menus and legacy retirement

- [x] **Task complete** — Developer approved on 29 November 2026. See [review record](reviews/ARC-15-ARC-16.md).
- **Result:** Menus, the menu plan, menu files and the two-phase upload run through Spring MVC controllers, services and repositories (ARC-15). `PassengerRouteHandler`, `StaffRouteHandler`, the legacy route tables and the hand-written route descriptions are removed. The portal authentication routes stay in the portal adapters (ARC-16).
- **Acceptance checks:** The ARC-05 checks apply to each route. Upload authorization runs before the body is read, the size limit applies, and the recheck runs before the write. No legacy route remains outside the portal authentication routes. The OpenAPI description covers every route.
- **Decision gate:** Decision Q11.
- **References:** TDD 4.3, 5, 7.2; D-01-D-02.

### F-08.1 — Show assigned staff on the role detail page

- [x] **Task complete**
- **Result:** The role detail page lists each staff member assigned to that role, in addition to the existing staff and venue counts. An authorized administrator can select a staff member in that list to open that staff member's account detail page.
- **Scope:** Developer request, 29 November 2026, during ARC-11-ARC-12 testing. Execute after all ARC tasks (ARC-01 to ARC-16) are complete.
- **Added scope:** Developer decisions, 29 November 2026, during the mock review. Change the plain load-error text on the Entry, Reservations, and Menus pages to the load-error line of the approved mock, and record it in `DESIGN.md`. Remove the extra space under the last row of the Venue access card on the account page. Developer decision, 30 November 2026: link each role name in the Venue access card to its role page ([F-08 Decision 13.10](contracts/F-08-venue-scoped-access.md)). Developer decisions, 30 November 2026, during the review: remove the Venue access editing hint, align account-card and form-label spacing, and show the session form and Menus page context as one subtitle under the title.
- **Acceptance checks:** The role detail page shows the staff members currently assigned to the role and lets an administrator open each staff member's detail page. Existing role editing, impact preview, deletion, and permission rules do not change. The Entry, Reservations, and Menus pages show a failed load as the mock's load-error line. The Venue access card has no extra space under its last row. A viewer with `staff.roles.manage` can open a role page from a role name in the Venue access card.
- **Dependencies:** F-08, ARC-15-ARC-16.
- **Decision gate:** Approve the F-08 contract amendment for the role-assignments read API, permission checks (including behavior when the viewer lacks `staff.accounts.manage`), and display fields.
- **References:** PRD 16; TDD 2.2, 6.2; [F-08 contract](contracts/F-08-venue-scoped-access.md); [F-06 contract](contracts/F-06-manual-staff-account-management.md).

## Security hardening before M4

Developer approved all six feature contracts (`SEC-05` to `SEC-10`) on 2 December 2026. Implement one task at a time on a short-lived `task/` branch.

| Task | Result | Contract | Status |
|---|---|---|---|
| SEC-05 | Global demo upload block (`DEMO_ACCOUNT_GUARD=on`), permission-before-guard ordering, ClamAV-before-parse, Layer 1 PDF/PNG decompression-bomb (`64 MB` raster cap) and active-PDF guards, JVM and container memory limits | [SEC-05](contracts/SEC-05-menu-upload-hardening.md) | [x] |
| SEC-06 | Block web-API recovery and status changes on administrative accounts (`403 ACCESS_DENIED`), add `cli disable` and `cli reactivate` to `staff-cli.sh` (`V19`), Staff Portal CLI note and `"Operator CLI"` display, `PERMANENT` last-admin safeguard, permission-before-demo-guard ordering | [SEC-06](contracts/SEC-06-admin-account-lifecycle-boundary.md) | [x] |
| SEC-07 | Block post-check-in cancel, remove, and leave (`409 ENTRY_ALREADY_RECORDED`, `V20` trigger, disabled passenger UI controls), hard-block conflicting `RELEASED` late and exception admissions, include all `dining_entry` rows in overlap and duplicate-session checks | [SEC-07](contracts/SEC-07-dining-entry-and-reservation-integrity.md) | [x] |
| SEC-08 | Uniform `10`-failure / `15`-minute passenger login limit with progressive backoff (`5m` -> `15m` -> `60m`, `V21`), group-bound `"passenger-pin:"` HMAC `pin_lookup` | [SEC-08](contracts/SEC-08-passenger-login-hardening.md) | [x] |
| SEC-09 | Portal-isolated `LoginCapacity`, out-of-transaction/out-of-lock Argon2id on passenger login and staff password change, 5-failure temporary-session revocation and audit (`V22`), lock-free anonymous CSRF (`5 min` TTL) and batched cleanup, per-restaurant menu upload quotas and fair worker drain | [SEC-09](contracts/SEC-09-lock-and-quota-hardening.md) | [x] |
| SEC-10 | Nginx SPA security headers, portal-isolated API proxying, local-only OpenAPI gating, Dockerfile `@sha256:` pinning and two-tier Trivy policy, S3 backup bucket versioning, custom SSM Command Documents replacing `AWS-RunShellScript` | [SEC-10](contracts/SEC-10-proxy-supply-chain-and-demo-infra-hardening.md) | [x] |

## M4. ORDINARY ACTIVITY SERVICES

Supervised children's activities are outside Phase 1. Do not enable them without the Phase 3 safety controls.

- **Decision gate:** Start A-01 only after every task in [Backend architecture before M4](#backend-architecture-before-m4) is approved, or is closed with recorded evidence (developer decision, 28 November 2026).

### A-01 — Manage and discover ordinary activity sessions

- [ ] **Task complete**
- **Result:** Authorized staff can manage ordinary sessions at activity venues. Passengers can find open-access and reservable activities.
- **Acceptance checks:** The system prevents overlapping uncancelled sessions at one venue and permits back-to-back sessions. Activity details belong to voyage-specific sessions. Open-access activities do not accept reservations or attendance scans. Staff permissions apply to the correct venue.
- **Decision gate:** Approve the final activity interval constraint and session contract.
- **References:** PRD 10.1-10.2; TDD 3.4, 5.

### A-02 — Save an open-access activity

- [ ] **Task complete**
- **Result:** A passenger can save or remove an open-access activity and view it in Saved Activities.
- **Acceptance checks:** The saved item belongs to the logged-in passenger. Saving an item does not create a reservation or attendance record. A passenger cannot change another passenger's saved items.
- **References:** PRD 7.2, 10.1; TDD 3.4, 7.3.

### A-03 — Create an individual activity reservation

- [ ] **Task complete**
- **Result:** An eligible adult passenger can reserve one place in an ordinary reservable activity.
- **Acceptance checks:** The backend checks eligibility, available capacity, and the activity booking window. The default booking close is 60 minutes before scheduled start. Duplicate and concurrent requests do not exceed the applicable capacity. The result is saved and visible to the passenger.
- **Dependencies:** Approved adult eligibility rule and the applicable activity reservation contract.
- **References:** PRD 8.1-8.2, 10.1; TDD 3.4, 4.2.

### A-04 — Manage group activity reservations

- [ ] **Task complete**
- **Result:** An eligible adult can reserve for eligible booking-group members and manage an ordinary activity reservation.
- **Acceptance checks:** Per-attendee records, group restrictions, manager identity, permitted attendee changes, cancellation, and manager succession follow the approved rules. Capacity changes are atomic. A minor cannot manage the reservation.
- **Decision gate:** Use the approved cancellation and attendee-modification cutoffs. Do not infer them from booking closure.
- **References:** PRD 7.3, 8.2-8.4, 10.1; TDD 3.4, 4.2.

### A-05 — Record ordinary activity attendance

- [ ] **Task complete**
- **Result:** Authorized activity staff can record entry scans. Staff can also record exit scans when the session setting enables them.
- **Acceptance checks:** Entry is required for reservable activities. Exit scanning is off by default. The system checks venue scope, session state, applicable capacity, and attendee identity. The 10-minute no-show grace period and 15-minute normal late-admission cutoff apply. No-show release is manual; duplicate scans are safe.
- **References:** PRD 8.5, 10.1, 16.5; TDD 3.4, 7.4.

### A-06 — Record actual activity times and corrections

- [ ] **Task complete**
- **Result:** Authorized venue staff can confirm actual start and end times and correct those times with a reason.
- **Acceptance checks:** Scheduled times, actual times, and attendance closure remain separate state items. Confirmations use server timestamps. Corrections retain old and new values, actor, reason, and an immutable history. An actual-time correction does not change the published schedule or reminders.
- **Scope limit:** Phase 3 adds the remaining advanced attendance-correction and supervised-child safety functions.
- **References:** PRD 10.4, 12.1-12.2, 22.3; TDD 3.4, 4.2.

### A-07 — Combine dining and activity passenger views

- [ ] **Task complete**
- **Result:** My Itinerary, Saved Activities, and Managed Reservations show the applicable dining and activity information.
- **Acceptance checks:** My Itinerary contains only the passenger's own confirmed attendance items. A saved and reserved activity appears once in that itinerary. A managed reservation does not make its manager an attendee. The views use queries to the owning modules and do not copy reservation records.
- **References:** PRD 7.2, 7.4; TDD 2.1, 7.3.

## M5. NOTIFICATIONS, REMINDERS, AND MANUAL PAYMENT RECORDS

### N-01 — Deliver in-app operational notifications

- [ ] **Task complete**
- **Result:** The system can save and deliver a passenger notification through a durable PostgreSQL job. The passenger can view the message.
- **Acceptance checks:** The worker uses the approved polling, batch, retry, and failure settings. Duplicate execution does not create duplicate effects. Jobs survive application restart. Message history remains available as required. Phase 1 does not add SMS, push delivery, or passenger email. The system sends the dining reservation notifications in PRD 13.5 for removal by a manager and for cancellation.
- **References:** PRD 13, 22.1; TDD 2.1, 7.1.

### N-02 — Publish announcements and important banners

- [ ] **Task complete**
- **Result:** Authorized staff can publish an announcement to an approved target group. A passenger can view applicable announcements and dismiss an important banner.
- **Acceptance checks:** The system supports voyage, passenger group, booking, cabin, and session-attendee targeting. Banner dismissal is per passenger. Expired announcements remain in recipient history. Withdrawn announcements no longer appear as active messages and remain available for authorized audit review.
- **References:** PRD 13.1-13.3; TDD 3.1, 3.6, 7.1.

### N-03 — Send passenger itinerary reminders

- [ ] **Task complete**
- **Result:** A passenger can receive a reminder for a saved or reserved item and set the reminder time for that item.
- **Acceptance checks:** The default reminder time is 30 minutes before the item. Individual settings take effect. A cancelled item does not keep an invalid reminder. The system saves jobs with UTC due times and the correct ship-local context.
- **References:** PRD 13.4; TDD 3.3, 7.1.

### N-04 — Notify passengers about significant menu changes

- [ ] **Task complete**
- **Result:** Authorized restaurant staff can mark a menu change as significant. The system notifies affected reservation attendees.
- **Acceptance checks:** Only affected attendees receive the message. A routine menu change does not send an automatic notification. Authorized staff can apply the approved late cancellation exception to selected attendees. Complimentary dining has no cutoff before the start, so the exception applies to paid dining (PRD 9.7). These actions keep the required audit and reservation history.
- **Dependencies:** D-01 or D-02, N-01, and the approved cancellation rules.
- **References:** PRD 9.6-9.7, 13.5; TDD 3.6, 7.1.

### N-05 — Reschedule, cancel, or restore an activity session

- [ ] **Task complete**
- **Result:** Authorized staff can change a published activity schedule, cancel a session, or restore a cancelled session.
- **Acceptance checks:** Rescheduling keeps valid reservations and updates cutoffs, reminders, and notices. Cancellation cancels the session's reservations and notifies affected attendees. Restoration does not restore old reservations and informs previously affected passengers. An actual-time correction does not trigger a schedule change.
- **Dependencies:** A-01, A-03, N-01, and N-03.
- **References:** PRD 10.4-10.6, 13.5; TDD 3.4, 4.2, 7.1.

### N-05.1 — Change the time of or cancel a booked dining session

- [ ] **Task complete**
- **Result:** Authorized restaurant staff can change the time of a dining session that has active reserved places, or cancel the session.
- **Acceptance checks:** The backend checks `dining.sessions.manage` at the restaurant. A time change keeps the restaurant overlap rule. The system notifies each affected attendee (PRD 13.5). Changes keep the required reservation history and audit records. Concurrent reservation changes cannot create invalid results.
- **Decision gate:** Approve these rules in the PRD before coding: the effect on an attendee whose place conflicts with the dining reservation limits after a time change, the state of the reservations of a cancelled session, and whether a cancelled session still blocks its time in the restaurant.
- **Developer decision, 8 November 2026:** Added because PRD 13.5 requires notifications for these changes. R-01 blocks them until this task.
- **Dependencies:** R-01, R-03, N-01, and N-03.
- **References:** PRD 8.2, 9.1, 13.5; TDD 3.2, 4.1, 7.1.

### N-06 — Transfer an activity session to another venue

- [ ] **Task complete**
- **Result:** Authorized staff can transfer a session to another venue when the approved rules permit it.
- **Acceptance checks:** The backend checks permission at both venues. It checks schedule, venue capacity, reservation capacity, physical attendance, and applicable supervisor requirements. It does not cancel reservations to make room. Conflicting transfers do not create invalid results. Applicable schedule notices and reminders are updated.
- **Dependencies:** A-01, A-05, N-01, and N-03. Supervised-child operations remain disabled in Phase 1.
- **References:** PRD 10.3-10.5, 16.5; TDD 3.4, 4.2.

### N-07 — Apply an approved ship-local timezone change

- [ ] **Task complete**
- **Result:** Authorized staff can change the voyage's ship-local timezone after the product rule for existing schedules and reminders is approved.
- **Acceptance checks:** The system applies the approved effect to published schedules, booking windows, and reminder jobs. It does not silently change existing times. Time calculations remain consistent across both applications.
- **Decision gate:** The PRD must define the effect on existing schedules and reminders before this task starts.
- **References:** PRD 3.1, 8.1, 23.1; TDD 3.3, 7.1, 10.

### N-08 — Add charges to paid dining and activity reservations

- [ ] **Task complete**
- **Result:** Passengers can see the applicable prices and reserve paid dining or activity places. The Payment module records one agreed charge for each attendee.
- **Acceptance checks:** A voyage uses MYR or SGD without automatic conversion. Final attendee charges use the approved HALF_UP rounding rule. Reservation totals equal the sum of attendee charges. A confirmed unpaid reservation still holds capacity. Reservation and payment states remain separate.
- **Decision gate:** Approve the attendee charge, price, currency, and integration contracts.
- **References:** PRD 14.1-14.2; TDD 2.1, 3.6, 4.2.

### N-09 — Record external payments, refunds, and adjustments

- [ ] **Task complete**
- **Result:** Authorized staff can record external payments and refunds and adjust the applicable attendee charges. The portal does not process money.
- **Acceptance checks:** One payment can be allocated to more than one attendee. Partial allocations work. Payment method, reference, amount, allocation, refunds, and adjustments remain traceable. The backend enforces staff permissions. Changes have the required history and audit records.
- **Dependencies:** N-08 and an approved payment permission matrix.
- **References:** PRD 14.2-14.3, 16.6; TDD 3.6, 4.2.

### N-10 — Apply paid-admission and dining-payment rules

- [ ] **Task complete**
- **Result:** Attendance operations use the correct per-attendee settlement status.
- **Acceptance checks:** A paid activity attendee cannot enter before that attendee's required charge is fully settled. Dining admission does not require prior payment. Staff can record the external dining payment after the meal. An unpaid reservation is not cancelled automatically and does not release capacity. Regression tests cover free and paid sessions.
- **Dependencies:** D-03, A-05, N-08, and N-09.
- **References:** PRD 14.2; TDD 3.6, 4.2.

## M6. BASIC OPERATIONAL DASHBOARD, CLOUD DEPLOYMENT, AND PHASE COMPLETION

### C-01 — Show the current-voyage operational dashboard

- [ ] **Task complete**
- **Result:** Authorized staff can view the current voyage's operational counts and session status.
- **Acceptance checks:** The dashboard shows passenger totals, onboard and ashore counts, current-day reservations, dining and activity session status, reserved-capacity use, and recorded attendance. It does not label dining entry totals as exact live occupancy. It uses source module queries and does not add a reporting warehouse.
- **Decision gate:** Approve the dashboard query contract.
- **References:** PRD 17; TDD 2.1, 3.6, 7.3.


### F-10 — Deploy the complete Phase 1 MVP to the cloud

- [ ] **Task complete**
- **Result:** The complete Phase 1 MVP is available through the approved cloud design. The deployed application uses fictional data only.
- **Dependencies:** C-01 and accepted in-scope functional tasks from M1 to M5. The F-07 inactivity timer remains required. The [early cloud deployment](#early-cloud-deployment-of-m1m3) builds the cloud setup first. F-10 then checks that the complete MVP deploys with it. Deferred session viewing and individual revocation are excluded.
- **Acceptance checks:** Terraform provisions the approved AWS resources. GitHub Actions builds and deploys an ARM64 image through ECR with AWS OIDC. Each frontend hostname uses a working same-origin `/api/v1` proxy. HTTPS, cookie behavior, CSRF checks, migrations, and health checks work after deployment. The cloud deployment uses the tested container builds and environment-specific configuration. EC2 has no public SSH port.
- **Decision gate:** The same-origin proxy and header-forwarding mechanism is approved in the F-10 contract (Decisions 3 and 4, revised on 25 November 2026).
- **References:** TDD 1.2, 6.3, 8.1, 10.

### C-02 — Verify cloud operations and recovery

- [ ] **Task complete**
- **Result:** The deployed Phase 1 application has the approved monitoring, backup, and recovery functions.
- **Acceptance checks:** CloudWatch, Actuator, and AWS Budgets provide the required signals. Daily encrypted `pg_dump` backups use private AWS S3 and seven-day retention. A monthly isolated restoration test is configured and one restoration test succeeds before Phase 1 acceptance. Notification failures and backup failures are visible. The previous backend image is available for recovery; migration rollback risks are documented in the release procedure.
- **Dependencies:** F-10 and N-01.
- **References:** TDD 8.1-8.3, 9.

### C-03 — Verify and accept the complete Phase 1 MVP

- [ ] **Task complete**
- **Result:** The developer can demonstrate the complete fictional passenger-services workflow and the applicable staff operations in the deployed system.
- **Acceptance checks:** All in-scope Phase 1 tasks are accepted. Deferred session viewing and individual revocation are excluded. The F-07 inactivity timer remains required. End-to-end tests cover dining, ordinary activities, itinerary, notifications, payments, and dashboard. Security tests cover cross-group access, wrong-venue permissions, sessions, CSRF, and private data. Integration tests cover capacity races, uniqueness, migration constraints, retries, and failure recovery. CI passes. No Phase 2 or Phase 3 function is claimed as complete.
- **References:** PRD 22.1, 22.4-22.5, 24; TDD 9-10.

---

# 4. DEPENDENCIES AND DECISION GATES

Do not create another decision log. Record an approved product decision in the PRD. Record an approved technical decision in the TDD or the relevant feature contract.

| Gate | Required before | Authority |
|---|---|---|
| Adult age threshold and reference date. Approved on 8 November 2026 (PRD 8.2). | R-03, R-04, A-03, A-04 | PRD |
| Reservation cancellation and attendee-modification cutoffs. Complimentary dining approved on 8 November 2026 (PRD 8.3). Activities and paid dining remain open. | R-06, A-04, N-04 | PRD |
| Reservation without an eligible adult attendee. Approved on 10 November 2026 (PRD 8.4): the system cancels the reservation. | R-06 | PRD |
| Effect of ship-local timezone changes on existing schedules and reminders | N-07 | PRD |
| Passenger PIN creation, collision handling, and failed-attempt attribution | F-09 | TDD or feature contract |
| Passenger session inactivity time | F-09 | TDD or feature contract |
| Qualifying staff foreground actions | F-07 | Feature contract |
| Final schemas, constraints, API requests, responses, permissions, and retry behavior | Each affected feature task | Feature contract |
| Dining and activity interval constraints | R-01 and A-01 | Feature contract |
| Effect of a time change or cancellation of a booked dining session on its reservations | N-05.1 | PRD |
| Repeat and copy of dining sessions: product rule, then batch API, skip rules, and retry behavior. Approved on 10 November 2026 (PRD 9.1, R-01.1 contract). | R-01.1 | PRD, then feature contract |
| Same-origin proxy and cookie/header forwarding. Approved in the [F-10 contract](contracts/F-10-cloud-deployment.md) (24 November 2026). Revised on 25 November 2026: nginx on the server behind a custom domain. U1 is closed. | F-10.6 | TDD or deployment contract |
| Dashboard query definitions | C-01 | Feature contract |

**Scope note:** A feature contract is not a second execution plan. Make one when the task needs an approved technical contract. Do not specify all feature contracts before development starts.

**Later-phase gates:** Phase 2 still needs a design for early-disembarkation coordination, real scanning, secure cloud-to-ship synchronization, and ship-local deployment. Processing real passenger data also needs a backup strategy that satisfies the PRD's permanent-deletion requirements. Phase 1 does not prove these capabilities.

---

# 5. PHASE 1 COMPLETION CRITERIA

The developer can accept Phase 1 when all these conditions are true:

- [ ] The application uses the approved modular monolith, PostgreSQL database, and two frontends. The complete workflow runs locally with Docker Compose before cloud deployment.
- [ ] Passenger and staff authentication, the applicable permissions, and essential audit controls work.
- [ ] Passengers can use the applicable dining and ordinary activity functions from start to finish.
- [ ] Staff can manage the applicable sessions, menus, reservations, attendance, roles, notifications, and payment records.
- [ ] My Itinerary, Saved Activities, Managed Reservations, and the operational dashboard show the correct data.
- [ ] Automated tests verify valid behavior, invalid requests, concurrent operations, security boundaries, and important failure cases.
- [ ] After local functional completion, the cloud deployment works with fictional data. Monitoring, backup, and tested restoration are available.
- [ ] The developer has reviewed and approved every in-scope task and the complete MVP. The F-07 inactivity timer remains required. Deferred session viewing and individual revocation are excluded.
- [ ] The team has not presented Phase 2 or Phase 3 functions as complete.

**Phase 1 is a portfolio demonstration.** It is not approval to process real passenger identity data or to operate a real ship-local system.
