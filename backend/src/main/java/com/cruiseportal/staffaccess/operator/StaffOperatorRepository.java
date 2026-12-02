package com.cruiseportal.staffaccess.operator;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC operations for the production staff operator CLI (OPS-01). */
@Repository
class StaffOperatorRepository {
    record AccountRow(UUID id, String staffId, String state, long revision, Instant activatedAt) {}

    record IdentitySample(UUID id, UUID accountId, byte[] nonce, byte[] ciphertext, byte[] documentDigest) {}

    private final JdbcTemplate jdbc;

    StaffOperatorRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    void lockGlobalStaff() {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(6006, 1)");
    }

    void lockStaffAccountsExclusive() {
        jdbc.execute("LOCK TABLE staff_account IN EXCLUSIVE MODE");
    }

    Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    Optional<IdentitySample> findFirstIdentitySample() {
        return jdbc.query("""
                SELECT id, staff_account_id, nonce, ciphertext, document_digest
                FROM staff_identity_version ORDER BY id LIMIT 1
                """, (rs, n) -> new IdentitySample(
                rs.getObject("id", UUID.class),
                rs.getObject("staff_account_id", UUID.class),
                rs.getBytes("nonce"),
                rs.getBytes("ciphertext"),
                rs.getBytes("document_digest"))).stream().findFirst();
    }

    int countActiveOrPendingAccountAdministrators() {
        return jdbc.queryForObject("""
                SELECT count(*) FROM staff_account a
                JOIN staff_admin_permission p ON p.staff_account_id = a.id
                WHERE a.state IN ('ACTIVE', 'PENDING_ACTIVATION') AND p.permission = 'staff.accounts.manage'
                """, Integer.class);
    }

    int countActiveAccountAdministrators() {
        return jdbc.queryForObject("""
                SELECT count(*) FROM staff_account a
                JOIN staff_admin_permission p ON p.staff_account_id = a.id
                JOIN staff_credential c ON c.staff_account_id = a.id
                WHERE a.state = 'ACTIVE' AND c.kind = 'PERMANENT' AND p.permission = 'staff.accounts.manage'
                """, Integer.class);
    }

    boolean hasPermanentCredential(UUID accountId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM staff_credential WHERE staff_account_id = ? AND kind = 'PERMANENT'",
                Integer.class, accountId) > 0;
    }

    Optional<AccountRow> lockByStaffId(String staffId) {
        return jdbc.query("""
                SELECT id, staff_id, state, revision, activated_at FROM staff_account WHERE staff_id = ? FOR UPDATE
                """, (rs, n) -> {
            Timestamp activated = rs.getTimestamp("activated_at");
            return new AccountRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("staff_id"),
                    rs.getString("state"),
                    rs.getLong("revision"),
                    activated == null ? null : activated.toInstant());
        }, staffId).stream().findFirst();
    }

    boolean existsDocumentDigest(byte[] digest) {
        return jdbc.queryForObject("SELECT count(*) FROM staff_identity_version WHERE document_digest = ?",
                Integer.class, digest) > 0;
    }

    boolean existsNameBirthDigest(byte[] digest) {
        return jdbc.queryForObject("SELECT count(*) FROM staff_identity_version WHERE name_birth_digest = ?",
                Integer.class, digest) > 0;
    }

    AccountRow insertPendingAccount() {
        return jdbc.queryForObject("""
                INSERT INTO staff_account(state) VALUES ('PENDING_ACTIVATION')
                RETURNING id, staff_id, state, revision, activated_at
                """, (rs, n) -> {
            Timestamp activated = rs.getTimestamp("activated_at");
            return new AccountRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("staff_id"),
                    rs.getString("state"),
                    rs.getLong("revision"),
                    activated == null ? null : activated.toInstant());
        });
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

    int replaceTemporaryCredential(UUID accountId, String passwordHash, Instant expiresAt) {
        return jdbc.update("""
                UPDATE staff_credential SET password_hash = ?, kind = 'TEMPORARY', expires_at = ?
                WHERE staff_account_id = ?
                """, passwordHash, Timestamp.from(expiresAt), accountId);
    }

    boolean hasAdminPermission(UUID accountId, String permission) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM staff_admin_permission WHERE staff_account_id = ? AND permission = ?",
                Integer.class, accountId, permission) > 0;
    }

    boolean insertAdminPermission(UUID accountId, String permission) {
        return jdbc.update("""
                INSERT INTO staff_admin_permission(staff_account_id, permission) VALUES (?, ?)
                ON CONFLICT DO NOTHING
                """, accountId, permission) == 1;
    }

    boolean deleteAdminPermission(UUID accountId, String permission) {
        return jdbc.update(
                "DELETE FROM staff_admin_permission WHERE staff_account_id = ? AND permission = ?",
                accountId, permission) == 1;
    }

    void updateAccountState(UUID accountId, String fromState, String toState, String reason) {
        jdbc.update("UPDATE staff_account SET state = ? WHERE id = ?", toState, accountId);
        jdbc.update("""
                INSERT INTO staff_status_change(staff_account_id, from_state, to_state, reason, changed_by)
                VALUES (?, ?, ?, ?, NULL)
                """, accountId, fromState, toState, reason);
    }

    void incrementRevision(UUID accountId) {
        jdbc.update("UPDATE staff_account SET revision = revision + 1 WHERE id = ?", accountId);
    }

    void revokeAllSessions(UUID accountId) {
        jdbc.update("DELETE FROM spring_session WHERE principal_name = ?", accountId.toString());
    }
}
