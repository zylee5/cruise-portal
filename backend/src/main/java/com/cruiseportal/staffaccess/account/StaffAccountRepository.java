package com.cruiseportal.staffaccess.account;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Repository;

/** JDBC queries for staff accounts, encrypted identity versions, status history, and account mutation receipts. */
@Repository
class StaffAccountRepository {
    record AccountRow(UUID id, String staffId, String state, long revision, Instant activatedAt,
            UUID currentIdentityId, Instant createdAt) {}

    record IdentityVersionRow(UUID id, UUID accountId, long version, byte[] nonce, byte[] ciphertext,
            String changedByStaffId, Instant changedAt) {}

    record CredentialStatusRow(String kind, Instant expiresAt, boolean expired) {}

    record StatusChangeRow(String fromState, String toState, String reason, String changedBy, Instant changedAt) {}

    record VenueAssignmentRow(String venueType, UUID venueId, UUID roleId, String roleName) {}

    record AccountReceiptRow(byte[] payloadDigest, String targetStaffId, int resultStatus, long resultRevision,
            String resultState, List<String> resultWarnings, Instant credentialExpiresAt) {}

    record AccountCandidateRow(UUID id, String staffId, String state, long revision, boolean activated,
            boolean temporaryExpired, UUID versionId, byte[] nonce, byte[] ciphertext) {}

    private final JdbcTemplate jdbc;

    StaffAccountRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<AccountRow> lockByStaffId(String staffId) {
        return jdbc.query("""
                SELECT id, staff_id, state, revision, activated_at, current_identity_id, created_at
                FROM staff_account WHERE staff_id = ? FOR UPDATE
                """, (rs, n) -> mapAccount(rs), staffId).stream().findFirst();
    }

    Optional<UUID> findCurrentIdentityId(UUID accountId) {
        var rows = jdbc.query("SELECT current_identity_id FROM staff_account WHERE id = ?",
                (rs, n) -> rs.getObject(1, UUID.class), accountId);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.getFirst());
    }

    Optional<IdentityVersionRow> findIdentityVersion(UUID versionId) {
        if (versionId == null) {
            return Optional.empty();
        }
        return jdbc.query("""
                SELECT id, staff_account_id, version, nonce, ciphertext, changed_at
                FROM staff_identity_version WHERE id = ?
                """, (rs, n) -> new IdentityVersionRow(
                rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3),
                rs.getBytes(4), rs.getBytes(5), null, rs.getTimestamp(6).toInstant()), versionId)
                .stream().findFirst();
    }

    List<IdentityVersionRow> listIdentityVersions(UUID accountId, UUID before, int limitPlusOne) {
        return jdbc.query("""
                SELECT v.id, v.staff_account_id, v.version, v.nonce, v.ciphertext,
                       a.staff_id AS changed_by_staff_id, v.changed_at
                FROM staff_identity_version v
                JOIN staff_account a ON a.id = v.changed_by
                WHERE v.staff_account_id = ? AND (?::uuid IS NULL OR v.id < ?::uuid)
                ORDER BY v.id DESC LIMIT ?
                """, (rs, n) -> new IdentityVersionRow(
                rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getLong(3),
                rs.getBytes(4), rs.getBytes(5), rs.getString(6), rs.getTimestamp(7).toInstant()),
                accountId, before, before, limitPlusOne);
    }

    <T> List<T> scanAccountCandidates(String state, UUID before, int limit,
            Function<AccountCandidateRow, Optional<T>> matcher) {
        var matches = new ArrayList<T>();
        jdbc.query("""
                SELECT a.id, a.staff_id, a.state, a.revision, a.activated_at IS NOT NULL AS activated,
                       coalesce(c.kind = 'TEMPORARY' AND c.expires_at <= clock_timestamp(), false) AS temporary_expired,
                       v.id AS version_id, v.nonce, v.ciphertext
                FROM staff_account a
                LEFT JOIN staff_credential c ON c.staff_account_id = a.id
                LEFT JOIN staff_identity_version v ON v.id = a.current_identity_id
                WHERE (?::text IS NULL AND a.state <> 'ARCHIVED' OR a.state = ?::text)
                  AND (?::uuid IS NULL OR a.id < ?::uuid)
                ORDER BY a.id DESC
                """, (ResultSetExtractor<Void>) rs -> {
            while (matches.size() <= limit && rs.next()) {
                var candidate = new AccountCandidateRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("staff_id"),
                        rs.getString("state"),
                        rs.getLong("revision"),
                        rs.getBoolean("activated"),
                        rs.getBoolean("temporary_expired"),
                        rs.getObject("version_id", UUID.class),
                        rs.getBytes("nonce"),
                        rs.getBytes("ciphertext"));
                matcher.apply(candidate).ifPresent(matches::add);
            }
            return null;
        }, state, state, before, before);
        return matches;
    }

    AccountRow insertPendingAccount() {
        return jdbc.queryForObject("""
                INSERT INTO staff_account(state) VALUES ('PENDING_ACTIVATION')
                RETURNING id, staff_id, state, revision, activated_at, current_identity_id, created_at
                """, (rs, n) -> mapAccount(rs));
    }

    UUID nextVersionId() {
        return jdbc.queryForObject("SELECT uuidv7()", UUID.class);
    }

    void insertIdentityVersion(UUID versionId, UUID accountId, byte[] ciphertext, byte[] nonce,
            byte[] documentDigest, byte[] nameBirthDigest, UUID changedByAccountId) {
        jdbc.update("""
                INSERT INTO staff_identity_version(id, staff_account_id, version, ciphertext, nonce, key_version,
                    normalization_version, document_digest, name_birth_digest, changed_by)
                SELECT ?, ?, coalesce(max(version), 0) + 1, ?, ?, 'v1', 1, ?, ?, ?
                FROM staff_identity_version WHERE staff_account_id = ?
                """, versionId, accountId, ciphertext, nonce, documentDigest, nameBirthDigest,
                changedByAccountId, accountId);
        jdbc.update("UPDATE staff_account SET current_identity_id = ? WHERE id = ?", versionId, accountId);
    }

    void insertTemporaryCredential(UUID accountId, String passwordHash, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO staff_credential(staff_account_id, password_hash, kind, expires_at)
                VALUES (?, ?, 'TEMPORARY', ?)
                """, accountId, passwordHash, Timestamp.from(expiresAt));
    }

    void updateTemporaryCredential(UUID accountId, String passwordHash, Instant expiresAt) {
        jdbc.update("""
                UPDATE staff_credential SET password_hash = ?, kind = 'TEMPORARY', expires_at = ?
                WHERE staff_account_id = ?
                """, passwordHash, Timestamp.from(expiresAt), accountId);
    }

    void updateAccountState(UUID accountId, String fromState, String toState, String reason, UUID changedBy) {
        jdbc.update("UPDATE staff_account SET state = ? WHERE id = ?", toState, accountId);
        jdbc.update("""
                INSERT INTO staff_status_change(staff_account_id, from_state, to_state, reason, changed_by)
                VALUES (?, ?, ?, ?, ?)
                """, accountId, fromState, toState, reason, changedBy);
    }

    void incrementRevision(UUID accountId) {
        jdbc.update("UPDATE staff_account SET revision = revision + 1 WHERE id = ?", accountId);
    }

    Optional<AccountReceiptRow> findReceipt(UUID actorAccountId, UUID mutationId) {
        return jdbc.query("""
                SELECT payload_digest, target_staff_id, result_status, result_revision, result_state,
                       result_warnings, credential_expires_at
                FROM staff_mutation_receipt
                WHERE actor_account_id = ? AND client_request_id = ?
                """, (rs, n) -> mapReceipt(rs), actorAccountId, mutationId).stream().findFirst();
    }

    AccountReceiptRow insertAndReadReceipt(UUID actorAccountId, UUID mutationId, String operation, byte[] digest,
            String targetStaffId, int resultStatus, long resultRevision, String resultState, List<String> warnings,
            Instant credentialExpiresAt) {
        jdbc.update("""
                INSERT INTO staff_mutation_receipt(actor_account_id, client_request_id, operation, payload_digest,
                    target_staff_id, result_status, result_revision, result_state, result_warnings, credential_expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, actorAccountId, mutationId, operation, digest, targetStaffId, resultStatus, resultRevision,
                resultState, warnings.toArray(String[]::new),
                credentialExpiresAt == null ? null : Timestamp.from(credentialExpiresAt));
        return findReceipt(actorAccountId, mutationId).orElseThrow();
    }

    boolean existsDocumentDigest(byte[] digest, UUID excludedAccountId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM staff_identity_version
                WHERE document_digest = ? AND (?::uuid IS NULL OR staff_account_id <> ?::uuid)
                """, Integer.class, digest, excludedAccountId, excludedAccountId) > 0;
    }

    boolean existsNameBirthDigest(byte[] digest, UUID excludedAccountId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM staff_identity_version
                WHERE name_birth_digest = ? AND (?::uuid IS NULL OR staff_account_id <> ?::uuid)
                """, Integer.class, digest, excludedAccountId, excludedAccountId) > 0;
    }

    int countActiveAccountAdministrators() {
        return jdbc.queryForObject("""
                SELECT count(*) FROM staff_account a
                JOIN staff_admin_permission p ON p.staff_account_id = a.id
                JOIN staff_credential c ON c.staff_account_id = a.id
                WHERE a.state = 'ACTIVE' AND c.kind = 'PERMANENT' AND p.permission = 'staff.accounts.manage'
                """, Integer.class);
    }

    List<VenueAssignmentRow> findVenueAssignments(UUID accountId) {
        return jdbc.query("""
                SELECT a.venue_type, coalesce(a.restaurant_id, a.activity_venue_id), r.id, r.name
                FROM staff_venue_assignment a JOIN staff_role r ON r.id = a.role_id
                WHERE a.staff_account_id = ?
                ORDER BY a.venue_type, coalesce(a.restaurant_id, a.activity_venue_id)
                """, (rs, n) -> new VenueAssignmentRow(rs.getString(1), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4)), accountId);
    }

    Optional<CredentialStatusRow> findCredentialStatus(UUID accountId) {
        return jdbc.query("""
                SELECT kind, expires_at, expires_at <= clock_timestamp() AS expired
                FROM staff_credential WHERE staff_account_id = ?
                """, (rs, n) -> new CredentialStatusRow(
                rs.getString("kind"),
                rs.getTimestamp("expires_at") == null ? null : rs.getTimestamp("expires_at").toInstant(),
                rs.getBoolean("expired")), accountId).stream().findFirst();
    }

    Optional<StatusChangeRow> findLatestStatusChange(UUID accountId) {
        return jdbc.query("""
                SELECT s.from_state, s.to_state, s.reason, a.staff_id AS changed_by, s.changed_at
                FROM staff_status_change s
                LEFT JOIN staff_account a ON a.id = s.changed_by
                WHERE s.staff_account_id = ? ORDER BY s.id DESC LIMIT 1
                """, (rs, n) -> new StatusChangeRow(
                rs.getString("from_state"), rs.getString("to_state"), rs.getString("reason"),
                rs.getString("changed_by"), rs.getTimestamp("changed_at").toInstant()), accountId)
                .stream().findFirst();
    }

    private static AccountRow mapAccount(java.sql.ResultSet rs) throws SQLException {
        Timestamp activated = rs.getTimestamp("activated_at");
        return new AccountRow(
                rs.getObject("id", UUID.class),
                rs.getString("staff_id"),
                rs.getString("state"),
                rs.getLong("revision"),
                activated == null ? null : activated.toInstant(),
                rs.getObject("current_identity_id", UUID.class),
                rs.getTimestamp("created_at").toInstant());
    }

    private static AccountReceiptRow mapReceipt(java.sql.ResultSet rs) throws SQLException {
        var array = rs.getArray("result_warnings");
        List<String> warnings = array == null ? List.of() : List.of((String[]) array.getArray());
        Timestamp expiresAt = rs.getTimestamp("credential_expires_at");
        return new AccountReceiptRow(
                rs.getBytes("payload_digest"),
                rs.getString("target_staff_id"),
                rs.getInt("result_status"),
                rs.getLong("result_revision"),
                rs.getString("result_state"),
                warnings,
                expiresAt == null ? null : expiresAt.toInstant());
    }
}
