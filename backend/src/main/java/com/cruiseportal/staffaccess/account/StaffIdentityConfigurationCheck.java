package com.cruiseportal.staffaccess.account;

import java.security.MessageDigest;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Refuse replacement keys against an existing encrypted dataset. */
@Component
class StaffIdentityConfigurationCheck implements ApplicationRunner {
    private final JdbcTemplate jdbc;
    private final StaffIdentityProtection protection;

    StaffIdentityConfigurationCheck(JdbcTemplate jdbc, StaffIdentityProtection protection) {
        this.jdbc = jdbc;
        this.protection = protection;
    }

    @Override
    public void run(ApplicationArguments arguments) {
        try {
            var rows = jdbc.queryForList("SELECT * FROM staff_identity_version ORDER BY id LIMIT 1");
            if (!rows.isEmpty()) {
                var row = rows.getFirst();
                var identity = protection.decrypt((UUID) row.get("staff_account_id"), (UUID) row.get("id"),
                        (byte[]) row.get("nonce"), (byte[]) row.get("ciphertext"));
                if (!MessageDigest.isEqual(protection.documentDigest(identity), (byte[]) row.get("document_digest"))) {
                    throw new IllegalStateException("Matching key differs");
                }
            }
        } catch (Exception unavailable) {
            throw new IllegalStateException("Staff identity keys do not match the protected dataset. Restore its original keys.");
        }
    }
}
