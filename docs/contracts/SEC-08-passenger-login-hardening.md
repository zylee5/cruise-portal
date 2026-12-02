# SEC-08 — Passenger login lockout backoff and group-bound PIN lookup

**Status:** Approved
**Date:** 2026-12-02
**Sources:** [TDD v0.17 §§6.1, 6.3](../TDD_v0.17.md), [F-09 contract](F-09-passenger-login.md), [D-03-D-05 contract](D-03-D-05-dining-entry.md).
**Approval:** Approved by the developer in chat on 2 December 2026. Task-completion approval remains separate.

## 1. Scope

SEC-08 eliminates the passenger booking-reference and group-size enumeration oracle, replaces quadratic online brute-force scaling with uniform progressive backoff, and binds passenger PIN lookup digests to each booking group.

Delivered:

- Uniform per-reference passenger login failure limit (`10` failures per rolling `15`-minute window) independent of booking-group size, for both known and unknown booking references.
- Progressive restriction backoff (`5 min -> 15 min -> 60 min`) on consecutive restrictions within a `24`-hour quiet-reset window.
- Flyway migration `V21__passenger_login_backoff.sql` adding backoff tracking columns to `passenger_login_guard`.
- Domain-separated, group-bound HMAC-SHA-256 PIN lookup (`HMAC-SHA256(key, "passenger-pin:" + bookingGroupId + ":" + pin)`) in `PassengerPinLookup`, `PassengerLogin`, and test/demo fixture loaders.
- Corresponding amendments to [F-09 Decisions 2 and 3](F-09-passenger-login.md#decision-2--within-group-collision-handling-and-lookup) and [TDD §6.1](../TDD_v0.17.md).

Out of scope:

- Changing the 6-digit PIN format or adding a third login field to the passenger sign-in form.
- Splitting cruise-card HMAC onto a separate secret key file (developer elected to retain `PASSENGER_PIN_LOOKUP_KEY_FILE` with explicit `"passenger-pin:"` vs. `"cruise-card:"` domain separation for Phase 1; key separation remains deferred to Phase 2).
- Passenger Argon2id out-of-transaction refactoring and `LoginCapacity` isolation (covered in [SEC-09](SEC-09-lock-and-quota-hardening.md)).

## 2. Feature Decisions

The developer selected these options during review on 2 December 2026. Explicit contract approval authorizes implementation.

1. **Uniform failure limit with progressive backoff (amends F-09 Decision 3 and TDD §6.1):**
   - Enforce a fixed failure limit of `10` failed attempts in a rolling `15`-minute window per canonical booking reference, regardless of whether the booking reference exists or how many active credentials belong to the group.
   - Do not query or scale limits by `passenger_credential` count.
   - When the `10`th failure in the rolling `15`-minute window triggers a restriction:
     - If `last_restricted_at` is `NULL` or at least `24` hours before `now`, set `restriction_count = 1`; otherwise increment `restriction_count` (capped at `3` for duration lookup).
     - Set `restricted_until = now + duration` and `last_restricted_at = now`, where duration is:
       - Tier 1 (`restriction_count = 1`): `5` minutes (`300` seconds).
       - Tier 2 (`restriction_count = 2`): `15` minutes (`900` seconds).
       - Tier 3+ (`restriction_count >= 3`): `60` minutes (`3600` seconds).
     - Clear older failures at restriction trigger? No — retain the rolling `15`-minute failure records and existing F-09 rules:
       - A restricted attempt does not extend `restricted_until`, does not increment `restriction_count`, and does not verify the PIN.
       - A successful login does **not** clear `passenger_login_failure` or reset `restriction_count`.
       - A guard row is eligible for scheduled cleanup only when `restricted_until <= now`, no failures remain in the `15`-minute window, and `last_restricted_at` is `NULL` or older than `24` hours (so cleanup cannot reset active backoff tiers early).
2. **Group-bound, domain-separated `pin_lookup` (amends F-09 Decision 2):**
   - Change `PassengerPinLookup.lookup` to require `UUID bookingGroupId` and `String pin`, computing `HMAC-SHA256(key, "passenger-pin:" + bookingGroupId + ":" + pin)` as 64 lowercase hex characters.
   - Keep `PassengerPinLookup.cardHash(String credential)` using the same `PASSENGER_PIN_LOOKUP_KEY_FILE` key with its `"cruise-card:"` prefix (`HMAC-SHA256(key, "cruise-card:" + credential)`).
   - Update all fixture and demo seeders (`DemoSeeder`, `PassengerFixtureLoader`, `DevPanel`) to pass `bookingGroupId` when computing `pin_lookup`. Local and demo databases reset via `load-demo-data.sh` / `reset-demo.sh` (Phase 1 uses fictional resettable data only).

## 3. Interfaces and Data

### Database migration (`V21__passenger_login_backoff.sql`)

- Alter `passenger_login_guard`:
  - `ADD COLUMN restriction_count integer NOT NULL DEFAULT 0 CONSTRAINT passenger_login_guard_restriction_count_nonneg CHECK (restriction_count >= 0)`
  - `ADD COLUMN last_restricted_at timestamptz`
- No schema change to `passenger_credential` (`pin_lookup` stays 64-character lowercase hex with `UNIQUE (booking_group_id, pin_lookup)`).

### Internal Java interface (`PassengerPinLookup`)

- Replace `String lookup(String pin)` with `String lookup(UUID bookingGroupId, String pin)`.
- When `groupId == null` on login for an unknown booking reference, skip the `passenger_credential` query and run the dummy Argon2id check directly (preserving constant-work behavior without computing a lookup for a null group).

## 4. Failure and Consistency Rules

- Guard reads, failure inserts, and backoff tier updates remain serialized per canonical booking reference under `pg_advisory_xact_lock(hashtextextended(reference, 0))`.
- HTTP responses for unknown booking references, single-passenger groups, and multi-passenger groups are identical in status (`401 INVALID_CREDENTIALS` for attempts 1–9; `429 LOGIN_RESTRICTED` with `Retry-After` on attempt 10 and while restricted) and error shape.
- Scheduled cleanup (`PassengerLogin.cleanup`) preserves guard rows with `last_restricted_at > now - interval '24 hours'` so backoff state survives until the 24-hour quiet window elapses.

## 5. Acceptance Checks

1. **No group-size oracle:** Unknown booking references, 1-member groups, and 3-member groups all return `401` on failures 1–9 and `429 LOGIN_RESTRICTED` with `Retry-After: 300` on failure 10.
2. **Progressive backoff:** After the first 5-minute restriction expires, hitting the failure threshold again applies a 15-minute restriction (`Retry-After: 900`), and a third time within 24 hours applies a 60-minute restriction (`Retry-After: 3600`); attempts while restricted do not extend the timer or escalate the tier; a successful login does not clear failures or backoff state.
3. **Quiet-period reset:** When `last_restricted_at` is older than 24 hours (and no window failures remain), cleanup can remove the guard and the next restriction starts again at 5 minutes.
4. **Group-bound `pin_lookup`:** Two passengers in different booking groups assigned the exact same 6-digit PIN produce different `pin_lookup` values in `passenger_credential`; two passengers in the same group with the same PIN still violate `passenger_credential_group_lookup_unique`; cruise-card lookup via `cardHash` continues to work unchanged.
5. `MigrationTests`, `PassengerAuthenticationTests`, `DemoSeeder` tests, `quality.sh`, and `verify.sh --local` pass.
