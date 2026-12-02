# F-09 — Fictional passenger login

**Status:** Approved
**Date:** 2026-11-07
**Sources:** [PRD v1.2 §§5.3, 7.1–7.3, 22.1–22.2](../PRD_v1.2.md), [TDD v0.17 §§2, 3.1, 5, 6.1, 6.3, 10](../TDD_v0.17.md),
[Phase 1 plan F-09](../IMPLEMENTATION_PLAN_Phase1.md#f-09--implement-fictional-passenger-login), [F-04 contract](F-04-fictional-data.md), [F-05 contract](F-05-staff-authentication-audit.md), [F-07 contract](F-07-staff-sessions.md).
**Approval:** The developer approved the recommended option for Decisions 1–9 in chat on 7 November 2026. Decision 4 selects 30 minutes. The developer answered P1 "no", P2 "no", and approved the P3 field set. [PRD §7.1](../PRD_v1.2.md#71-passenger-login) records P1 and P2. [TDD §6.1](../TDD_v0.17.md#61-authentication-sessions-and-rate-limits) records Decisions 1–4. This approval authorizes implementation after F-08 task approval. Task completion approval remains separate.
**Amendment:** [SEC-08](SEC-08-passenger-login-hardening.md) (approved 2 December 2026): amends Decisions 2 and 3 to enforce a uniform 10-failure / 15-minute limit per canonical booking reference with progressive backoff (`5 min -> 15 min -> 60 min`, 24-hour quiet reset, `V21`) independent of group size, and binds `pin_lookup` to each booking group (`HMAC-SHA256(key, "passenger-pin:" + bookingGroupId + ":" + pin)`).

**Development setup decisions:**

- The developer authorized Codex to generate the local PIN lookup key on 7 November 2026 (Decision 2).
  This authorization applies to this local key file only.
- Decision 6 is authorized: the developer authorized in chat on 7 November 2026 to make the development certificate again with the added `passenger` SAN. Do not overwrite the CA key or change system trust stores (F-05 rules).
- Decision 9 is authorized: the local loader generates fictional PINs with `SecureRandom`.

## 1. Scope

A fictional passenger signs in with a booking reference and an individual PIN. The system identifies exactly one passenger. The passenger portal then shows that passenger's basic voyage information. The passenger can sign out.

F-09 adds:

- Passenger credential storage, login guards, and passenger sessions in the Passenger module.
- Passenger authentication routes under `/api/v1/passenger`.
- An explicit local loader that gives fictional passengers activated PINs.
- The passenger login screen and the voyage summary screen.

Out of scope:

- Temporary-PIN issue and mandatory first-login PIN change. These are Phase 2 (PRD §22.2, TDD §6.1).
- A third login field. The plan forbids it.
- Passenger PIN reset by staff, and staff screens for passenger credentials.
- Group-member data, reservations, itinerary, and messages. Later tasks add them.
- Cloud deployment. F-10 selects the proxy.

### Order of work

The implementation plan permits one task at a time. F-08 is in progress. Implementation starts only after F-08 task approval.

Work split under `AGENTS.md`: Claude does the frontend, Codex does the backend, then Claude does integration, verification, the report, and delivery.

### Pre-implementation baseline (7 November 2026)

- `passenger_passenger` and `passenger_booking_group` exist (V2). No credential table exists.
- Booking references use exact, case-sensitive comparison. Fixture references are `FICTIONAL-NOV-001` and `FICTIONAL-DEC-001`.
- The passenger app shows only a health check. Nginx serves it over plain HTTP at `http://localhost:5173`.
- Spring Session JDBC uses the `spring_session` tables for staff sessions only. Staff session configuration is in `staffaccess`.
- F-08 adds migration `V7`. F-09 uses the next free version when it merges.

## 2. Feature Decisions

Each decision gives options and one recommendation. The developer selected the recommended option for each decision on 7 November 2026. The other options stay in this section as a record.

### Decision 1 — PIN format

| Option | Rule | Search space |
|---|---|---|
| A | 4 ASCII digits | 10⁴ |
| **B (recommended)** | 6 ASCII digits, leading zeroes permitted | 10⁶ |
| C | 8 ASCII digits | 10⁸ |

Reason for B: Decision 3 permits about 10 guesses per passenger PIN in 15 minutes. With 6 digits, one guess succeeds with probability 1 in 10⁶ for each PIN. 6 digits is also a common length to type on a phone.

Input rule for all options: the backend trims surrounding whitespace. A PIN that is not exactly the selected number of ASCII digits is malformed. A malformed PIN returns `400 INVALID_REQUEST` and does not count as a credential failure (F-05 rule). Never log, audit, or store the plain PIN.

### Decision 2 — Within-group collision handling and lookup

A login must identify exactly one passenger. Two passengers in one booking group must therefore never have the same PIN. Argon2id hashes with random salts cannot enforce this in the database.

| Option | Rule | Cost per login | New secret |
|---|---|---|---|
| A | Store only the Argon2id hash. At login, verify the submitted PIN against the hash of each passenger in the group. At issue, check the new PIN against each group hash and generate again on a match. | One Argon2id verification per group member (64 MiB each). | No |
| **B (recommended)** | Store the Argon2id hash and also a keyed lookup value: HMAC-SHA-256 of the PIN with a server key. Add a unique constraint on `(booking_group_id, pin_lookup)`. At login, find the one row with the lookup value, then verify its Argon2id hash. | One Argon2id verification. | Yes: a PIN lookup key file |

Reason for B: The database enforces uniqueness, including concurrent issue. Login cost does not increase with group size. This lowers denial-of-service risk on shared Wi-Fi. F-06 already uses a keyed matching value with a key file (`STAFF_IDENTITY_MATCHING_KEY_FILE`), so the pattern exists.

Risk for B: If the lookup key and the database leak together, an attacker can test all 10⁶ PINs quickly. Keep the key outside the database and outside images, as for the staff keys. Under AGENTS.md, the developer provides or authorizes the key. See the local authorization above.

Under both options, a collision during issue generates a new PIN. The issue fails after 20 collisions in a row and changes nothing.

### Decision 3 — Failed-attempt attribution (TDD §6.1)

A wrong PIN with a valid booking reference does not identify a passenger. A strict per-passenger counter is therefore not possible without a third field. The TDD does not permit a silent fallback to a group-wide lockout. This decision must therefore select a rule explicitly.

| Option | Rule | Effect |
|---|---|---|
| A | Add one failure to the counter of every passenger in the group. Restrict each passenger after 10 failures. | Same as a group lockout after 10 failures. Equal to the fallback that the TDD forbids without approval. |
| **B (recommended)** | One guard per canonical booking reference. Its failure limit is 10 × the number of passengers in the group that have an active credential. Restrict the reference for 5 minutes when the limit is reached. Unknown references, and groups without an active credential, use a limit of 10 (F-09.1). | An attacker gets the same total number of guesses as 10 per passenger. A group member can be restricted by guesses from another person. |
| C | Option B, and also a separate per-passenger counter for failures after a successful login in the same browser session. | More complex. No requirement needs it in Phase 1. |

Rules for B:

- Apply the shared login capacity limit from F-05 before the first database operation.
- A booking group without an active credential uses the unknown-reference limit of 10, not 0. One failure before PIN issue must not restrict the reference (developer decision, 8 November 2026, F-09.1).
- Count failures in a rolling 15-minute window. Exclude failures exactly 15 minutes old. Permit login at exactly the restriction end. (Same boundaries as F-05.)
- A successful login does **not** clear the guard failures. Reason: a group member could otherwise sign in between guesses and test the PINs of other group members without limit.
- A restricted attempt does not extend the restriction and does not verify the PIN.
- Use equivalent dummy Argon2id work for unknown references.
- Never restrict by IP address (TDD §6.1, shared Wi-Fi).
- TDD §6.1 records this rule. It replaces "per individual passenger".

### Decision 4 — Passenger session inactivity time

TDD §10 leaves this open and says the staff time does not apply automatically.

| Option | Inactivity time |
|---|---|
| A | 15 minutes |
| **B (recommended)** | 30 minutes |
| C | 60 minutes |

Reason for B: Passengers use their own phones on the ship, and a cabin can share a device. Phase 1 has no payment or document data in the passenger portal. 30 minutes is a balance between these risks and repeated sign-in.

Use the F-07 model: one server-side route table, a framework timeout equal to the inactivity time, and the database clock. Polling, background, and download routes do not qualify, with one exception: `GET /dining/menu-files/{fileId}`, the passenger menu file download, qualifies (developer decision, 28 November 2026). Classification of F-09 routes:

| Route | Qualifies |
|---|---|
| `GET /auth/csrf` | No |
| `POST /auth/login` | Starts the timer |
| `GET /auth/session` | No |
| `POST /auth/logout` | No |
| `GET /me/voyage` | Yes |
| `GET /openapi` | No. It reads no session. |

### Decision 5 — Passenger session storage

| Option | Rule |
|---|---|
| **A (recommended)** | Separate Spring Session JDBC tables `passenger_session` and `passenger_session_attributes`, owned by Passenger, with cookie `PASSENGER_SESSION`. |
| B | Share the `spring_session` tables. Separate by session attribute. |

Reason for A: TDD §6.3 requires separate passenger and staff authorization. Separate tables keep staff cleanup, F-06.2 `signedInNow`, and account-wide revocation unchanged. A passenger session can never resolve as a staff session.

Persist only `passengerId` (UUID text), `lastForegroundActionAt` (epoch milliseconds), and `csrfToken`. Use the F-05 typed JSON serializer rules. A staff cookie gives no passenger access, and a passenger cookie gives no staff access.

### Decision 6 — HTTPS for the local passenger origin

TDD §6.3 requires a `Secure` cookie. The passenger origin is plain HTTP now.

| Option | Rule |
|---|---|
| **A (recommended)** | Serve the passenger app with TLS, as for staff: container port 8443, published at `127.0.0.1:5173`. Add `passenger` to the development certificate SANs. |
| B | Keep HTTP and omit `Secure` locally only. |

Reason for A: B weakens an approved TDD rule. A needs the developer to authorize a new development certificate with the added SAN. A also changes Compose, Nginx, README URLs, and the full `verify.sh` browser and proxy checks.

### Decision 7 — Booking-reference input rule

| Option | Rule |
|---|---|
| **A (recommended)** | Trim surrounding whitespace and uppercase ASCII letters. Then compare exactly. Reject a reference longer than 64 characters or with characters other than `A–Z`, `0–9`, and `-` as `400 INVALID_REQUEST`. The form uppercases typed values and keeps the caret position (F-05 Staff ID rule). |
| B | Exact, case-sensitive comparison of the submitted value. |

Reason for A: Passengers read the reference from a document and can type lower case. Fixture references contain only upper-case letters, digits, and hyphens. A database check must then require stored references to match the same pattern. Confirm that no later booking-reference format conflicts with this rule.

### Decision 8 — Audit records

| Option | Rule |
|---|---|
| **A (recommended)** | Record `PASSENGER_LOGIN` (`SUCCESS`, `FAILURE`, `RESTRICTED`) and `PASSENGER_LOGOUT` (`SUCCESS`) through the Audit API. Staff actor fields are null. Target type `PASSENGER` with the passenger UUID on success and logout. Target type `BOOKING_GROUP` with the group UUID on failure for a known reference. Null target for an unknown reference. Never store the submitted reference or PIN. |
| B | Do not audit passenger logins in Phase 1. |

Reason for A: PRD §22.1 requires essential audit records, and F-05 audits staff login. Passenger may call Audit (TDD §2.3). The Audit actor fields are staff-shaped. Option A needs a database check change that permits these actions with null actors. It needs no new actor column.

### Decision 9 — Fictional PIN issue

AGENTS.md does not permit an agent to choose credential values without authorization.

| Option | Rule |
|---|---|
| **A (recommended)** | The developer authorizes the local loader to generate random 6-digit PINs with `SecureRandom`. The loader shows each booking reference, passenger name, and PIN once in the developer's terminal. It stores only the hash and lookup value. It never writes PINs to files or logs. |
| B | The loader asks the developer for one PIN per passenger through a private terminal prompt (F-05 staff loader pattern). |

For both options: the loader follows the F-04 and F-05 loader rules. It runs only explicitly, against the local Compose database, in one transaction. It refuses when passenger credentials exist. It gives every fixture passenger an active credential. Disposable automated tests use fictional PINs in test code.

### Product questions — answered 7 November 2026

[PRD §7.1](../PRD_v1.2.md#71-passenger-login) records P1 and P2.

- **P1.** A passenger with `participation_active = false` cannot sign in.
- **P2.** A passenger cannot sign in when the voyage status is `PLANNED` or `COMPLETED`. Only `ACTIVE` permits sign-in.
- **P3.** The voyage summary in Section 3 is approved.

Login eligibility rule: the backend permits sign-in only when the passenger has `participation_active = true` and the voyage status is `ACTIVE`. The `onboard` value has no effect, so an ashore passenger can sign in. Every failed eligibility check returns `401 INVALID_CREDENTIALS` and counts as one guard failure.

The backend checks eligibility at login and again on each authenticated request. If participation or voyage status changes, the next request returns `401 AUTHENTICATION_REQUIRED` and ends the session.

Fixture effect: Ada and Ben (November voyage, `ACTIVE`) can sign in. Ben is ashore. Cy (participation ended), Dee, and Eli (December voyage, `PLANNED`) cannot sign in. The loader still gives all five passengers credentials, so tests check the refusal with a correct PIN.

Minors can sign in (PRD §7.3). F-09 shows no reservation controls, so the adult threshold does not block F-09.

## 3. Interfaces and Data

### Persistence

Add one Flyway migration after the latest merged migration.

| Table | Fields and constraints |
|---|---|
| `passenger_credential` | `id uuid` primary key, `passenger_id uuid` unique foreign key, `booking_group_id uuid`, `pin_hash text`, `pin_lookup text` (Decision 2B), `state text` with only `ACTIVE` permitted in Phase 1, `created_at timestamptz`. Composite foreign key `(booking_group_id, passenger_id)` to `passenger_passenger(booking_group_id, id)`. Unique `(booking_group_id, pin_lookup)`. |
| `passenger_login_guard` | `id uuid` primary key, canonical `login_key text` unique, nullable `restricted_until timestamptz`. No group foreign key, so unknown references get equal limits. |
| `passenger_login_failure` | `id uuid` primary key, `guard_id uuid` foreign key, `failed_at timestamptz`. Index `(guard_id, failed_at)`. |
| `passenger_session`, `passenger_session_attributes` | Spring Session JDBC standard schema with these table names (Decision 5A). |

Phase 2 adds temporary-PIN states to `state`. Do not add them in F-09. Use `NO ACTION` foreign keys and named constraints (F-04 rules).

### HTTP interfaces

Paths are under `/api/v1/passenger`. Use F-05 rules for CSRF (`X-CSRF-TOKEN`), `X-Request-ID`, `Cache-Control: no-store`, session rotation after login, and the error body `{code, message, requestId}`.

| Method and path | Input | Success |
|---|---|---|
| `GET /auth/csrf` | None | `200 {token, headerName}` |
| `POST /auth/login` | `{bookingReference, pin}` | `200 {givenName}`, rotated `PASSENGER_SESSION` cookie |
| `GET /auth/session` | None | `200 {givenName}` |
| `POST /auth/logout` | Empty body | `204`. Idempotent, as F-05. |
| `GET /me/voyage` | None | `200` voyage summary below |
| `GET /openapi` | None | `200` generated OpenAPI 3.1 description in local development (`cruise.openapi.enabled=true`), `404` when disabled (`SEC-10`) |

The voyage summary fields follow the error table. `cabinLabel` is `null` when the passenger has no active assignment. The response contains data of the signed-in passenger only. It contains no data of other group members, no birth date, and no internal UUIDs.

| Status / code | Message |
|---|---|
| `400 INVALID_REQUEST` | Some details aren't valid. Check the highlighted fields. |
| `401 INVALID_CREDENTIALS` | Sign-in failed. Check your booking reference and PIN. |
| `401 AUTHENTICATION_REQUIRED` | Sign in to continue. |
| `403 CSRF_INVALID` | Refresh this page and try again. |
| `409 ALREADY_AUTHENTICATED` | You are already signed in. |
| `413 REQUEST_TOO_LARGE` | The request is too large. |
| `429 LOGIN_RESTRICTED` | Sign-in is temporarily restricted. Try again later. |
| `503 SERVICE_UNAVAILABLE` | The service is unavailable. Try again later. |

Unknown references, wrong PINs, and ineligible passengers (P1, P2) all return the same `401 INVALID_CREDENTIALS`.

**API documentation (developer decision, 8 November 2026).** The passenger API gets a Swagger UI, as the staff API does (F-05).

- The backend generates the description from the passenger route catalog (TDD §6). `GET /openapi` returns it without a session, as the staff `/openapi` does.
- The local passenger origin serves Swagger UI at `/docs/`. It uses the local docs container of the staff portal. Requests go to the same origin and use the current passenger session. The page gets CSRF tokens automatically.
- Swagger UI is local development tooling only, as for staff. Cloud deployment (F-10) decides its own documentation exposure.

Voyage summary (P3, approved): `{givenName, surname, bookingReference, shipName, voyageName, startDate, endDate, shipTimezone, cabinLabel}`.

### Module interfaces

Passenger owns credentials, guards, sessions, and the HTTP adapter. Passenger may call Voyage for ship and voyage data and Audit for events (TDD §2.3). Final Java names are an implementation choice. Later tasks need one public Passenger API that returns the authenticated passenger. Name it in the F-09 report.

### Frontend

- Phone-first login form with booking reference and PIN fields. The PIN field uses `type="password"`, `inputmode="numeric"`, and `autocomplete="current-password"`. Do not use `one-time-code`, because the PIN is permanent.
- Apply the F-05 form behavior: no duplicate pending submissions, keep the reference, clear a rejected PIN, focus and announcement rules, and the `400`/`401` message rule.
- After login, show the voyage summary and Sign out. Use the DESIGN.md Passenger Portal guidance: same tokens, new phone-first composition.
- On `401 AUTHENTICATION_REQUIRED` from any request, return to the login form and focus its heading.

**UI decisions, approved by the developer on 7 November 2026.** The [F-09 mockup](../design/F-09-passenger-mockup/index.html) shows each screen and state.

- Sign-in heading "Sign in". Intro: "Use your booking reference and your personal PIN." The navy band above the card shows "Moon Voyager / Passenger portal" and the horizon illustration on phones too.
- PIN field: one real input under six boxes in two groups of three. A "Show PIN" text button sits beside the label. No hint text.
- Check before sending: when the PIN is not exactly 6 digits, the form shows "Enter 6 digits." under the field and an error summary. The form sends no request. The server `400` rule stays unchanged.
- Summary heading "Welcome aboard, {givenName}". No privacy line.
- Dates: "Tue 3 Nov" in display type, with the year below it.
- Ship time: the UTC offset, with the IANA name below it. The browser calculates the offset from `shipTimezone`.
- `cabinLabel = null` shows "No cabin assigned".

## 4. Failure and Consistency Rules

Apply the F-05 transaction rules, with passenger tables and keys:

- Commit failure counters and the failure audit together.
- Commit session creation, rotation, and the success audit together. A rollback leaves no new session or cookie.
- Lock the session row, then take `pg_advisory_xact_lock` on the canonical login key, then access guard rows. Use `clock_timestamp()` after locks.
- Never retry login automatically. Each explicit submission counts once.
- Run guard and session cleanup every minute with the F-05 rules.
- PIN issue for one passenger is one transaction. A unique-constraint violation generates a new PIN (Decision 2).

**Amended by [SEC-09](SEC-09-lock-and-quota-hardening.md) (2 December 2026):** Passenger login now runs in two phases so `Argon2PasswordEncoder.matches` executes outside any database transaction or advisory lock under a passenger-isolated `LoginCapacity` pool (acquired only after CSRF and credential format validation), and Phase 3 re-verifies the session, restriction guard, and credential snapshot before signing in or recording a failure. Anonymous CSRF sessions expire after 5 minutes and expand to 30 minutes upon sign-in; cleanup deletes expired sessions in bounded batches of 1000.

## 5. Acceptance Checks

Check through Docker Compose, PostgreSQL 18, and browser tests:

1. Each eligible fixture passenger (Ada, Ben) signs in with the correct reference and PIN and sees only their own summary. Ben signs in while ashore.
1a. Cy, Dee, and Eli get `401 INVALID_CREDENTIALS` with the correct PIN. A change to participation or voyage status ends an active session at the next request.
2. Two passengers in one group sign in on separate sessions and see different summaries.
3. A passenger session cannot read another passenger's data. Changing a request value cannot select another passenger.
4. Unknown reference, wrong PIN, and a blocked passenger (P1, P2) return the same error with similar timing.
5. Malformed reference or PIN returns `400` and adds no failure.
6. Guard limit, 15-minute window boundaries, 5-minute restriction boundary, concurrent attempts, and no reset on success (Decision 3).
7. The database rejects a duplicate PIN in a group, including concurrent inserts. The database accepts equal PINs in different groups.
8. Stored data contains no plain PIN. Logs and audit records contain no PIN or submitted reference.
9. Inactivity expiry at exactly the selected time. Non-qualifying routes do not restart the timer.
10. `PASSENGER_SESSION` cookie has the TDD §6.3 properties. Staff and passenger cookies give no access to the other API.
11. CSRF rejection, logout idempotence, and session rotation.
12. Loader: explicit run only, refusal when credentials exist, rollback on failure, no PINs in files or logs.
13. Staff login, F-07 timers, and F-08 access checks continue to pass. Module boundaries verify.

Run full `verify.sh` locally, because F-09 changes browser tests, proxy configuration, and fixture loaders. Record results in the F-09 report.
