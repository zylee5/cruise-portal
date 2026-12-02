# SEC-09 — Login/CSRF isolation, out-of-lock Argon2id, and menu upload quotas

**Status:** Approved
**Date:** 2026-12-02
**Sources:** [TDD v0.17 §§3.2, 6.1, 7.2](../TDD_v0.17.md), [F-05 contract](F-05-staff-authentication-audit.md), [F-06 contract](F-06-manual-staff-account-management.md), [F-09 contract](F-09-passenger-login.md), [D-01-D-02 contract](D-01-D-02-dining-menus.md).
**Approval:** Approved by the developer in chat on 2 December 2026. Task-completion approval remains separate.

## 1. Scope

SEC-09 eliminates cross-portal login starvation, removes Argon2id and anonymous CSRF issuance from shared database/advisory locks, adds failure revocation and auditing to temporary password changes, and bounds unattached menu file uploads and scanning queues.

Delivered:

- Isolated `LoginCapacity` concurrency budgets for staff vs. passenger portals (`CAND-15`).
- Two-phase out-of-transaction Argon2id refactoring for `PassengerLogin` (`CAND-15`) and `PasswordService.changePassword` (`CAND-01`).
- Temporary-session failure counter, session revocation after `5` failed `temporaryPassword` attempts, password-reuse short-circuit, and failure audit recording on `POST /api/v1/staff/auth/password` (`CAND-01`).
- Lock-free anonymous `GET /api/v1/staff/auth/csrf`, reduced `5`-minute TTL for unauthenticated CSRF sessions on both portals, and batched expired-session cleanup (`CAND-02`, `CAND-16`).
- Per-restaurant concurrency cap on unattached `CHECKING` menu uploads, unattached `PASSED` file cap, fair bounded drain loop in `MenuFileWorker.poll`, and pre-staging validation / immediate orphan deletion on rejected or replayed uploads (`CAND-20`).
- Flyway migration `V22__login_audit_and_menu_upload_guard.sql`.

Out of scope:

- Stateless pre-login CSRF cookies (developer selected 5-minute anonymous session TTL on 2 December 2026).
- IP-based rate limiting (prohibited by TDD §6.1 for shared onboard Wi-Fi).
- Absolute maximum session lifetime for authenticated sessions (`SEC-17`, tracked separately).

## 2. Feature Decisions

The developer selected these options during review on 2 December 2026. Explicit contract approval authorizes implementation.

1. **Portal-isolated `LoginCapacity` (`CAND-15`, amends F-05 & F-09):**
   - Separate concurrency pools for Staff (`requests = 4`, `verifications = 2`, wait `2 s`) and Passenger (`requests = 4`, `verifications = 2`, wait `2 s`) — or a staff-reserved minimum of `2` verification permits — so unauthenticated bursts on the passenger portal can never cause `503` on staff logins.
   - Acquire login verification permits only **after** CSRF validation and credential format validation pass so malformed/unauthenticated bursts cannot exhaust login slots.
2. **Two-phase out-of-transaction Argon2id for `PassengerLogin` (`CAND-15`, amends F-09 §4):**
   - Phase 1 (short DB transaction under per-reference advisory lock): verify guard is not restricted and read the candidate `(passengerId, pinHash, credentialId)` snapshot (or dummy hash if none), then commit and release all locks and HikariCP connections.
   - Phase 2 (no DB transaction, holding passenger `LoginCapacity` permit): run `Argon2PasswordEncoder.matches(pin, hash)`.
   - Phase 3 (short DB transaction under per-reference advisory lock + session lock): re-verify guard restriction and that the credential row/hash did not change (TOCTOU snapshot check, mirroring `StaffLogin`), then either sign in the eligible passenger or record the failure and progressive backoff ([SEC-08](SEC-08-passenger-login-hardening.md)).
3. **Out-of-lock Argon2id, failure revocation, and audit on `POST /api/v1/staff/auth/password` (`CAND-01`, amends F-06 §4):**
   - Run `PasswordService.changePassword` in two phases so Argon2id verification and new-password hashing execute **outside** `StaffSessions.inGlobalLock` while holding a staff `LoginCapacity` permit:
     - Phase 1 (short global lock): verify `TEMPORARY` session, active temporary credential, expiry, format/blocklist checks, and short-circuit `newPassword.equals(temporaryPassword)` (`400 INVALID_REQUEST`) **without** hashing or renewing activity on repeated reuse errors; snapshot `(accountId, credentialId, passwordHash, temporaryExpiresAt)`.
     - Phase 2 (outside global lock, under staff `LoginCapacity`): verify `temporaryPassword` against snapshot `passwordHash`, and if matched, encode `newPassword` with Argon2id.
     - Phase 3 (short global lock): re-verify session and credential snapshot; on invalid `temporaryPassword`, increment a `temporaryPasswordFailures` counter on the session (persisted as a `Long` session attribute in the closed JSON serializer), emit `STAFF_PASSWORD_CHANGE` (`FAILURE`, `INVALID_CREDENTIALS`), and **revoke the temporary session** (returning `401 INVALID_CREDENTIALS` and clearing the cookie) when failures reach `5`. On match, update credential to `PERMANENT`, revoke all sessions, and emit `STAFF_PASSWORD_CHANGE` (`SUCCESS`).
4. **Lock-free anonymous CSRF & `5`-minute unauthenticated TTL (`CAND-02`, `CAND-16`):**
   - On unauthenticated `GET /api/v1/staff/auth/csrf` (no valid `STAFF_SESSION` cookie or anonymous session), do **not** acquire `StaffSessions.inGlobalLock`; execute in a short standalone transaction.
   - Set `maxInactiveInterval = 5 minutes` (`300` seconds) for newly allocated unauthenticated CSRF-only sessions in both `StaffSessions.saveCsrf` and `PassengerSessions.saveCsrf`; restore `30 minutes` (`1800` seconds) upon sign-in (`StaffLogin.complete` / `PassengerSessions.signIn`).
   - Batch expired-session deletion in both `StaffSessions.cleanupExpired` and `PassengerSessions.cleanup` (`DELETE ... WHERE primary_id IN (SELECT primary_id FROM ... WHERE expiry_time <= ? LIMIT 1000)` in a bounded loop) to avoid long locks or WAL spikes.
5. **Menu upload concurrency caps, fair queue drain, and S3 orphan prevention (`CAND-20`, amends D-01-D-02):**
   - Limit concurrent unattached (`menu_id IS NULL`) `CHECKING` uploads to **at most 1 per restaurant**, enforced by both a partial unique index `dining_menu_file_restaurant_check` on `(restaurant_id) WHERE menu_id IS NULL AND status = 'CHECKING'` and an explicit `409 FILE_CHECK_RUNNING` check in `MenuFileService`.
   - Cap unattached `PASSED` files (`menu_id IS NULL AND status = 'PASSED'`) to at most `5` per restaurant (rejecting additional uploads with `409 FILE_LIMIT_REACHED` or dismissing/requiring dismissal of unused staged files).
   - Update `MenuFileWorker.poll()` to drain queued `CHECKING` files in a bounded loop per poll cycle (e.g., up to `10` files per cycle with per-restaurant round-robin / fair ordering) instead of sleeping `2000 ms` after every single file.
   - Check idempotency (`dining_mutation_receipt`) and `FILE_CHECK_RUNNING` / `FILE` format preconditions in Phase 1 (`authorizeUploadForRestaurant` / `authorizeUploadForMenu`) before `stageUpload` writes bytes to S3; if Phase 2 still rejects or replays after staging, immediately queue or delete the newly staged orphan key rather than waiting `60` minutes.

## 3. Interfaces and Data

### Database migration (`V22__login_audit_and_menu_upload_guard.sql`)

- Extend `audit_event`'s `audit_combination` check constraint (incremental `DO $$` pattern) to allow:
  - `action = 'STAFF_PASSWORD_CHANGE'`, `target_type = 'STAFF_ACCOUNT'`, `target_id IS NOT NULL`, `actor_account_id IS NOT NULL`, `outcome = 'FAILURE'`, `reason_code = 'INVALID_CREDENTIALS'`.
- Create partial unique index:
  - `CREATE UNIQUE INDEX dining_menu_file_restaurant_check ON dining_menu_file(restaurant_id) WHERE menu_id IS NULL AND status = 'CHECKING';`

### HTTP error additions

- `POST /api/v1/staff/dining/restaurants/{restaurantId}/menu-files`: may return `409 FILE_CHECK_RUNNING` (a new-menu upload for this restaurant is already checking) or `409 FILE_LIMIT_REACHED` (restaurant already has 5 unattached ready files).

## 4. Failure and Consistency Rules

- Two-phase `PassengerLogin` and `PasswordService` re-verify credential snapshots under lock in Phase 3 so a concurrent credential reset, account disable, or session revocation cannot be overwritten by a stale Phase 2 hash.
- `LoginCapacity` permits are always released in `finally` blocks, including on interrupted or timed-out requests.
- `StaffSessions` and `PassengerSessions` typed JSON converters remain strictly closed (allowing only approved `String` and `Long` attribute names, adding `temporaryPasswordFailures` as `Long` on staff sessions).

## 5. Acceptance Checks

1. **Cross-portal isolation:** Saturating all passenger `LoginCapacity` permits does not block concurrent staff logins (`POST /api/v1/staff/auth/login` still succeeds without `503`).
2. **Out-of-transaction passenger Argon2id:** `PassengerLogin` holds no database transaction or advisory lock during `Argon2PasswordEncoder.matches`, and re-checks the credential snapshot in Phase 3.
3. **Password-change hardening:** `POST /api/v1/staff/auth/password` runs Argon2id outside `StaffSessions.inGlobalLock`, short-circuits `newPassword == temporaryPassword` without a second Argon2 hash, logs `STAFF_PASSWORD_CHANGE` `FAILURE` on wrong `temporaryPassword`, and revokes the temporary session on the 5th consecutive failure.
4. **Anonymous CSRF sessions:** Unauthenticated `GET /api/v1/staff/auth/csrf` does not acquire `StaffSessions.inGlobalLock`; anonymous sessions on both portals expire in `5` minutes; authenticated sessions expand to `30` minutes; cleanup deletes expired rows in batches of `1000`.
5. **Menu upload quotas & drain:** A second concurrent `POST /dining/restaurants/{rid}/menu-files` while one is `CHECKING` returns `409 FILE_CHECK_RUNNING` without staging an S3 object; a 6th unattached `PASSED` file for the same restaurant returns `409 FILE_LIMIT_REACHED`; a replayed `mutationId` stages no orphan S3 object; `MenuFileWorker.poll()` drains multiple queued files across restaurants in one cycle without a 2-second inter-file sleep.
6. `MigrationTests`, `StaffAuthenticationTests`, `PassengerAuthenticationTests`, `DiningMenusTests`, `quality.sh`, and `verify.sh --local` pass.
