# F-05 — Staff authentication and essential audit records

**Status:** Approved
**Date:** 3 November 2026
**Sources:** [PRD v1.2 §§15–16, 21](../PRD_v1.2.md), [TDD v0.17 §§2–3, 5–6, 8.1.2](../TDD_v0.17.md),
[Phase 1 plan F-05](../IMPLEMENTATION_PLAN_Phase1.md#f-05--implement-staff-login-and-essential-audit-records).
**Approval:** Developer approved the complete contract and authorized implementation on 3 November 2026.
The developer authorized the local Swagger UI addition and Spring Security CSRF validation on 4 November 2026.
Task completion approval remains separate under the implementation plan.
**Amendment:** [UI-01](../IMPLEMENTATION_PLAN_Phase1.md#ui-01--apply-the-bridge-at-dusk-design-to-the-staff-portal) user-area amendment. The developer approved it and authorized implementation on 5 November 2026.
**Amendment:** [F-07](F-07-staff-sessions.md) qualifying foreground actions. `GET /audit/events` now restarts the inactivity timer. `GET /auth/session` still does not. The developer approved it on 7 November 2026.

## 1. Scope

Implement fictional staff login/logout, database sessions, and an administrative audit-read API.
Account management and recovery are defined in [F-06](F-06-manual-staff-account-management.md). Venue roles and assignments are defined in [F-08](F-08-venue-scoped-access.md).
Session listing and individual revocation are deferred indefinitely under the [approved scope decision](../reviews/F-07-scope.md).
[F-07](F-07-staff-sessions.md) defines independent inactivity timers. Existing logout and account-wide revocation controls remain required.
Do not add passenger authentication, a dashboard, recovery links, registration, or cloud deployment.
F-05 uses active fictional accounts with permanent credentials. It does not implement temporary-password recovery or mandatory password change.

## 2. Feature Decisions

- Generate `STAFF-000001` using `staff_id_sequence AS bigint START WITH 1 INCREMENT BY 1 NO CYCLE` and a database default function.
- Pad the positive decimal suffix to `greatest(6, length(number_as_text))`. Allow gaps. Never reset, truncate, cycle, or reuse numbers.
- Require canonical IDs: exactly six digits below one million, otherwise unpadded digits, up to the positive bigint maximum.
- Reject zero, shortened IDs, missing prefixes, extra leading zeroes, embedded whitespace, and non-ASCII digits.
- The backend trims surrounding whitespace and uppercases ASCII letters before parsing, lookup, and rate limiting.
- The form uppercases actual typed/pasted Staff ID values and preserves caret/selection positions. Never capitalize or normalize passwords.
- Accept nonempty passwords up to **256 UTF-8 bytes** and login bodies up to **8 KiB**. Password-creation rules remain F-06.
- Count credential failures in a rolling 15-minute window per canonical ID, including unknown IDs and unavailable accounts.
- The fifth failure starts a fixed 15-minute restriction. Success clears failures. Restricted attempts do not extend restriction.
- Exclude failures exactly 15 minutes old. Permit login at exactly the restriction end. Malformed requests do not count as credential failures.
- Use equivalent dummy-hash work when no usable account hash exists. Apply TDD §6.1's Argon2id parameters and shared-Wi-Fi protection.
- Login starts each session's 30-minute inactivity timer. Qualifying foreground actions follow [F-07](F-07-staff-sessions.md). Logout ends only the current session.

F-06 uses the same Staff ID generator.

### Login UI

Use the approved form and password-manager support. Prevent duplicate pending submissions, preserve Staff ID, and clear rejected passwords.
After login, show the user area, the signed-in confirmation, and Sign out. UI-01 amendment: the user area shows avatar initials, the staff name, and the Staff ID.
Make the initials from the first letters of the first and last words of the name. A one-word name gives one initial. If the account has no name, show only the Staff ID and no initials.
F-08 replaces the Staff ID on the second line of the user area with a role label. The F-08 contract defines that label.
Per the developer's 4 November 2026 review, the login form shows `Sign-in failed. Check your Staff ID and password.`
for `400 INVALID_REQUEST` and `401 INVALID_CREDENTIALS`. Preserve Staff ID and clear the rejected password in both cases.
API response codes, API messages, and failure-counting rules remain unchanged.
After successful logout/expiry, focus the login heading. Focus the feedback summary on rejection and associate field errors with controls.
Use polite pending/success announcements and alerts for errors. Support phone and desktop layouts. Use locally bundled fonts and [DESIGN.md](../../DESIGN.md).

### Local HTTPS and fixtures

Serve local Swagger UI at `/docs/` through the staff HTTPS origin using a separate local documentation container.
Requests use the current browser session and obtain fresh CSRF tokens automatically. Keep the raw OpenAPI contract unchanged.
Bundle all UI assets locally. Publish no documentation-service host port and include no Swagger UI assets in application runtime images.

Use staff Nginx TLS on container port 8443, published only at `127.0.0.1:5174`.
Origins: `https://localhost:5174` locally and `https://staff:8443` in browser tests.
Mount ignored `.local/tls/` read-only and exclude it from builds/images.
The developer authorized development-only CA/certificate generation. SANs: `localhost`, `staff`, `127.0.0.1`, `::1`.
Do not overwrite keys or change system trust stores. Document browser trust as a developer-controlled prerequisite.
Only disposable Playwright tests may bypass self-signed-certificate errors. Separately test CA-chain and hostname verification.
Passenger HTTPS and authentication follow [F-09](F-09-passenger-login.md). Keep the backend without a published host port and retain internal health access.
Require HTTPS for staff authentication. The trusted proxy overwrites forwarding headers. Cloud deployment follows milestone M6 of the implementation plan.

Load fictional staff explicitly, outside production migrations/artifacts, in one transaction. Refuse a nonempty staff dataset.
Allocate Staff IDs through the generator. Use developer-supplied passwords through a private terminal prompt and store only Argon2id hashes.
Do not accept persistent passwords in arguments or fixture SQL. Redirected input and fictional test credentials are for disposable automation only.
Use existing authorized database credentials. Provide accounts with/without `audit.read` and unavailable-account test variations.

## 3. Interfaces and Data

### Persistence and module interfaces

Add Flyway migrations after V2. Apply TDD §3's UUIDv7 defaults, timestamps, and module ownership.
Require listed fields unless nullable. Use named constraints, query indexes, and `NO ACTION` application foreign keys.

| Table | Fields and constraints |
|---|---|
| `staff_account` | `id uuid` primary key, `staff_id text` unique with generator default, `state text`, `created_at timestamptz` default server time. Use the PRD's four account states. Database checks enforce canonical IDs. Triggers reject identifier changes and ordinary account deletion. Preserve archived rows. |
| `staff_credential` | `id uuid` primary key, `staff_account_id uuid` unique account foreign key, `password_hash text`. Permanent credentials only. |
| `staff_admin_permission` | `id uuid` primary key, `staff_account_id uuid` account foreign key, `permission text`. Unique `(staff_account_id, permission)`. Permit only `audit.read` in F-05. |
| `staff_login_guard` | `id uuid` primary key, canonical `login_key text` unique, nullable `restricted_until timestamptz`. No account foreign key, so unknown IDs receive equivalent limits. |
| `staff_login_failure` | `id uuid` primary key, `guard_id uuid` guard foreign key, `failed_at timestamptz`. Index `(guard_id, failed_at)`. |
| `spring_session`, `spring_session_attributes` | Standard PostgreSQL schema from the Spring Session JDBC version managed by the approved Boot baseline. Flyway owns initialization. Preserve framework keys/indexes and the session-attribute cascade only. See TDD §3's framework exception. |
| `audit_event` | `id uuid` primary key, `occurred_at timestamptz`, nullable `actor_account_id uuid`, nullable `actor_staff_id text`, `action text`, nullable `target_type text`, nullable `target_id text`, `outcome text`, `request_id uuid`, nullable `reason_code text`. |

Internal account UUIDs and user-facing Staff IDs remain separate. Audit actor snapshots have no reverse Staff & Access foreign key.
Reject ordinary audit updates, deletes, and truncation through database protection. Expose no audit mutation API.
Future correction contracts must add applicable reasons/old-new values and domain history. F-05 adds no arbitrary confidential payload.

Configure `JdbcIndexedSessionRepository` directly with `ON_SAVE`, explicit saves, and `REQUIRED` transactions using the application datasource/transaction manager.
Do not register automatic servlet-session persistence or save security context at response completion.
Use request-local Spring Security context and resolve current account state/permissions on every protected operation.

Persist only `staffAccountId` as UUID text, `lastForegroundActionAt` as epoch-millisecond Long, and `csrfToken` as text.
Anonymous CSRF sessions omit the first two. Derive `principal_name` from `staffAccountId` through the repository index resolver.
Serialize permitted String/Long values as typed JSON bytes. Do not enable arbitrary Java-object deserialization.
Use the framework's 1,800-second timeout plus the independent foreground deadline. Reads update neither timestamp.
The [Spring Session JDBC reference](https://docs.spring.io/spring-session/reference/configuration/jdbc.html) defines framework schema and customization mechanisms.

| Owner | Public interface |
|---|---|
| Staff & Access | `StaffActor(UUID accountId, String staffId)`. `StaffAccess.currentActor()` returns the authenticated actor. `StaffAccess.requireAdministrativePermission(String permission)` returns that actor after authorization. Both reject unavailable accounts. |
| Audit | `AuditEventDetails(Instant occurredAt, UUID actorAccountId, String actorStaffId, String action, String targetType, String targetId, String outcome, UUID requestId, String reasonCode)`. Nullability matches storage. `AuditTrail.append(AuditEventDetails entry)` returns the generated event UUID and joins the caller transaction. |
| Audit | `AuditQuery(UUID before, int limit)`, `AuditEvent(UUID id, AuditEventDetails entry)`, `AuditPage(List<AuditEvent> items, UUID nextCursor)`. `AuditTrail.read(AuditQuery query)` returns an immutable page. |

The Staff & Access HTTP adapter enforces `audit.read` before calling Audit. This administrative read has no venue target.
Keep the one-way Staff & Access → Audit dependency. Only trusted application code supplies actor/event data.

### HTTP interfaces

Use `/api/v1/staff`, JSON, generated backend OpenAPI, and TDD §6's cookie/security controls.
Name the host-only staff cookie `STAFF_SESSION`. Keep passenger authentication separate.
Return `X-Request-ID` with a server-generated UUID and `Cache-Control: no-store` on these responses, including errors.

Use Spring Security's `CsrfFilter` for CSRF validation, with a `CsrfTokenRepository` adapter for the explicit JDBC sessions.
For sign-in, validate CSRF during preparation. Recheck the session and token in the transaction that commits sign-in. For menu uploads, apply the two checks in the dining menu contract. For other protected operations, keep CSRF validation and the operation in one transaction. Hold the session row lock until commit.
Use a session-backed CSRF token from 32 random bytes, encoded as unpadded URL-safe Base64.
Return it in JSON and require `X-CSRF-TOKEN` on login/logout and other state-changing operations.
Replace CSRF state after authentication/logout. Never persist credentials/tokens in browser storage or URLs.

| Method and path | Input | Success / access |
|---|---|---|
| `GET /auth/csrf` | None | `200 {token, headerName:"X-CSRF-TOKEN"}`. Anonymous or authenticated. |
| `POST /auth/login` | `{staffId, password}` | `200 {staffId}`, rotated session cookie. Valid CSRF and active permanent credentials. |
| `GET /auth/session` | None | `200 {staffId}`. Active staff session. |
| `POST /auth/logout` | Empty body | `204`, current session invalidated and cookie cleared. Valid CSRF. |
| `GET /audit/events` | Optional `before` UUID, `limit` default 20, range 1–100 | `200 {items, nextCursor}`. Active session and current `audit.read`. |

UI-01 amendment: permanent-session responses from `POST /auth/login` and `GET /auth/session` also return `fullName`.
This value is the current identity name of the signed-in account, or `null` if the account has no identity record. Return no other identity field.
Return no `fullName` to a restricted session. A decryption failure returns `503 SERVICE_UNAVAILABLE` and no partial identity data, as F-06 specifies.
Do not create an audit event for this own-name read. Developer decision, 5 November 2026. F-06 administrative account reads still create `STAFF_ACCOUNT_READ` events.

Audit items flatten the stored event fields, without a nested `entry`. Order by descending UUIDv7 with an exclusive cursor.
Return `nextCursor: null` at the end. Separate reads create separate audit events. The current read need not include its own event.

Errors contain `{code, message, requestId}`:

| Status / code | Message |
|---|---|
| `400 INVALID_REQUEST` | Some details aren't valid. Check the highlighted fields. (UI-02 wording, approved 5 November 2026) |
| `401 INVALID_CREDENTIALS` | Sign-in failed. Check your Staff ID and password. |
| `401 AUTHENTICATION_REQUIRED` | Sign in to continue. |
| `403 ACCESS_DENIED` | You do not have access to this operation. |
| `403 CSRF_INVALID` | Refresh this page and try again. |
| `409 ALREADY_AUTHENTICATED` | You are already signed in. |
| `413 REQUEST_TOO_LARGE` | The request is too large. |
| `429 LOGIN_RESTRICTED` | Sign-in is temporarily restricted. Try again later. |
| `503 SERVICE_UNAVAILABLE` | The service is unavailable. Try again later. |

## 4. Failure and Consistency Rules

### Retries

Use the same credential error for unknown IDs, wrong passwords, and unavailable accounts.
Preserve an active session on `409`. Return restriction `Retry-After` in seconds rounded upward.
Never retry login automatically. Each explicit submission counts separately. Resolve ambiguous responses through session status before another submission.
Logout is idempotent: without an authenticated session, return `204` after CSRF validation without attributed logout auditing.
If logout remains uncertain, check session status and offer an explicit retry with current CSRF state. Never recreate an ended session.

### Auditing, transactions, and cleanup

| Action | Outcome | Actor and target |
|---|---|---|
| `STAFF_LOGIN` | `SUCCESS`, `FAILURE`, `RESTRICTED` | Actor UUID/Staff ID on success only. Target `STAFF_ACCOUNT`, canonical submitted Staff ID. |
| `STAFF_LOGOUT` | `SUCCESS` | Current actor. Target `STAFF_ACCOUNT`, that Staff ID. |
| `AUDIT_READ` | `SUCCESS`, `DENIED` | Current actor. Target `AUDIT_EVENTS`, null target ID. |

Use rejection reasons `INVALID_CREDENTIALS`, `LOGIN_RESTRICTED`, or `ACCESS_DENIED`. Success has no reason.
Check supported combinations and required fields in application code and database checks.
Generate attribution/time server-side. Exclude secrets, request bodies, session identifiers, and confidential document data from audit/logs under TDD §6.3.

- Commit failure counters and failure audit together, despite the rejected authentication result.
- Commit session creation/rotation, successful-login audit, and counter reset together. Rollback leaves no new authenticated session/cookie.
- Commit logout revocation and audit together. On failure, return `503`, retain retry capability, and do not report successful logout or clear its cookie.
- Persist required audit-read events before returning protected data. Required persistence failure returns `503`.
- Return success/cookie changes only after commit. A delivery failure after commit is ambiguous, not a reason to undo committed state.
- Lock existing session rows before CSRF changes, login rotation, or logout. Recheck state/expiry. Never recreate deleted sessions from stale objects.
- Verify at most two staff sign-ins and two passenger sign-ins concurrently per backend process in portal-isolated `LoginCapacity` pools, each allowing two additional waiting requests for up to two seconds (`SEC-09`). Acquire verification permits only after CSRF and credential format validation pass. Return `503 SERVICE_UNAVAILABLE` when the portal pool is full or the wait expires. A capacity refusal adds no credential failure.
- Anonymous CSRF sessions expire after 5 minutes of inactivity and expand to 30 minutes on sign-in; expired-session cleanup deletes rows in bounded batches of 1000 (`SEC-09`).
- Unauthenticated `GET /api/v1/staff/auth/csrf` executes in a short standalone transaction without acquiring the shared staff advisory lock (`SEC-09`).
- Check CSRF and current restrictions before password verification. Release the transaction before hashing the password. Recheck the session, credential, account state, expiration, and restrictions under lock before recording the result.
- For login, acquire the session row lock before `pg_advisory_xact_lock(hashtextextended(login_key, 0))`. Then access guard rows.
- Read PostgreSQL `clock_timestamp()` after locking for rate-limit calculations. Guard cleanup uses the same advisory lock, without session locks.
- Discard transaction-local session objects after rollback. Never save them through a deferred response handler.
- Run session/guard cleanup every minute. For each candidate guard, lock and recheck in a separate transaction.
- Delete failures at least 15 minutes old. Delete unrestricted guards only with no failures remaining. Never clean central audit records here.

## 5. Acceptance Checks

Check through Docker Compose/PostgreSQL and browser tests:

- ID generation, expansion, gaps, concurrency, immutability, matching, form capitalization/caret handling, and unchanged passwords.
- UTF-8/body bounds, generic errors, rate-limit boundaries/concurrency/cleanup, hashes, CSRF, cookies, session rotation/independence/expiry, and access changes.
- Permission denial, audit attribution/pagination/immutability, secret exclusion, and rollback at each session/audit/counter persistence boundary.
- HTTPS, keyboard/phone states, retries, explicit fixture loading/refusal, migration/schema behavior, packaging, module boundaries, OpenAPI, and regression checks.

Run applicable [CI checks](../../README.md#run-checks-locally). Record actual results in the [F-05 report](../reviews/F-05.md).
