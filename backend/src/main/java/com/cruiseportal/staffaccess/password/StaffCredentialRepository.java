package com.cruiseportal.staffaccess.password;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC queries for staff credential replacement and account activation (F-06, SEC-09). */
@Repository
class StaffCredentialRepository {
    record TemporaryCredential(UUID credentialId, UUID accountId, String passwordHash, Instant expiresAt) {}

    private final JdbcTemplate jdbc;

    StaffCredentialRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<TemporaryCredential> findTemporaryCredential(UUID accountId) {
        return jdbc.query("""
                SELECT id, staff_account_id, password_hash, expires_at
                FROM staff_credential
                WHERE staff_account_id = ? AND kind = 'TEMPORARY' AND expires_at > clock_timestamp()
                """, (rs, n) -> {
                    Timestamp expires = rs.getTimestamp("expires_at");
                    return new TemporaryCredential(
                            rs.getObject("id", UUID.class),
                            rs.getObject("staff_account_id", UUID.class),
                            rs.getString("password_hash"),
                            expires == null ? null : expires.toInstant());
                }, accountId).stream().findFirst();
    }

    void updatePermanentPassword(UUID accountId, String passwordHash) {
        jdbc.update("UPDATE staff_credential SET password_hash=?,kind='PERMANENT',expires_at=NULL WHERE staff_account_id=?",
                passwordHash, accountId);
    }

    void activateAccount(UUID accountId) {
        jdbc.update("UPDATE staff_account SET state='ACTIVE',activated_at=coalesce(activated_at,clock_timestamp()),"
                + "revision=revision+1 WHERE id=?", accountId);
    }
}
