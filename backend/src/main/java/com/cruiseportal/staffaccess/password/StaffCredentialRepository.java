package com.cruiseportal.staffaccess.password;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC queries for staff credential replacement and account activation (F-06). */
@Repository
class StaffCredentialRepository {
    private final JdbcTemplate jdbc;

    StaffCredentialRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    String findPasswordHash(UUID accountId) {
        return jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=?",
                String.class, accountId);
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
