# F-07 — Independent staff inactivity timers

**Status:** Approved
**Date:** 2026-11-07
**Sources:** [PRD v1.2 §15.8](../PRD_v1.2.md), [TDD v0.17 §§6.1–6.2, 10](../TDD_v0.17.md),
[Phase 1 plan F-07](../IMPLEMENTATION_PLAN_Phase1.md#f-07--implement-independent-staff-inactivity-timers),
[F-07 scope review](../reviews/F-07-scope.md), [F-05 contract](F-05-staff-authentication-audit.md), [F-06 contract](F-06-manual-staff-account-management.md).
**Approval:** The developer approved Decisions 1–8 with the recommended option for each in chat on 7 November 2026. Decision 2 includes `GET /audit/events` as a qualifying route. This approval authorizes implementation. Task completion approval remains separate under the implementation plan.

## 1. Scope

Each staff session ends after 30 minutes without a qualifying foreground action. A qualifying action restarts the timer of that session only.

This contract extends the F-05 session rules. Login, logout, CSRF, account disabling, password reset, and the temporary-password deadline do not change.

Out of scope:

- Session viewing and individual revocation. These are deferred indefinitely (PRD §15.8). Do not add their APIs or screens.
- Passenger sessions. Their inactivity duration and renewal rules are defined in [F-09](F-09-passenger-login.md).
- An expiry warning, countdown, or "stay signed in" control. The sources do not require them.

Work split under `AGENTS.md`: Codex implements the backend. Claude does the frontend step (if there is one), integration, final verification, the report, and delivery.

### Pre-implementation baseline (7 November 2026)

- Login writes `lastForegroundActionAt`. No request writes it again. A session therefore ends 30 minutes after login, whatever the user does.
- The expiry check compares `lastForegroundActionAt` with the JVM clock. Login writes the value from the PostgreSQL clock.
- The code never calls `setLastAccessedTime`. The framework `expiry_time` is therefore 30 minutes after the session was created, which is at the first `GET /auth/csrf`, before login. The cleanup job and `JdbcIndexedSessionRepository.findById` delete the session at that time. F-06.2 `signedInNow` also reads `expiry_time`.

If F-07 restarts only `lastForegroundActionAt`, the framework still deletes an active session 30 minutes after it was created. Decision 4 corrects this.

## 2. Feature Decisions

The developer approved the recommended option for each decision on 7 November 2026. The other options stay in this section as a record.

### Decision 1 — How the server identifies a qualifying action

| Option | Rule | Frontend effect |
|---|---|---|
| **A (recommended)** | The server classifies each route in one table. The client sends no marker. | No frontend change. |
| B | The client adds a header to automatic requests. The server does not restart the timer for marked requests. | Change `staffApi.ts`, the session checks in `App.tsx` and `PasswordChange.tsx`, and the automatic re-reads. Add component tests. |

Reason for A: Phase 1 staff screens have no polling and no downloads. Under A, the automatic requests listed below either are non-qualifying routes or occur in the same moment as a user action. A client marker does not add security: any client can call a qualifying route directly.

Under A, these automatic requests have no effect on the timer:

- `GET /auth/csrf` before each write, and `GET /auth/session` when the page loads and after a failed password change. Both are non-qualifying (Decision 2).
- `GET /accounts/{staffId}` immediately after a save or status change. It qualifies, but it comes within seconds of the qualifying write.

### Decision 2 — Qualifying routes

| Route | Qualifies | Note |
|---|---|---|
| `GET /auth/csrf` | No | Sent automatically before each write. |
| `POST /auth/login` | Starts the timer | F-05 behavior. |
| `GET /auth/session` | No | Automatic session check. F-05 rule: this read does not restart the timer. |
| `POST /auth/logout` | No | Ends the session. |
| `POST /auth/password` | Yes | On success, the existing rule ends all sessions of the account. |
| `GET /accounts` | Yes | Account list and its pages. |
| `POST /accounts` | Yes | |
| `POST /accounts/search` | Yes | |
| `GET /accounts/{staffId}` | Yes | |
| `GET /accounts/{staffId}/identity-history` | Yes | |
| `PUT /accounts/{staffId}/identity` | Yes | |
| `POST /accounts/{staffId}/status` | Yes | |
| `POST /accounts/{staffId}/recovery` | Yes | |
| `GET /audit/events` | Yes | Approved 7 November 2026. This changes the F-05 rule that F-05 reads do not restart the timer, for this route only. |
| `GET /openapi` | No | Documentation (local development only; returns `404` when `cruise.openapi.enabled=false`, `SEC-10`). It does not use a staff session. |

Rule for later routes: each new route must state its classification in its feature contract. Polling, background, and download routes are non-qualifying (PRD §15.8, TDD §6.2). The exceptions are the routes for the requests that PRD §15.8 lists. D-01-D-02 and D-03-D-05 classify those routes as qualifying. A route without a classification must fail an automated test.

### Decision 3 — Which outcomes restart the timer

A qualifying route restarts the timer only when all of these conditions are true:

1. The request has a session that is not expired (Decision 5) and resolves to an available actor.
2. The request passes the CSRF check, when the route needs one.
3. The operation returns a result and its transaction commits.

| Option | Outcomes that restart the timer |
|---|---|
| **A (recommended)** | Every committed result, including `400`, `403 ACCESS_DENIED`, `404`, and `409`. The user acted, even when the request was rejected. Example: a user who corrects form errors for 30 minutes stays signed in. |
| B | Only `2xx` results. |

In both options, these results never restart the timer: `401`, `403 CSRF_INVALID`, `413`, `429`, `503`, and any result whose transaction rolls back.

### Decision 4 — Keep the framework expiry aligned

When login or a qualifying action restarts the timer, set both values in the same save:

- `lastForegroundActionAt` = the action time (Decision 6).
- The Spring Session `lastAccessedTime` = the same instant. The framework then stores `expiry_time` = action time + 30 minutes.

A non-qualifying request changes neither value. This keeps the cleanup job, `findById`, and F-06.2 `signedInNow` consistent with the inactivity timer.

### Decision 5 — Expiry boundary

Keep the F-05 rule: a session is expired when `now − lastForegroundActionAt ≥ 1,800,000 ms`. At exactly 30 minutes the session is expired. At 29 minutes 59.999 seconds it is active.

### Decision 6 — Clock

Use the PostgreSQL `clock_timestamp()`, read after the session row lock, for the expiry check and for the new action time. Do not use the JVM clock for either value.

### Decision 7 — Restricted sessions (temporary password)

A restricted session uses the same inactivity timer. `POST /auth/password` qualifies (Decision 2). The existing `temporaryDeadline` still applies separately. The session ends at the earlier of the two times.

### Decision 8 — Audit

| Option | Rule |
|---|---|
| **A (recommended)** | Record no audit event for a timer restart or an inactivity expiry. PRD §21 does not require one. The existing login and logout events do not change. |
| B | Record a new `STAFF_SESSION_EXPIRED` event when a request finds an expired session. This needs an audit-action change. |

## 3. Interfaces and Data

- No route, request, response, or error changes. An expired session returns the existing `401 AUTHENTICATION_REQUIRED`.
- No migration. Use the existing `lastForegroundActionAt` session attribute and the Spring Session columns.
- Keep the route classification in one place in Staff & Access, next to the route table in `StaffApiRoutes`. Do not spread it across handlers.
- Frontend: no change under Decision 1 A. The existing `401` handling shows "Your session ended. Sign in to continue."

## 4. Failure and Consistency Rules

- Keep the F-05 lock order. Lock the session row, read the database clock, then check expiry.
- The server deletes an expired session and returns `401`. A later request cannot restore it.
- Restart the timer in the transaction of the operation, after the operation result and before commit. If the transaction rolls back, the timer does not change.
- If the operation deleted the session (logout, password change, or disabling or resetting the own account), do not save the session. Never recreate a deleted session from a stale object.
- Two requests on the same session run one after the other under the row lock. The server keeps the later action time.
- A request on one session never changes the timer of another session, including another session of the same account.

## 5. Acceptance Checks

Check with PostgreSQL integration tests. Set `lastForegroundActionAt` and the database clock reference directly, as the existing F-05 test does.

- A qualifying action at 29:59 restarts the timer. The session is still active 29:59 after that action.
- A session with no qualifying action is expired at exactly 30:00 and active at 29:59.999.
- Two sessions of one account: an action in one session does not restart the other.
- Each non-qualifying route, and each excluded outcome (Decision 3), leaves `lastForegroundActionAt` and `expiry_time` unchanged.
- A qualifying action also moves `expiry_time` to action time + 30 minutes. The cleanup job does not delete an active session 30 minutes after it was created.
- A request on an expired or revoked session returns `401` and does not restore the session.
- A rolled-back operation does not restart the timer.
- A restricted session ends at the earlier of its inactivity time and `temporaryDeadline`.
- F-06.2 `signedInNow` is false after inactivity expiry and true after a recent qualifying action.
- Every route in `StaffApiRoutes` has a classification.
- Regression: logout, account disabling, password reset, password change, CSRF, and authorization tests continue to pass.

Run the applicable [local checks](../../README.md#run-checks-locally). Record actual results in the F-07 report.
