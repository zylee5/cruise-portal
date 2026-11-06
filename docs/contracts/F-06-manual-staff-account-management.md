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
**Amendment:** [F-06.1](../IMPLEMENTATION_PLAN_Phase1.md#f-061--generate-temporary-passwords-and-make-account-actions-safer) generated temporary passwords and safer account actions. The developer approved it and authorized implementation on 6 November 2026.
**Amendment:** [F-06.2](../IMPLEMENTATION_PLAN_Phase1.md#f-062--show-account-sign-in-status-and-identity-change-history) sign-in status, account record, disable reason, and identity timeline. The developer approved it and authorized implementation on 6 November 2026, with the recommended choice for each decision and "Signed in now" added to Decision 1.

**Amendment:** [F-06.3](../IMPLEMENTATION_PLAN_Phase1.md#f-063--find-staff-accounts) search, status filter, and attention marks. The developer approved it and authorized implementation on 6 November 2026, with the recommended choice for each decision and an `ARCHIVED` status filter added to Decision 3.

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

- Reject attempts to disable the acting administrator's own account. F-06.1 amendment: also reject a temporary-password issue for that account.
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

### Approved F-06.1 decisions: generated temporary passwords and safer actions

These rules replace the earlier rules that let an administrator type a temporary password and that combined reactivation with password reset. Each replaced rule carries an "F-06.1 amendment" note. PRD §§15.5 and 15.7 do not conflict with these rules. They do not say who chooses a temporary password. The rules below add no new product rule that those sections forbid. See "PRD record" below.

**Generation**

- The server generates every temporary password. It uses `SecureRandom` and rejection sampling, with no modulo bias.
- Each password has 20 random characters from this 31-character set: `ABCDEFGHJKMNPQRSTUVWXYZ23456789`. The set has no `I`, `L`, `O`, `0`, or `1`. This gives about 99 bits of entropy.
- The server shows the password in four groups of five characters, separated by hyphens (for example `K7M2P-X9QRT-4WBNC-HD3FZ`). The hyphens are part of the password. The password has 23 characters.
- The generated password meets the PRD §15.7 length rules. The server still applies the length and blocklist checks to it. If a generated value fails, the server generates another value. It never returns a value that fails.
- The server hashes the password with the approved Argon2id parameters. It sets a 24-hour expiry. Expiry and restricted-session rules do not change.
- The API and the interface accept no administrator-supplied temporary password.

**One-time display**

- The creation response and the recovery response contain the password one time, in the field `temporaryPassword`. No other response contains it.
- The server never stores the plaintext password. Mutation receipts, audit events, logs, error messages, URLs, and browser storage never contain it.
- The interface keeps the password only in component memory. It clears the password when the administrator closes the display, leaves the screen, or the session ends.
- The display shows the Staff ID, the password as selectable plain text (not in a form field), the expiry time, a Copy action, and this text: the password is shown one time. Keep clear space between the password and the actions. The developer approved this presentation on 6 November 2026.
- Copy uses the browser clipboard. After a copy, the interface announces `Copied` in a live region. If the browser blocks copy, the interface tells the administrator to select the text manually.
- The interface does not tell the administrator that the password was delivered to the staff member. Delivery is outside F-06.1.

**Retry after an ambiguous failure**

- An identical retry with the same `mutationId` returns the committed result without the password. A receipt cannot hold a secret.
- The interface then says: `This change was saved, but the password cannot be shown again. Issue a new temporary password.`
- For a created account, the administrator uses `Replace temporary password`. For an active account, the administrator uses `Reset password`.
- The interface never generates a second password automatically.

**Own account**

- An administrator cannot disable or reset their own account. Both operations return `403 ACCESS_DENIED` and a denied audit event. This extends the earlier self-disable rule.
- The check applies before the state check. It applies to the status API and the recovery API.
- The interface hides these two actions on the administrator's own account. It shows this text instead: `You cannot disable or reset your own account.`
- An administrator who needs a password reset must ask a different administrator. If no other administrator exists, the developer uses the local reset command below. The last-administrator safeguard does not change.

**Separate reactivation and password issue**

- Reactivation restores the account state and revokes sessions. It does not change credentials or expiry.
- The status API rejects `resetPassword` and `temporaryPassword` in every status request with `400 INVALID_REQUEST`.
- The reactivation dialog has no password option. The earlier checkbox `Also issue a new temporary password` is removed.
- After reactivation, a reactivated pending account with an expired credential needs `Replace temporary password`. A reactivated active account can use `Reset password`.
- The recovery API still permits issue for disabled accounts. The interface still hides the standalone password action for disabled accounts. The administrator reactivates first, then issues a password.

**Local administrator password reset**

An administrator cannot reset their own password through the interface. F-06.1 adds an explicit local command for the developer, as with the F-06 bootstrap.

- Command: `bash tests/local/reset-staff-password.sh STAFF_ID`. The `staff-loader` image runs it against the local Compose database. It never runs at startup or through production migrations.
- It uses the same password generator and the same 24-hour temporary-credential rules as the interface. It accepts no password input.
- It prints the generated password once, to the developer's terminal. It stores, logs, and audits no password.
- It applies to an existing `PENDING_ACTIVATION`, `ACTIVE`, or `DISABLED` account. It rejects an unknown or `ARCHIVED` account. It preserves the account state.
- It replaces the credential, revokes all sessions for the account, and increments the account revision. All of these changes commit together.
- It takes the shared staff advisory lock before any account lock, as in the F-06 local setup commands.
- It writes one audit event, `STAFF_LOCAL_PASSWORD_RESET`, with a null actor, the `STAFF_ACCOUNT` target, and a `SUCCESS` outcome. This needs a narrow extension of the database action-combination checks in a new Flyway migration. No other schema change is needed.
- The README documents the command.

**PRD record**

After approval, add a short record to PRD §15.3 (own-account disable and reset) and PRD §15.7 (server-generated temporary passwords, shown one time). Use the same "approved on" format as the other F-06 records. Do not change other PRD text.

**Decisions**

The developer made these decisions on 6 November 2026. The developer approved the complete amendment on 6 November 2026.

1. Generation format: 20 characters, 31-character set, hyphen groups. Accepted.
2. A retry after an ambiguous failure returns no password (Option A). Accepted. A receipt never holds a secret.
3. `403 ACCESS_DENIED` for own-account disable and reset, with both actions hidden. Accepted.
4. F-06.1 adds the local reset command above. Accepted.
5. The PRD receives the short record above. Accepted.

### Approved F-06.2 decisions: sign-in status, account record, and identity timeline

**Status: approved on 6 November 2026.** Sources: the [F-06.2 plan entry](../IMPLEMENTATION_PLAN_Phase1.md#f-062--show-account-sign-in-status-and-identity-change-history) and PRD 15.3, 15.8, 21.3.
PRD 15.3, 15.8, and 21 do not define the items below. They add no rule that the PRD forbids. Each item marked **Decision** was a product choice for the developer. The developer made the choices listed at the end of this section.

**Sign-in status (Decision 1)**

The account detail shows one sign-in status. The server derives it when the detail is read. It uses the account state and the credential already stored. It uses no session data. Session lists and revocation stay in F-07.

| Condition | `signInStatus` | Label |
|---|---|---|
| State is `DISABLED` | `BLOCKED` | Cannot sign in. The account is disabled. |
| Credential is temporary and not expired | `PASSWORD_CHANGE_REQUIRED` | Can sign in only to change the password. |
| Credential is temporary and expired | `TEMPORARY_PASSWORD_EXPIRED` | Cannot sign in. The temporary password expired. |
| State is `ACTIVE` and credential is permanent | `CAN_SIGN_IN` | Can sign in. |

- Test the order above. A disabled account is always `BLOCKED`.
- An account in any other state, or without a credential, is also `BLOCKED`. For an `ARCHIVED` account the label reads `Cannot sign in. The account is archived.` (developer decision, 6 November 2026). F-06 still provides no archive action.
- A temporary password is expired at its exact expiry time, as in the F-06 credential rules.
- The detail also returns `temporaryPasswordExpiresAt` for every account with a temporary credential. The interface shows "Temporary password expires …" or "Temporary password expired …" with that time. This covers pending accounts as the plan requires. It also covers an active account after a password reset. For other accounts the value is null.
- The interface shows the label as text. It does not use color alone.
- **Signed in now** (developer addition, 6 November 2026): the detail also returns `signedInNow`, a boolean. It is true when the account has at least one stored staff session that has not reached its expiry time. A restricted password-change session counts. The interface shows `Signed in now` or `Not signed in now` as text beside the sign-in status.
  - The server reads the `spring_session` rows of the account. It returns the boolean only. It returns no session identifier, count, address, or time. Session lists and revocation stay in F-07.
  - The read does not change any session, including its inactivity timer. It uses the database clock. A session is expired at exactly its expiry time.
  - A disabled account has no sessions, so the value is false.

**Created by, created at, and last sign-in (Decision 2)**

- Created at is `staff_account.created_at`.
- Created by is the Staff ID of the actor in the successful `STAFF_ACCOUNT_CREATE` audit event for that account. If no such event exists (for example an account that F-05 loaded before F-06), the detail returns null. The interface shows `Not recorded`.
- Last sign-in is the time of the newest `STAFF_LOGIN` audit event with outcome `SUCCESS` for that Staff ID. A sign-in with a temporary password counts. If none exists, the detail returns null. The interface shows `Never signed in`.
- Staff & Access reads these events through the audit module API. It adds one query method to `AuditTrail`: the newest event for a given action, target ID, and outcome. It does not read the `audit_event` table directly. The read needs `staff.accounts.manage` only. It does not need `audit.read` and does not give the administrator that permission.
- A new index on `audit_event(action, target_id, id DESC)` in V6 supports the query. No column is added to `staff_account` and the sign-in path writes no new data.
- Option B (not recommended): add `created_by` and `last_signed_in_at` columns. This writes to the account on every sign-in and cannot backfill creators.

**Disable reason and last status change (Decision 3)**

- Disabling requires `reason`. The reason is 1–500 Unicode code points after a nonblank check. Reject control characters. Preserve the entered text. Reactivation takes no reason. The status API rejects `reason` in a reactivation request with `400 INVALID_REQUEST`.
- Add the table `staff_status_change`, owned by Staff & Access (see Persistence below). The server writes one row for each successful disable or reactivation, in the same transaction as the state change, the revision increment, the session revocation, and the mutation receipt.
- The detail returns `lastStatusChange` with `fromState`, `toState`, `reason` (null for reactivation), `changedBy` (Staff ID), and `changedAt`. It returns null if no row exists. The interface shows `No status change recorded`. No row is created for earlier changes.
- The reason is stored as plain text. Only holders of `staff.accounts.manage` can read it, through the account detail. The server never puts it in audit events, mutation receipts, logs, error messages, or URLs. The disabled staff member never sees it. The dialog tells the administrator: Do not enter personal or medical details.
- Option B: encrypt the reason with the identity key, as for the duplicate justification. This protects the text more but adds key and nonce handling for a short operational note.
- The own-account check (`403 ACCESS_DENIED`) still comes before reason validation. A request that fails the check never reveals reason rules.
- The mutation fingerprint includes `reason`. A retry with the same `mutationId` and the same reason returns the committed result. A different reason with the same `mutationId` returns `409 REQUEST_ID_REUSED`.

**Identity timeline (Decision 4)**

- Each history item gains `changes`, a list of `{field, before, after}` for each of the six identity fields whose value differs from the previous version. Compare exact accepted values, as for the unchanged-save rule. Keep the field order of the identity form.
- Version 1 lists all six fields with `before` set to null. In later versions, a field appears only when its value differs. A change between a date and null for `expirationDate` counts as a change.
- The existing `identity` snapshot stays in each item. The interface shows the timeline from `changes` and no longer shows a full snapshot for each version.
- The server computes `changes` while it reads a page. It reads one extra older version for the last item of the page. Pages, cursors, limits, and the audit event `STAFF_IDENTITY_HISTORY_READ` do not change.
- The interface shows the newest change first. Each entry shows `Changed by`, `Recorded at`, and a list of changed fields with the old and new value. Version 1 reads `Account created`. The interface masks old and new document numbers until the user shows them, as in UI-02. It keeps the `Verification justification` line where one exists.
- Option B: show only the field names that changed, without values. This reduces exposure but hides what changed.

**Persistence and interfaces**

- Add Flyway migration `V6__staff_status_change_and_audit_lookup.sql`.
- `staff_status_change`: `id uuid` UUIDv7 primary key, `staff_account_id uuid NOT NULL` (`NO ACTION` foreign key), `from_state text NOT NULL`, `to_state text NOT NULL`, `reason text`, `changed_by uuid NOT NULL` (`NO ACTION` foreign key), `changed_at timestamptz NOT NULL DEFAULT clock_timestamp()`. Use named constraints.
  - Allow only `ACTIVE→DISABLED` and `PENDING_ACTIVATION→DISABLED` with a reason of 1–500 code points, and `DISABLED→ACTIVE` and `DISABLED→PENDING_ACTIVATION` with a null reason.
  - Index `(staff_account_id, id DESC)`.
  - Reject update, delete, and truncate with a trigger, as for identity history.
- `GET /accounts/{staffId}` adds `signInStatus`, `signedInNow`, `temporaryPasswordExpiresAt`, `createdAt`, `createdBy`, `lastSignInAt`, and `lastStatusChange`. It still returns no password hash, digest, or session data.
- `POST /accounts/{staffId}/status` adds `reason` for `DISABLED`. Invalid or missing reason returns `400 INVALID_REQUEST` with `fields: ["reason"]`.
- `GET /accounts/{staffId}/identity-history` adds `changes` to each item.
- The audit schema does not change. The existing `STAFF_ACCOUNT_STATUS_CHANGE` action covers disabling and reactivation.
- The audit reads for the detail do not add a second audit event. `STAFF_ACCOUNT_READ` already records the detail read.
- Add the new table and route fields to the API documentation checks.

**Interface**

- Detail view: add a group `Sign-in and activity` with sign-in status, temporary-password time, created by and at, last sign-in, and last status change with its reason. Keep `Account controls` as it is. Use the one date format from UI-02 and do not label times as ship time.
- Disable dialog: add a required `Reason` field with a live character count (500 maximum), linked validation, and the personal-data text above. Initial focus stays on Cancel. Dismissal clears the reason. A pending request disables the field.
- Reactivation and password dialogs do not change.

**Decisions for the developer**

1. Sign-in status: derived labels in the table above, plus the `signedInNow` indicator. Approved.
2. Created by and last sign-in: read from audit events. Approved.
3. Disable reason: plain text with permission-limited access, 500 code points, single line, no reason for reactivation. Approved.
4. Timeline: changed fields with old and new values. Approved.

### F-06.3 decisions: find staff accounts

**Status: approved on 6 November 2026.** Sources: the [F-06.3 plan entry](../IMPLEMENTATION_PLAN_Phase1.md#f-063--find-staff-accounts), PRD 15.2, 15.3, 15.4, 15.9, and the F-06.2 sign-in status rules.
PRD 15 does not define search, filters, or attention marks. The items below add no rule that the PRD forbids. Each item marked **Decision** is a product or technical choice for the developer. The developer chose the recommended option for each decision, and added the archived filter to Decision 3. The rest of this section applies these choices.

**Boundaries**

- The attention marks are on-demand. They show in the list, with no separate view. They send no notification, runs no schedule, and stores no acknowledgment. PRD 15.9 scheduled warnings and acknowledgments stay outside F-06.
- Document expiration still never blocks activation and never disables access.
- No schema change and no migration. No new stored personal data.
- The list never returns document numbers, dates of birth, or document expiration dates.

**Search (Decision 1)**

- `q` is one search text of 1–100 Unicode code points after trimming surrounding whitespace. Reject blank text and control characters.
- An account matches when the normalized `q` is contained in the normalized full name, or in the Staff ID.
- Normalize the name and `q` as for duplicate matching: Unicode case folding, surrounding whitespace removed, and whitespace runs collapsed to one space. Preserve accents and punctuation. `jose` does not match `José`.
- Compare the Staff ID without regard to letter case. Use no other Staff ID normalization.
- A request with `q` and `state` or `attention` returns only accounts that match all of them.

**Search mechanism (Decision 2)**

- The server reads the current identity of each candidate account, decrypts it, and filters in memory. It scans in descending account UUID order and stops after `limit + 1` matches. Pages and the `before` cursor do not change.
- This stores no new personal data. The cost grows with the number of accounts. One ship's crew is small enough for Phase 1.

**Status filter (Decision 3)**

- `state` is one of `PENDING_ACTIVATION`, `ACTIVE`, `DISABLED`, or `ARCHIVED`. If absent, the three live states are included and archived accounts are excluded, as now (PRD 15.4).
- `state=ARCHIVED` returns only archived accounts. The developer approved this explicit filter on 6 November 2026 for future use. It is not an ordinary active list. F-06 still has no archive action, so the result is usually empty until a later task adds one.
- An archived account has no attention reasons. `state=ARCHIVED` with `attention: true` returns an empty page.
- Any other `state` value returns `400 INVALID_REQUEST` with `fields: ["state"]`.

**Attention marks (Decision 4)**

**Wording change, 6 November 2026:** the developer approved the name "attention marks" in place of "Attention view". The interface has no control that lists only these accounts. The server field `attention` stays for a later control. The plan result and PRD 15.9 use the new wording.

`attention: true` returns accounts with at least one attention reason. Each reason has a code:

| Code | Condition |
|---|---|
| `TEMPORARY_PASSWORD_EXPIRED` | State is `PENDING_ACTIVATION` or `ACTIVE`, the credential is temporary, and it is expired at the database clock time. This is the F-06.2 sign-in status `TEMPORARY_PASSWORD_EXPIRED`. |
| `DOCUMENT_EXPIRED` | State is `PENDING_ACTIVATION` or `ACTIVE`. The current document expiration date is before the ship-local date. |
| `DOCUMENT_EXPIRING` | State is `PENDING_ACTIVATION` or `ACTIVE`. The current document expiration date is on or after the ship-local date and on or before the ship-local date plus three calendar months. |

- Calculate the three-calendar-month date as for the creation warning: use the last day of the target month if the original day does not exist. One rule then applies to both warnings.
- A document with a null expiration date (a non-expiring national ID) never has a document reason.
- A disabled account has none of these reasons. It cannot sign in, and reactivation has its own review. The account detail still shows the document expiration.
- Each list item gains `attention`, a list of reason codes. It is empty when none applies. This applies to every list request, so the interface can show the reasons beside each account.
- **Review correction 3, 6 November 2026:** each list item also gains `lastSignInAt`. It is the time of the latest `STAFF_LOGIN` audit event with outcome `SUCCESS` for the account (permanent or temporary password), or `null` when the account never signed in. A failed or restricted attempt does not count. The list reads this value for the returned items only (at most `limit` items), with the same lookup as the account detail, and adds no audit event. The list item has no `createdAt` and no sign-in status. The list response still holds no document number, date of birth, or expiration date.

**Transport (Decision 5)**

- Add `POST /api/v1/staff/accounts/search` for filtered lists. The body is `{q?, state?, attention?, before?, limit?}`. `GET /accounts` stays as it is and takes no filter.
- Reason: a name in a query string can appear in server, proxy, and load-balancer access logs. The contract keeps identity details out of URLs.
- The request needs CSRF, as for every `POST`. It needs no `mutationId` and creates no receipt, because it changes nothing. Authorization, `Cache-Control: no-store`, the 8 KiB body limit, and the error envelope are as for F-06.
- The response has the same shape as `GET /accounts`.
- Audit each request as `STAFF_ACCOUNT_LIST_READ`, target `STAFF_ACCOUNTS`, null target ID. The audit event never contains `q`, a filter, or a result. The audit schema does not change.

**Errors**

- Authorize before validation. Return `403 ACCESS_DENIED` and a denied audit event to a user without `staff.accounts.manage`, as now.
- Invalid `q`, `state`, `attention`, `before`, or `limit` returns `400 INVALID_REQUEST` with `fields` set to the field names. The response never contains the submitted value.
- An empty result is `200` with `items: []` and `nextCursor: null`.

**Interface**

- Above the list, add a form with a text field labelled `Search by name or Staff ID`, a `Status` select (`All statuses`, `Pending activation`, `Active`, `Disabled`, `Archived`). Add a `Search` button and a `Clear` button. The form spans the full width of the list.
- **Review correction, 6 November 2026:** the developer removed the `Attention` toggle from the form. The server keeps the `attention` request field. The list keeps the reason chips. No interface control sets `attention` now.
- The search runs when the administrator submits the form. It does not run on each key press. This sends one request, and one audit event, for each search.
- The select applies on submit with the search text. Do not put `q` in the hash route. Keep the filter values in component memory, so Back from an account restores them. Do not store them in browser storage.
- **Review correction 3, 6 November 2026 (replaces the layout rules above for the reasons, the columns, and the search form):**
  - The search form is one row that spans the width of the list: the text field takes the free width, then the `Status` select, `Search`, and `Clear`. The row wraps below 900 px and stacks below 640 px.
  - The table has four columns: `Staff ID`, `Name`, `Last sign-in`, `Status`. The `Status` column is left-aligned and wide enough for `Pending activation`. `Last sign-in` shows the date and time in the UI-02 format, or `Never signed in`.
  - An account with attention reasons shows a red triangle alert icon after the name. The icon is decorative (`aria-hidden`). It has the role `img` and can take keyboard focus. Its accessible name is `Needs attention: ` followed by the reasons. It also has a tooltip that shows each reason on its own line on hover and on keyboard focus. The tooltip never holds the only copy of the reasons: the accessible name has them too.
  - Below 640 px, the card shows the Staff ID and the state chip, the name, the reasons as red text lines with the triangle, and a `Last sign-in: …` line. The cards show the reasons as text because touch devices have no hover.
  - **Review correction 5, 6 November 2026 (replaces the caption rule above):** the search form, the result message, and the table share one card with the UI-01 radius and shadow. The form and the message form a toolbar at the top of the card. A hairline divider separates the toolbar from the table. There is no gap between two cards. The result message (live region, `role="status"`) sits under the form row inside the toolbar. It has no height and no margin when it is empty. When a search has no match, the card shows the toolbar and the message only. Below 640 px, the form stacks inside the same card and the rows stay as cards.
  - **Review correction 6, 6 November 2026:** the `Clear` button shows only when the field holds text, the `Status` select has a value, or a search is active. It has no disabled resting state. It is enabled while it shows, except during a request. After `Clear`, focus moves to the search field, because the button leaves the row.
  - **Review correction 7, 6 November 2026:** the toolbar has two layouts, set by the width of the card, not of the window. When the card is narrower than 700 px, the field has the first row, and `Status`, `Search`, and `Clear` share the second row. Otherwise all four sit on one row. This stops the buttons from wrapping alone with a gap above them.
  - **Review correction 8, 6 November 2026 (busy states cause no layout shift):**
    - A list request (search, `Clear`, `Load more accounts`, `Refresh accounts`) does not show the page-level `Loading staff records…` line and does not hide the list. The toolbar message shows `Searching…`, `Loading accounts…`, `Loading more…`, or `Refreshing…`. It shows only if the request takes more than 250 ms, and then for at least 400 ms. The old rows stay and show at reduced opacity, with `aria-busy` on the table. `Search`, `Clear`, and `Create account` stay enabled. A second request cannot start while one runs. The page-level line remains for the first load and for opening an account, an edit form, or the history.
    - `Load more history` keeps the history list on screen. The button shows `Loading more…`. After the load, a hidden live region says how many entries loaded, and focus moves to the first new entry.
    - The form shows no `Saving…` status box. The button label, the disabled fieldset, and `aria-busy` show the busy state. A hidden live region says `Saving…`. Error and success messages stay as they are.
    - A button that changes its label while busy (`Create account`, `Save identity`, `Load more accounts`, `Load more history`) keeps the width of the longer label, so nothing beside it moves.
  - **Review correction 9, 6 November 2026 (page changes cause no glitch):**
    - Opening an account, `Edit identity`, `View identity history`, or `Create account`, and going back or forward, show the right heading from the first frame. The interface takes the name from the row or the page that the administrator just used, so the heading does not change while the data loads. Until the data arrives, the page shows grey placeholder blocks in the shape of the content, and a hidden live region says `Loading staff records…`.
    - These actions fetch only the data that is missing. They fetch the account again each time, so an edit never starts from stale data. They fetch the list only when the administrator returns to it, or when the page opens directly on an address and no country list or ship date is known yet. `Create account` makes no request when the country list and ship date are known.
    - Returning to the list, and the first load, draw the toolbar and the card at once. The list shows placeholder rows when it has no rows yet. The empty message `No staff accounts to display. Create an account to begin.` shows only when no list request is running. If it has rows, they stay at reduced opacity and the toolbar message follows the rules above. `Create account`, `Search`, and `Clear` do not turn faded during the load.
    - After a save (`Create account`, `Save identity`, `Disable`, `Reactivate`, `Issue recovery password`), the interface fetches the account while the form or dialog stays on screen with its busy state. It then changes to the account page once, with the success message. A failed fetch shows the error on the form.
    - On a page load, while the session check runs, the page draws no sign-in page at all: not the form, and not its frame (the brand panel, the illustration, and the card). It shows a blank page in the page background, with a hidden live region that says `Checking your session…`. If the check fails or takes more than 8 seconds, the sign-in page shows with the existing message. A signed-in administrator never sees the sign-in page flash.
- Show these states: loading, empty (`No staff accounts match.`), validation error linked to the field, denied, and service failure. Announce the result in a live region (for example `Showing 3 accounts` and `No staff accounts match`). Move no focus on a successful search.
- A cleared form returns to the unfiltered list. `Load more` keeps the active filters.
- Keep the layout from UI-01 and UI-02, including cards below 640 px. Add no dashboard content.

**PRD record (Decision 6)**

Add a short record to PRD 15.9 that states the on-demand attention marks and their three-calendar-month window. Use the "approved on" format of the other records. Do not change other PRD text.

**Decisions for the developer**

1. Matching: substring of the normalized name or the Staff ID, accents kept. Approved.
2. Mechanism: decrypt and filter on the server, with no new stored data. Approved.
3. Status filter: the three live states, plus an explicit `ARCHIVED` filter for future use. Approved. Archived accounts stay out of the default list.
4. Attention: expired temporary password, and a document that is expired or expires within three calendar months, for pending and active accounts. Approved.
5. Transport: `POST /accounts/search`, with the name kept out of URLs. Approved.
6. PRD 15.9 receives the short record above. Approved.

### Approved technical details

- Add `staff.accounts.manage` as a separate PostgreSQL administrative permission. It does not grant `audit.read` or venue access.
- Require this permission for account lists, protected identity reads, identity changes, status changes, and recovery issue.
- Reuse F-05 HTTPS, cookies, CSRF, request IDs, error envelopes, and `Cache-Control: no-store`.
- Store temporary passwords only as Argon2id hashes using the approved parameters. ~~Accept administrator-supplied values over HTTPS.~~ F-06.1 amendment: the server generates the password. Reject any client-supplied temporary password.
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
- Initially focus Cancel for disabling, the password input for recovery, and the review checkbox for reactivation. F-06.1 amendment: focus Cancel for recovery, because the dialog has no password input.
- Allow Cancel and Escape before submission. Do not dismiss through the backdrop.
- While a request is pending, disable form controls and dismissal. Keep operation-specific progress visible and prevent duplicate submissions.
- Keep validation and service feedback inside the active dialog. Clear feedback and temporary-password input on dismissal.
- Retain the recovery request after an ambiguous failure so the existing mutation identifier can support an explicit identical retry. F-06.1 amendment: the retry cannot show the password. See the F-06.1 decisions.
- Show current administrative permissions and the venue-assignment review inside the reactivation dialog. Require its acknowledgment before submission.
- Preserve all existing account-state, credential-expiry, authorization, revision, audit, and session-revocation rules.

The developer approved status-specific password dialogs on 5 November 2026:

- For pending accounts, label the action `Replace temporary password` and the dialog `Replace temporary password?`. Explain replacement of a lost or expired onboarding password. Replacement does not activate the account.
- For active accounts, label the action `Reset password` and the dialog `Reset password?`. Explain password replacement, session revocation, and the required permanent-password change.
- Hide the standalone password action for disabled accounts. In `Reactivate account?`, retain the required access review. ~~Add an optional, initially unchecked `Also issue a new temporary password` checkbox (UI-02 wording).~~ F-06.1 amendment: the dialog has no password option.
- ~~Selecting the checkbox reveals a required temporary-password field. Deselecting it clears the password and related feedback. Dismissal clears all dialog inputs. Preserve an unchanged request after an uncertain failure for an explicit retry.~~ F-06.1 amendment: removed with the checkbox. Dismissal clears all dialog inputs.
- ~~Complete reactivation and an optional reset in one transaction.~~ F-06.1 amendment: reactivation is one operation and password issue is another. Reactivation preserves existing credentials and expiry. Continue to restore pending or active status according to `activated_at`.
- The existing recovery API remains available under its approved permission and state rules. ~~This change removes its standalone disabled-account UI action; the combined status API is the UI path for reactivation with reset.~~ F-06.1 amendment: the standalone disabled-account UI action stays hidden. Reactivate first, then issue a password.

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
- Permit temporary credential issue for pending, active, or disabled accounts. Preserve the account's state and revoke its sessions. F-06.1 amendment: reject issue for the acting administrator's own account.
- A disabled account still cannot sign in until reviewed reactivation. Temporary credentials never bypass this requirement.
- An active account with temporary credentials receives only a restricted session until permanent-password change.
- Check current credential kind and deadline on every restricted request. Password-change expiry ends its restricted session.
- Restricted principals cannot use `StaffAccess.currentActor()` or obtain administrative permissions. Handle their allowed authentication routes separately.

**Request validation and confirmation**

Use typed DTOs and validate JSON types for both POST and PUT. Limit F-06 mutation bodies to 8 KiB, preserving F-05 limits.
Creation and identity replacement contain `identity` with the six identity fields above.
~~Creation also contains `temporaryPassword`.~~ F-06.1 amendment: creation contains no password. The `201` response returns the generated `temporaryPassword` one time. Do not accept client-supplied Staff IDs, account UUIDs, actors, or timestamps.
On a name/birth-date match, return `409 DUPLICATE_REVIEW_REQUIRED` without exposing other accounts' identity values.
An explicit retry must provide `identityVerified: true` and `duplicateJustification` of 1–1,000 nonblank code points.
Use a new client mutation UUID when adding this confirmation, because the request payload changes.
This permits creation for a verified different person. It never overrides a matching document.
The UI shows the nonblocking passport warning before submission. The server also returns `warnings` on creation for the current calculation.
Status requests require `confirmedStaffId` matching the target. Reactivation also requires `accessReviewed: true` and the displayed account revision.
~~Status requests can include the boolean `resetPassword` during reactivation. When true, require a valid `temporaryPassword`. When absent or false, reject a supplied `temporaryPassword`. Reject a password reset during disabling or any unsupported transition. Apply the combined operation and its mutation receipt atomically.~~ F-06.1 amendment: reject `resetPassword` and `temporaryPassword` in every status request with `400 INVALID_REQUEST`.
Recovery requests require `confirmedStaffId` and contain no password. ~~They return the expiry timestamp and new account revision without any password.~~ F-06.1 amendment: they return the generated `temporaryPassword` one time, with the expiry timestamp and new account revision. Reject a recovery request for the acting administrator's own account with `403 ACCESS_DENIED`.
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
| `POST /accounts` | Identity fields. F-06.1 amendment: no password in the request. Return `201` with Staff ID, state, revision, and the generated `temporaryPassword` one time. |
| `PUT /accounts/{staffId}/identity` | Complete replacement identity and expected revision. Return the new revision. Append an immutable identity version. |
| `POST /accounts/{staffId}/status` | Target state, expected revision, and explicit confirmation. Reactivation also confirms the displayed access review. F-06.1 amendment: no password fields. Return updated state and revision. |
| `POST /accounts/{staffId}/recovery` | Confirmed Staff ID and expected revision. F-06.1 amendment: return the generated `temporaryPassword` one time, with expiry and revision. Reject the acting administrator's own account. |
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
- After an ambiguous account-mutation response, retry with the same mutation UUID. Do not generate another temporary password or another Staff ID automatically. F-06.1 amendment: the retry returns the committed result without the password. The administrator issues a new temporary password explicitly.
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

**F-06.3 checks:**

- Search: a match on the full name, on part of the name, and on the Staff ID. Letter case, surrounding spaces, and repeated spaces do not matter. An accent does not match its plain letter. A search with no match returns an empty page.
- Search text that is blank, has more than 100 code points, or has a control character returns `400 INVALID_REQUEST` with `fields: ["q"]`. The body never repeats the value.
- Status filter: each of the four states returns only its accounts. An unknown value returns `400` with `fields: ["state"]`. Archived accounts appear only for `state=ARCHIVED`, never in the default list, and have no attention reasons.
- Attention: an expired temporary password for a pending account and for an active account after a reset. No match for an unexpired temporary password, a permanent credential, or a disabled account. The boundary one second before and exactly at the expiry time.
- Attention: a document that expired yesterday, one that expires on the ship-local date, one on the last day of the window, and one the day after. A month-end window (for example, 30 November plus three months). A national ID with a null expiration date. A disabled account with an expired document.
- A request with `q`, `state`, and `attention` returns only accounts that match all of them.
- Pagination: matches span more than one page. `nextCursor` and `before` give every match once, in descending UUID order, with no page that holds a skipped match. A filtered page that has exactly `limit` matches has `nextCursor: null`.
- Every list item has `attention`. A user without `staff.accounts.manage`, a restricted session, and a request without CSRF are rejected. Authorization comes before validation.
- Audit: each search adds one `STAFF_ACCOUNT_LIST_READ` event. No event, receipt, log, error body, or URL contains `q`, a name, or an expiration date. A denied search adds a denied event.
- The list response contains no document number, date of birth, or expiration date. The search changes no account, session, or revision.
- Last sign-in: a permanent-password sign-in and a temporary-password sign-in each set `lastSignInAt` on the list item. A failed attempt, a restricted attempt, and a never-used account give `null`. The list adds no audit event. The list item has no `createdAt` and no sign-in status.
- Interface: submit-only search, `Clear`, filters kept after Back (the interface has no `Attention` toggle), `Load more` with filters, the alert icon with accessible name and tooltip (text lines on cards), the four columns, `Never signed in`, the caption, the empty state, the live-region announcement, keyboard operation, and cards below 640 px.
- API documentation checks include `POST /accounts/search`. Existing F-05, F-06, F-06.1, and F-06.2 regression checks pass. Test changes are limited to the list view and the new route.

**F-06.2 checks:**

- Sign-in status: each row of the status table, including a disabled account with an expired temporary password, one second before expiry, and exactly at expiry.
- Signed in now: true with an unexpired session (permanent or restricted), false with none, false after disabling, false for an expired session, and false at exactly the expiry time. The response has no session data. The read does not change session expiry.
- Pending accounts show the temporary-password expiry or expired time. Active accounts with a reset password show it. Accounts with a permanent credential show none.
- Created by and at: a created account shows the creating administrator and time. An account without a creation event shows `Not recorded`.
- Last sign-in: a successful permanent and a successful temporary sign-in each update it. Failed and restricted attempts do not. An account that never signed in shows `Never signed in`.
- An administrator without `audit.read` can see these values. They gain no other audit access. A user without `staff.accounts.manage` gets `403 ACCESS_DENIED`.
- Disable reason: missing, blank, over 500 code points, and control-character reasons return `400 INVALID_REQUEST` with `fields: ["reason"]`. A reason on reactivation returns `400`. Own-account disable still returns `403` first.
- Last status change: disable and reactivation each add one `staff_status_change` row in the same transaction. A failure in the state change, revision, session revocation, receipt, or audit rolls back the row. A status row cannot be updated, deleted, or truncated.
- The reason appears in no audit event, mutation receipt, log, error body, or URL. An identical retry returns the committed result. A retry with a different reason returns `409 REQUEST_ID_REUSED`.
- Identity timeline: a first version, a single-field change, a multi-field change, a restoration of older values, a null-to-date and date-to-null expiration change, and a page boundary where the older version is on the next page. Unchanged saves add no entry.
- The timeline masks document numbers until the user shows them, keeps the verification justification, and leaves history pagination and audit events unchanged.
- Existing F-05, F-06, and F-06.1 regression checks pass. Test changes are limited to the disable dialog, the new detail group, and the timeline.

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

**F-06.1 checks:**

- Generated passwords: length, character set, uniqueness across many calls, blocklist and length validation, Argon2id hash only in storage, 24-hour expiry, and no client-supplied password accepted on create, status, or recovery.
- One-time display: the password appears in the `201` creation response and the recovery response only. It does not appear in receipts, audit events, logs, error bodies, URLs, browser storage, or an identical retry.
- Copy action: success announcement, blocked-clipboard fallback, and clearing on close, navigation, and sign-out.
- Own-account rules: disable and recovery return `403 ACCESS_DENIED` with a denied audit event. The interface hides both actions on the administrator's own account. Another administrator can still reset that account.
- Separate reactivation: the status API rejects `resetPassword` and `temporaryPassword`. Reactivation leaves the credential and expiry unchanged. Password issue after reactivation works for pending and active accounts.
- Retry after an ambiguous failure returns the committed result without a password, and the interface offers a new issue.
- Local reset command: success for each allowed state, rejection of unknown and archived accounts, session revocation, revision increment, one null-actor audit event, no password in the database, audit, or logs, and no startup or migration execution.
- Existing F-05 and F-06 regression checks pass. Test changes are limited to the removed password input, the removed checkbox, the one-time display, and the own-account rules.

Run applicable [local checks](../../README.md#run-checks-locally) sequentially. Record executed results in [the F-06 report](../reviews/F-06.md).
