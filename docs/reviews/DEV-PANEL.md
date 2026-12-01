# DEV-PANEL — Opt-in local dev panel for voyages and fixtures

- **Task ID:** `DEV-PANEL`
- **Status:** Approved
- **Branch:** `task/dev-panel-local-fixture-ui`

## 1. Summary

Added an opt-in, local-only fixture UI proxied at `https://localhost:5174/dev/`. Developers can start it on demand (`docker compose up -d dev-panel`) to create, edit, shift dates, change status (`PLANNED` / `ACTIVE` / `COMPLETED`), or delete unreferenced voyages, toggle passenger participation and onboard flags, move booking groups between voyages, and reset demo data. Nothing enters the runtime backend image or cloud demo configuration.

## 2. Changes Made

- [DevPanel.java](../../backend/src/test/java/com/cruiseportal/demo/DevPanel.java): Test-only HTTP server reusing the existing `fixtures` image and `DemoSeeder`, with `X-Dev-Panel: 1` guard header on mutations, PostgreSQL validation, and per-timezone date-vs-status checks (`ACTIVE`: `startDate <= today <= endDate`, `PLANNED`: `startDate >= today`, `COMPLETED`: `endDate <= today`) with an optional `force` override.
- [index.html](../../tools/local/dev-panel/index.html): Lightweight vanilla HTML/CSS/JS UI mounted read-only into `dev-panel`, disabling invalid status buttons with tooltips and providing an **Allow edge-case override** checkbox.
- [compose.yaml](../../compose.yaml): Added `dev-panel` under `profiles: [tools]`.
- [staff.conf](../../frontend/nginx/local/staff.conf): Added `/dev/` proxy with dynamic DNS resolution and a 503 notice when `dev-panel` is stopped.
- [DevPanelTests.java](../../backend/src/test/java/com/cruiseportal/demo/DevPanelTests.java): Added 5 integration tests covering date-vs-status enforcement and `force: true` override.
- [README.md](../../README.md): Listed the opt-in Local Dev Panel URL.

## 3. Automated Verification

- **30 November 2026 (after tightening `COMPLETED` to `endDate <= today`):**
  - `docker compose --profile test run --rm backend-test mvn -B checkstyle:check test -Dtest=DevPanelTests`: Passed (0 Checkstyle violations; 5/5 tests in [DevPanelTests.java](../../backend/src/test/java/com/cruiseportal/demo/DevPanelTests.java) passed, including rejection of `COMPLETED` when `endDate > today`).
- **30 November 2026 (after date-vs-status validation):**
  - `bash tests/ci/quality.sh`: Passed (0 Checkstyle violations; ESLint, ShellCheck, Actionlint, Terraform, and rejection probes passed).
  - `bash tests/ci/verify.sh --local`: Passed — 318 backend tests (including 5 tests in [DevPanelTests.java](../../backend/src/test/java/com/cruiseportal/demo/DevPanelTests.java) covering HTML/state reads, guard-header rejection, voyage CRUD, date-vs-status rules and `force: true` override, passenger/group updates, and loopback HTTP serving), 80 passenger tests, and 172 staff tests.
- **30 November 2026 (initial full run):**
  - `bash tests/ci/verify.sh`: Passed (318 backend tests, 80 passenger tests, 172 staff tests, 90 browser tests, 10 proxy tests, and fixture/failure probes).

## 4. Manual Verification

1. Ensure the local stack is running (`docker compose up -d`).
2. With `dev-panel` stopped, open `https://localhost:5174/dev/` — expected: HTTP 503 message with the start command.
3. Run `docker compose up -d dev-panel` and refresh `https://localhost:5174/dev/` — expected: voyages and booking groups load; status switches, voyage creation, passenger toggles, and demo reset work immediately.
4. Stop it with `docker compose stop dev-panel`.

*(Verified locally on 30 November 2026: `staff` nginx reloaded, 503 confirmed when stopped, 200 HTML and live `/dev/api/state` confirmed when running.)*

## 5. Issues / Review Notes

None.
