# F-06 — Manual staff account management

**Status:** Approved
**Date:** 2026-11-04
**Sources:** [PRD v1.2 §§15–16, 21–22](../PRD_v1.2.md), [TDD v0.17 §§3.5, 5–6, 10](../TDD_v0.17.md),
[Phase 1 plan F-06](../IMPLEMENTATION_PLAN_Phase1.md#f-06--implement-manual-staff-account-management),
[approved F-05 contract](F-05-staff-authentication-audit.md).
**Approval:** The developer approved the complete contract and authorized implementation on 4 November 2026.
Task-completion approval remains separate.
**Amendment:** [UI-01](../IMPLEMENTATION_PLAN_Phase1.md#ui-01--apply-the-bridge-at-dusk-design-to-the-staff-portal) shell and visual-system amendment. The developer approved it and authorized implementation on 5 November 2026.
**Amendment:** [UI-02](../IMPLEMENTATION_PLAN_Phase1.md#ui-02--improve-staff-account-wording-and-presentation) wording and presentation amendment. The developer approved it and authorized implementation on 5 November 2026.

## 1. Scope

Provide manual account creation, protected identity maintenance, account status changes, and temporary-password recovery.
Provide the administrator interface and the mandatory password-change interface needed to complete these workflows.
Preserve the approved Staff ID generator, authentication controls, module boundaries, and central audit interface.

Exclude CSV import, approximate duplicate review, employee return/restoration, scheduled document-expiration warnings, acknowledgments, and identity-document image uploads.
Include the approved passport-expiration warning during account creation.
Do not provide account archiving or archived-account restoration. Retain the existing `ARCHIVED` state and its preservation constraints.
Session listing and individual revocation remain F-07. Shared roles, venue assignments, and permission management remain F-08.

## 2. Feature Decisions

### Approved activation decision

The developer approved this flow on 4 November 2026. See PRD §15.5.

- An administrator creates a `PENDING_ACTIVATION` account with a temporary password.
- The temporary password expires 24 hours after issue.
- Before activation, staff can sign in only to change their password or sign out.
- Setting a permanent password activates the account.
- After expiry, an administrator must issue another temporary password.

### Approved password creation decision

The developer approved these rules on 4 November 2026. See PRD §15.7.

- Apply these rules to newly issued temporary passwords and new permanent passwords.
- Require at least 15 Unicode code points and at most 256 UTF-8 bytes.
- Permit spaces, Unicode characters, paste, and password managers.
- Preserve entered passwords exactly, including leading and trailing spaces. Do not normalize or truncate passwords.
- Do not require character-class mixtures.
- Reject common or compromised passwords using a locally bundled blocklist.
- Require the permanent password to differ from the current temporary password.
- Preserve existing permanent-password login compatibility with F-05.

Reference: [NIST SP 800-63B-4](https://pages.nist.gov/800-63-4/sp800-63b.html).
The blocklist source and update procedure appear in §3.
The developer approved the complete contract on 4 November 2026.

### Approved document decision

The developer approved these rules on 4 November 2026. See PRD §15.2.

- Initially accept `PASSPORT` and `NATIONAL_ID`. Other types require approval.
- Require a passport expiration date. Permit null expiration for national IDs that do not expire.
- Show a creation-time warning for passports that expire within three months or are already expired.
- Permit account creation despite the warning. Expiration does not block activation or automatically disable access.
- Keep scheduled expiration warnings and acknowledgments outside F-06.

The developer approved this warning calculation on 4 November 2026:

- Use the current date in the ship's configured timezone.
- Add three calendar months. If the target month lacks the original day, use its last day.
- Warn when passport expiration is on or before that date, including already-expired passports.
- For example, on 4 November 2026, warn for expiration on or before 4 February 2027.

### Approved duplicate-handling decision

The developer approved these rules on 4 November 2026. See PRD §15.6.

- Block creation for an exact normalized match on document type, issuing country, and document number.
- Check current and previous identity documents, including those of archived accounts.
- Show a possible-duplicate warning for an exact normalized full-name/date-of-birth match. This match alone does not block creation.
- Preserve the PRD's identity-verification and recorded-justification requirements when approving creation for a different person.
- Keep approximate matching, duplicate overrides, and former-employee restoration outside F-06.

The developer approved these comparison rules on 4 November 2026. Preserve entered identity details for display.

| Field | Comparison rule |
|---|---|
| Full name | Ignore letter case and surrounding spaces. Collapse repeated spaces. Preserve accents and punctuation. |
| Date of birth | Require the exact same date. |
| Issuing country | Compare a country code selected from a fixed list. |
| Document type | Require the same type. |
| Document number | Ignore letter case, spaces, and hyphens. Preserve other characters and leading zeros. |

For example, `AB-001 234` and `ab001234` match. These rules do not apply to passwords.
Warning-confirmation fields appear in §3.

### Approved archive scope

The developer approved this scope on 4 November 2026.
F-06 provides no Archive action or archived-account restoration.
Retain the existing `ARCHIVED` database state, Staff IDs, and historical attribution.
Disabling and reviewed reactivation remain in scope.

### Approved disable safeguards

The developer approved these rules on 4 November 2026. See PRD §15.3.

- Reject attempts to disable the acting administrator's own account.
- Prevent disabling the last `ACTIVE` administrator with `staff.accounts.manage` permission.
- Enforce these checks atomically during concurrent requests.
- Preserve the existing requirement to revoke all active sessions when disabling an account.

### Approved reactivation review

The developer approved this flow on 4 November 2026. See PRD §15.3.

- Show the account's current administrative permissions before reactivation.
- Until F-08 introduces venue assignments, show “No venue assignments configured.”
- Require explicit confirmation that the administrator reviewed access.
- Preserve existing permissions. Require the reactivated staff member to sign in again.
- Include venue assignments in the same review when F-08 introduces them.

### Approved fictional account completion

The developer approved this approach on 4 November 2026.

- Give the existing F-05 demo accounts clearly fictional names, birth dates, and identity-document details.
- Preserve their Staff IDs, password hashes, permissions, and audit history.
- Supply a separate command for the developer to run deliberately against the local demo database.
- Do not run this update automatically at application startup or through production migrations.
- Update the explicit demo-data loader so future demo accounts include fictional identity details.
- Keep all fictional data outside production migrations and runtime artifacts.

### Approved administrator bootstrap

The developer approved this approach on 4 November 2026.

- Use the existing designated demo audit-reader account as the initial local account administrator.
- Supply an explicit local setup command to grant that account `staff.accounts.manage` while preserving its existing `audit.read` permission.
- Give that designated account both permissions in future explicit demo loads.
- Do not make `audit.read` imply account management. Do not grant account management to other audit readers automatically.
- Keep the ordinary demo staff account without account-management permission.

### Approved local protection keys

The developer authorized generation of two separate local-development keys during F-06 implementation on 4 November 2026.

- Use one key to encrypt staff identity values and another key to produce matching digests for duplicate checks.
- Store both keys in Git-ignored local secret files. Mount them read-only into the backend container.
- Preserve keys across restarts. Exclude them from logs, source code, container images, and the database.
- Keep local-development keys separate from future deployment keys.
- Do not silently replace missing keys for an existing encrypted dataset. Replacement requires a controlled data update.

This authorization permits local key generation during implementation. No keys were generated during contract review.
Algorithms, key-file configuration, and failure handling appear in §3.

### Approved technical details

- Add `staff.accounts.manage` as a separate PostgreSQL administrative permission. It does not grant `audit.read` or venue access.
- Require this permission for account lists, protected identity reads, identity changes, status changes, and recovery issue.
- Reuse F-05 HTTPS, cookies, CSRF, request IDs, error envelopes, and `Cache-Control: no-store`.
- Store temporary passwords only as Argon2id hashes using the approved parameters. Accept administrator-supplied values over HTTPS.
- Never return a password after submission. Never store credentials in URLs, browser storage, audit events, or logs.
- At temporary login, create a restricted session. Permit only CSRF, session status, logout, and password change.
- Reject temporary credentials at exactly their expiry time. Their restricted sessions cannot outlive that deadline.
- On successful password change, replace the hash and consume the temporary credential atomically. Revoke all sessions and require fresh login.
- Recovery issue replaces any earlier recovery credential and revokes all existing sessions. It does not enable disabled or archived accounts.
- Keep F-05's 30-minute timer unchanged. Do not introduce new qualifying foreground actions before F-07 approval.

### Approved interface flow

The developer approved this screen flow on 4 November 2026.

UI-01 amendment: use the visual system in [DESIGN.md](../../DESIGN.md) in Operate mode. The Clear Wayfinding design no longer applies. Use sentence case for headings and dialog titles.
The audience is an authorized administrator handling individual fictional staff accounts.

- Add a Staff accounts entry after sign-in only when authorized. Keep the existing login identity and Sign out action. UI-01 amendment: put this entry in the sidebar.
- Present a paginated Staff ID/name/status list, a Create account action, and a separate account-detail view.
  UI-02 amendment: the Staff ID links to the account. Remove the separate View details column. Below 640 px, show each account as a card. Edit and History show a breadcrumb, the staff name in the heading, and one route back to the account. Identity forms have Cancel. Mask document numbers until the user shows them. Show an Expired chip for an expired document.
- Group account identity, protected document details, and status/recovery actions. Load identity history only after an explicit request.
- Require explicit confirmation for disabling, reactivation, and recovery issue. Show the target Staff ID and session consequences.
- Provide a separate staff-facing Change password screen for restricted sessions. This screen is not an administrator account-management screen.
- The staff member enters and confirms a new permanent password. Preserve password-manager support and clear credentials after completion or rejection.
- After successful password change, require sign-in with the new password. For initial activation, activate the account at successful password change.
- Provide no Archive or Delete action.
- Include loading, empty, denied, expired-credential, validation, conflict, pending, success, and service-failure states.
- Preserve keyboard focus, field labels, feedback announcements, and responsive reflow. Use locally bundled fonts and the existing accessibility target.

The workflow is approved. No rendered layout verification or accessibility conformance is claimed.

The developer approved these critique corrections on 4 November 2026:

- Put Staff ID and Sign out in the portal header. Use the current administrator task as the page's H1.
  UI-01 amendment: show the Staff ID in the user area at the top right of the page. Put Sign out at the bottom of the sidebar. At narrow widths, Sign out is in the sidebar drawer.
- Keep a meaningful Staff portal heading for staff without account-management access.
- Show linked validation summaries and inline messages. Associate invalid fields with their messages without exposing submitted values.
- Use readable names for the existing countries, document types, and administrative permissions in detail and history views.
- Connect list, create, detail, edit, and history views to browser Back, Forward, and reload through hash routes.
- Put only view names and Staff IDs in these routes. Do not put identity details, credentials, or tokens in URLs.
- Retain identity drafts in component memory across Back/Forward navigation. Do not persist them in browser storage.
- Clear credential fields on navigation and retain the approved mandatory password-change clearing rules.

The developer approved these detail-view polish changes on 4 November 2026:

- Display account states as text-only labelled chips. Keep the text label and do not rely on color alone. The developer removed status icons on 4 November 2026.
- Keep clear space between subsection headings and their actions.
- Use red styling for disabling and its confirmation. Keep reactivation visually separate from destructive actions.
- Omit the dedicated Refresh account control from account details, as approved on 5 November 2026.
- Display administrative permissions as separate, noninteractive chips instead of comma-separated text.

The developer approved modal confirmations for disabling, recovery, and reactivation on 4 November 2026:

- Use native modal dialogs with a visible staff name, Staff ID, action-specific title, and explicit submit label.
- Keep the background inert and keyboard focus inside the dialog. Restore focus to the opening control after idle dismissal.
- Initially focus Cancel for disabling, the password input for recovery, and the review checkbox for reactivation.
- Allow Cancel and Escape before submission. Do not dismiss through the backdrop.
- While a request is pending, disable form controls and dismissal. Keep operation-specific progress visible and prevent duplicate submissions.
- Keep validation and service feedback inside the active dialog. Clear feedback and temporary-password input on dismissal.
- Retain recovery input after an ambiguous failure so the existing mutation identifier can support an explicit identical retry.
- Show current administrative permissions and the venue-assignment review inside the reactivation dialog. Require its acknowledgment before submission.
- Preserve all existing account-state, credential-expiry, authorization, revision, audit, and session-revocation rules.

The developer approved status-specific password dialogs on 5 November 2026:

- For pending accounts, label the action `Replace temporary password` and the dialog `Replace temporary password?`. Explain replacement of a lost or expired onboarding password. Replacement does not activate the account.
- For active accounts, label the action `Reset password` and the dialog `Reset password?`. Explain password replacement, session revocation, and the required permanent-password change.
- Hide the standalone password action for disabled accounts. In `Reactivate account?`, retain the required access review and add an optional, initially unchecked `Also issue a new temporary password` checkbox (UI-02 wording).
- Selecting the checkbox reveals a required temporary-password field. Deselecting it clears the password and related feedback. Dismissal clears all dialog inputs. Preserve an unchanged request after an uncertain failure for an explicit retry.
- Complete reactivation and an optional reset in one transaction. Failure must preserve the disabled state, original credential, revision, audit records, and mutation receipts. A successful combined change increments the revision once, revokes sessions, audits both operations, and returns the new 24-hour expiry.
- Without the optional reset, preserve existing credentials and expiry. Continue to restore pending or active status according to `activated_at`.
- The existing recovery API remains available under its approved permission and state rules. This change removes its standalone disabled-account UI action; the combined status API is the UI path for reactivation with reset.

The developer approved these presentation refinements on 5 November 2026:

- State the permanent-password requirement once in each password dialog. Keep password length and expiry beside the field.
- Remove the optional-reset explanation beneath its checkbox. Use separate sentences in the reactivation description.
- Inset native-select indicators from the right border while retaining native selection behavior and a forced-colors fallback.
- Show the Staff ID alone above identity history. Omit the introductory and immutability sentences.
- Present each version's actor and timestamp as labelled `Changed by` and `Recorded at` fields. Preserve the timestamp value and actor attribution.

## 3. Interfaces and Data

### Persistence

Use a new Flyway migration after V3. Keep Staff & Access ownership, UUIDv7 keys, named constraints, and `NO ACTION` application foreign keys.

| Record | Additions and constraints |
|---|---|
| `staff_account` | Add a monotonically increasing revision for optimistic concurrency. Preserve immutable UUID/Staff ID and existing state constraints. |
| `staff_identity_version` | Account reference, version number, encrypted full name/date of birth/document fields, encryption key version, matching digests, actor, and server timestamp. Unique account/version. Preserve all previous versions. |
| Current identity reference | One current version per managed account. Enforce that the referenced version belongs to that account. Replace the reference and append history in one transaction. |
| `staff_credential` | Add credential kind (`PERMANENT` or `TEMPORARY`) and nullable expiry. Require expiry only for temporary credentials. Preserve existing hashes as permanent. |
| `staff_admin_permission` | Expand the allowed values to include `staff.accounts.manage`. Preserve existing grants. |
| Restricted session | Add a validated primitive session attribute for password-change restriction. Preserve F-05's safe serializer. |
| Mutation receipts | Actor, operation, client request UUID, payload fingerprint, target/result reference, and completion time. Unique actor/request UUID. Store no plaintext identity or credentials. |

Encrypt identity fields with authenticated encryption and a fresh nonce per value. Keep keys outside the database and repository.
Bind ciphertext to its account/version/field. Use separate keyed digests for approved duplicate comparisons.
Do not place personal data in ordinary audit payloads or error messages. Identity-history protection must reject ordinary edits and deletions.
The approved implementation details below specify these requirements.

### Approved implementation details

The developer approved these implementation details with the complete contract on 4 November 2026.

**Configuration and cryptography**

- Use Java's `AES/GCM/NoPadding`, a 256-bit encryption key, random 96-bit nonces, and 128-bit authentication tags.
- Encrypt each identity version as one UTF-8 JSON object. Authenticate the account UUID, version UUID, and format version as additional data.
- Use a separate 256-bit key with `HmacSHA256` for identity matching and mutation fingerprints. Domain-separate each use with an explicit purpose prefix.
- Encode fingerprint inputs as structured arrays, rather than ambiguous concatenated strings.
- Generate both keys from the operating system CSPRNG through Python `secrets.token_bytes` in explicit local setup. Preserve existing files.
- Store Base64-encoded keys under ignored `.local/secrets/`, with owner-only permissions. Mount them read-only at `/run/secrets/`.
- Configure `STAFF_IDENTITY_ENCRYPTION_KEY_FILE` and `STAFF_IDENTITY_MATCHING_KEY_FILE`. Require 32 decoded bytes per key and distinct values.
- Require explicit `STAFF_IDENTITY_ZONE` as a valid IANA timezone for the approved ship-local warning calculation.
- Do not infer this timezone from the browser, host, or an arbitrary voyage. Account management applies across voyages.
- The developer selected `Asia/Kuala_Lumpur` for local development on 4 November 2026.
- Fail startup with a generic configuration error if required key files, timezone, or the bundled blocklist are unavailable or invalid.
- Reject corrupted ciphertext without returning partial identity data. Do not log ciphertext, keys, identity values, or SQL parameters.
- Key rotation is outside F-06. Preserve key-version metadata and refuse automatic key replacement against existing encrypted data.

This choice follows [OWASP cryptographic-storage guidance](https://cheatsheetseries.owasp.org/cheatsheets/Cryptographic_Storage_Cheat_Sheet.html).

**Identity validation and matching**

- Require `fullName` (1–200 Unicode code points after a nonblank check), `dateOfBirth` (ISO date), `documentType`, `issuingCountry`, and `documentNumber` (1–64 code points).
- Require `expirationDate` for `PASSPORT`. Accept a date or null for `NATIONAL_ID`. Reject future birth dates against the configured ship-local date.
- Reject control characters in identity text. Preserve accepted display values. Require the normalized name and document number to remain nonempty.
- Use the ISO 3166-1 alpha-2 country list bundled in the JDK (`Locale.getISOCountries()`). Accept uppercase codes from that list and provide labelled choices in the UI.
- For names, use Unicode case folding, remove surrounding Unicode whitespace, and collapse whitespace runs to one ASCII space.
- For document numbers, use Unicode case folding, remove Unicode whitespace and ASCII hyphens, and preserve all other characters.
- Do not transliterate, remove accents, or strip other punctuation. Persist a normalization-format version with matching digests.
- Bundle SecLists `Passwords/Common-Credentials/xato-net-10-million-passwords-100000.txt` with its license and source metadata.
- Pin the source snapshot by Git commit and file SHA-256 when vendoring. Review updates as source changes. Do not download blocklists at runtime.
- Compare whole passwords exactly against the list. Do not trim or normalize passwords for matching or authentication.
- Treat the list as a bounded set of known weak passwords, not proof that an accepted password never appeared in a breach.

Blocklist source: [SecLists](https://github.com/danielmiessler/SecLists).

**Schema details**

Require listed values unless marked nullable. Use named constraints and `NO ACTION` foreign keys.

| Record | Columns and indexes |
|---|---|
| `staff_account` additions | `revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0)`, nullable `current_identity_id uuid`, nullable `activated_at timestamptz`. Backfill activation time for existing active fixtures from their creation time without fabricating identity data. |
| `staff_identity_version` | `id uuid` primary key with UUIDv7 default, `staff_account_id uuid`, `version bigint CHECK (version > 0)`, `ciphertext bytea`, `nonce bytea` of length 12, `key_version text`, `normalization_version integer`, `document_digest bytea` and `name_birth_digest bytea` of length 32, `changed_by uuid` account reference, `changed_at timestamptz` server default. Unique `(staff_account_id, version)` and `(staff_account_id, id)`. Unique `(key_version, nonce)`. Index both matching digests and `(staff_account_id, id DESC)`. |
| Current identity ownership | Composite `(id, current_identity_id)` foreign key to `(staff_account_id, id)`, deferred until commit. Allow null only for pre-existing incomplete fixtures. New managed accounts must receive a current version in their creation transaction. |
| Credential additions | `kind text NOT NULL DEFAULT 'PERMANENT'` and nullable `expires_at timestamptz`. Check permanent/null-expiry versus temporary/non-null-expiry. |
| Restricted sessions | Persist `credentialMode` as `PERMANENT` or `TEMPORARY`, plus temporary deadline as epoch-millisecond Long. Legacy sessions without the mode must reauthenticate. Preserve primitive-only serialization. |
| `staff_mutation_receipt` | UUIDv7 `id`, `actor_account_id uuid`, `client_request_id uuid`, `operation text`, 32-byte `payload_digest bytea`, `target_staff_id text`, `result_status integer`, `result_revision bigint`, `result_state text`, `result_warnings text[]`, nullable `credential_expires_at timestamptz`, and server `completed_at timestamptz`. Unique `(actor_account_id, client_request_id)`. Store only nonsecret result metadata. Retain receipts throughout Phase 1. |

Protect identity-version rows against updates, deletes, and truncation. Store any required duplicate-approval justification inside the encrypted identity JSON.
Permit identity edits on pending, active, or disabled accounts, but reject them on archived accounts.
When checking a document during replacement, exclude versions of the same account. Reusing one's own unchanged document is not a duplicate account.
Matching another account's current or historical document is a conflict. History remains searchable for duplicate checks after replacement.

**State and credential behavior**

- Permit `PENDING_ACTIVATION → DISABLED` and `ACTIVE → DISABLED` through the administrator status operation.
- Permit reactivation only from `DISABLED`. If `activated_at` is null, return to `PENDING_ACTIVATION`. Otherwise return to `ACTIVE`.
- Preserve permissions during reactivation. Preserve credentials and expiry unless the administrator explicitly selects the optional password reset. Reactivation without reset does not extend temporary expiry or clear login restrictions.
- Reject transitions to or from `ARCHIVED` through F-06 APIs. Treat other unsupported transitions as conflicts.
- Set `activated_at` on the first successful permanent-password change. Never erase it when disabling an account.
- Permit temporary credential issue for pending, active, or disabled accounts. Preserve the account's state and revoke its sessions.
- A disabled account still cannot sign in until reviewed reactivation. Temporary credentials never bypass this requirement.
- An active account with temporary credentials receives only a restricted session until permanent-password change.
- Check current credential kind and deadline on every restricted request. Password-change expiry ends its restricted session.
- Restricted principals cannot use `StaffAccess.currentActor()` or obtain administrative permissions. Handle their allowed authentication routes separately.

**Request validation and confirmation**

Use typed DTOs and validate JSON types for both POST and PUT. Limit F-06 mutation bodies to 8 KiB, preserving F-05 limits.
Creation and identity replacement contain `identity` with the six identity fields above.
Creation also contains `temporaryPassword`. Do not accept client-supplied Staff IDs, account UUIDs, actors, or timestamps.
On a name/birth-date match, return `409 DUPLICATE_REVIEW_REQUIRED` without exposing other accounts' identity values.
An explicit retry must provide `identityVerified: true` and `duplicateJustification` of 1–1,000 nonblank code points.
Use a new client mutation UUID when adding this confirmation, because the request payload changes.
This permits creation for a verified different person. It never overrides a matching document.
The UI shows the nonblocking passport warning before submission. The server also returns `warnings` on creation for the current calculation.
Status requests require `confirmedStaffId` matching the target. Reactivation also requires `accessReviewed: true` and the displayed account revision.
Status requests can include the boolean `resetPassword` during reactivation. When true, require a valid `temporaryPassword`. When absent or false, reject a supplied `temporaryPassword`. Reject a password reset during disabling or any unsupported transition. Apply the combined operation and its mutation receipt atomically.
Recovery requests require `confirmedStaffId`. They return the expiry timestamp and new account revision without any password.
Increment the account revision on identity, credential, or state changes. Extend this rule to access changes when F-08 implements them.
The developer approved unchanged-save handling on 5 November 2026. After authorization, validation, and the revision check, compare all six accepted identity fields with the current version.
When all six values match, return success without a new identity version, account revision, or identity-change audit event. Preserve the mutation receipt for safe retries.
Ignore duplicate-review metadata for this comparison. Preserve exact accepted display values; do not use duplicate-matching normalization to suppress a display change.
Compare only with the current version. Restoring an older version's values creates a new version when those values differ from the current version.
Show `No identity changes to save.` after an unchanged save.

**Error details**

Use the F-05 `{code,message,requestId}` envelope. Validation responses can add `fields`, containing field identifiers only.
Identity validation uses `identity.<fieldName>`. Credential validation uses `temporaryPassword`, `newPassword`, or `confirmPassword` as applicable.
Return only server-approved field identifiers. Keep login error behavior unchanged.
Use `400 INVALID_REQUEST` for invalid data and `403 ACCESS_DENIED` for self-disable or missing administrative permission.
Use `409 LAST_ACCOUNT_ADMINISTRATOR` when a change would remove the last active account administrator.
Other errors use these messages:

| Code | Message |
|---|---|
| `ACCOUNT_NOT_FOUND` | The staff account was not found. |
| `REVISION_CONFLICT` | Someone else changed this account. Reload the page to see the latest details. |
| `DUPLICATE_IDENTITY` | This document matches an existing staff identity. |
| `DUPLICATE_REVIEW_REQUIRED` | Verify that this is a different person and provide a justification. |
| `INVALID_STATE_TRANSITION` | This account status change is not permitted. |
| `REQUEST_ID_REUSED` | This change was already submitted. Reload the account and try again. |
| `PASSWORD_CHANGE_REQUIRED` | Change your temporary password to continue. |
| `LAST_ACCOUNT_ADMINISTRATOR` | Keep at least one active account administrator. |

Authorize before account lookup. Do not disclose matching account identifiers in duplicate errors.

### HTTP interfaces

All paths use `/api/v1/staff`. State-changing requests require CSRF.
Account-management mutations require a client `mutationId` UUID, separate from the server-generated request ID.
Account mutations also require `expectedRevision`, except creation. The target identifier is the immutable Staff ID.

| Method and path | Request / result |
|---|---|
| `GET /accounts` | Exclusive `before` UUID cursor and `limit` 1–100, default 20. Return `{items,nextCursor}` ordered by descending account UUID. Items contain UUID, Staff ID, name, state, revision, and an activation indicator. Include country options and the current ship-local date. Exclude archived accounts by default. |
| `GET /accounts/{staffId}` | Return current identity, state, revision, and current administrative permissions. Never return password hashes or matching digests. |
| `GET /accounts/{staffId}/identity-history` | Paginated protected versions using the same cursor rules. Attribute each change to its actor and time. |
| `POST /accounts` | Identity fields and initial temporary password. Return `201` with Staff ID, state, and revision. |
| `PUT /accounts/{staffId}/identity` | Complete replacement identity and expected revision. Return the new revision. Append an immutable identity version. |
| `POST /accounts/{staffId}/status` | Target state, expected revision, and explicit confirmation. Reactivation also confirms the displayed access review. Optional `resetPassword: true` requires a valid `temporaryPassword` and resets credentials atomically with reactivation. Return updated state/revision and the new expiry when resetting. |
| `POST /accounts/{staffId}/recovery` | Supplied temporary password and expected revision. Return expiry and revision, without credentials. |
| `POST /auth/password` | Restricted session, `temporaryPassword`, `newPassword`, and `confirmPassword`. Return `204` and clear the revoked session cookie. |

Extend login/session responses with `passwordChangeRequired`. Permanent-session status also returns current `administrativePermissions` for navigation visibility.
Return no administrative data to a restricted session. The backend still enforces permissions independently on each protected operation.
Retain existing F-05 errors. Add `404 ACCOUNT_NOT_FOUND`, `409 REVISION_CONFLICT`, `409 DUPLICATE_IDENTITY`,
`409 INVALID_STATE_TRANSITION`, `409 REQUEST_ID_REUSED`, and `403 PASSWORD_CHANGE_REQUIRED`.
Use generic authentication errors for invalid or expired temporary credentials. Validation errors must contain field identifiers without submitted values.
The implementation details above specify document fields, confirmations, and additional errors.

## 4. Failure and Consistency Rules

- Authorize every operation against current account state and permissions before reading or changing protected data.
- Recheck state, credential expiry, and account revision after obtaining locks.
- For this Phase 1 foundation, acquire one exclusive application-wide staff transaction advisory lock before CSRF/session row locks on staff API requests.
- Use the same advisory lock for local staff setup and fixture-completion writes. Acquire account locks afterward in UUID order.
- Preserve F-05 login guard locking after session locks. Never acquire the shared staff lock after a session/account lock.
- This deliberately serializes staff requests, including login hashing. It favors a simple concurrency guarantee for the fictional MVP and limits staff throughput.
- Session and login-guard cleanup must not acquire the shared staff lock after acquiring their own locks. They must not resurrect sessions.
- Serialize duplicate checks with identity creation/replacement. Concurrent matching requests must not create two accounts.
- Commit identity history, state/credential changes, session revocation, mutation receipt, and required audit together. Roll back all changes on failure.
- Store receipts only for successful account-management mutations. Rejected requests can be retried after correction under a new mutation UUID.
- Ensure concurrent login cannot create a surviving session after disabling or recovery. Never recreate a revoked session from a stale request.
- After current authorization, repeat an identical account mutation with its committed result metadata. Reject a reused mutation UUID with different input.
- Use keyed payload fingerprints for sensitive inputs. Do not store credential request bodies in receipts.
- After an ambiguous account-mutation response, retry with the same mutation UUID. Do not generate another temporary password or another Staff ID automatically.
- Password change is session-bound and consumes its temporary credential. It has no mutation receipt or unauthenticated replay endpoint.
- After an ambiguous password-change response, check session status. If the session ended, try the new password explicitly. Do not resubmit automatically.
- Audit account creation, protected identity reads/history reads, identity changes, status changes, recovery issue, and password change.
- Record server-derived actor, action, target Staff ID, timestamp, request ID, and outcome. Record denied administrative access without disclosing protected values.
- Keep identity values in protected version history. Extend central audit validation for the new action combinations without weakening existing checks.
- Add `STAFF_ACCOUNT_CREATE`, `STAFF_ACCOUNT_READ`, `STAFF_IDENTITY_HISTORY_READ`, `STAFF_IDENTITY_CHANGE`, `STAFF_ACCOUNT_STATUS_CHANGE`, `STAFF_RECOVERY_ISSUE`, and `STAFF_PASSWORD_CHANGE` actions.
- Use `STAFF_ACCOUNT` targets with Staff ID, attributed actors, `SUCCESS` with null reason, or authenticated administrative `DENIED` with `ACCESS_DENIED`.
- Identity-history actors and timestamps preserve attribution. Central audit must not contain full identity values, duplicate justification, or credential material.
- Audit account-list reads as `STAFF_ACCOUNT_LIST_READ` with target `STAFF_ACCOUNTS` and null target ID.
- Audit local completion and bootstrap as `STAFF_LOCAL_IDENTITY_COMPLETE` and `STAFF_LOCAL_ADMIN_GRANT`, with null actors, account targets, and successful outcomes only.
- Extend database action-combination checks narrowly for these actions. Protected reads must commit their audit before returning data.
- Return success and cookie changes only after commit. Return `503` if required audit or mutation persistence fails.

## 5. Acceptance Checks

Verify through Docker Compose, real PostgreSQL, and applicable browser tests:

- Authorized creation, immutable/non-reused Staff IDs, required identity fields, and absence of plaintext protected data in storage and logs.
- Identity replacement, protected immutable history, current-version ownership, exact duplicates, and concurrent duplicate submissions.
- Permission denial, passenger isolation, CSRF, unavailable accounts, restricted-session access, and current permission changes.
- Approved status transitions, reactivation confirmation, archive exclusion, and immediate revocation across multiple sessions.
- Self-disable rejection and preservation of the last active account administrator, including concurrent disabling attempts.
- Temporary credential expiry immediately before and at 24 hours, mandatory change, reuse prevention, recovery replacement, and fresh permanent login.
- Required passport expiration, non-expiring national IDs, and nonblocking passport warnings before, on, and after the three-calendar-month boundary.
- Ship-local date boundaries and month-end adjustment in passport-warning calculations.
- Login/recovery/disable races, stale revisions, idempotent retries, and rollback when audit, credential, history, receipt, or session persistence fails.
- Accessible administrator/password-change flows, narrow screens, keyboard operation, pending submissions, conflicts, and ambiguous network responses.
- Existing authentication, migration, module-boundary, API documentation, and security-scan regressions.

Run applicable [local checks](../../README.md#run-checks-locally) sequentially. Record executed results in [the F-06 report](../reviews/F-06.md).
