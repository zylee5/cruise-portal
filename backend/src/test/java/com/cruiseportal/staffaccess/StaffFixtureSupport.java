package com.cruiseportal.staffaccess;

import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.IdentityInput;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.ProtectedIdentity;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import tools.jackson.databind.ObjectMapper;

/** Local/disposable fixture support; excluded from application runtime artifacts. */
public final class StaffFixtureSupport {
    private StaffFixtureSupport() {}

    public static void complete(Connection connection, UUID accountId, String staffId, String label, boolean grantAdmin) {
        completeNamed(connection, accountId, staffId, "Fictional " + label, grantAdmin);
    }

    public static void completeNamed(Connection connection, UUID accountId, String staffId, String name, boolean grantAdmin) {
        completeIdentity(connection, accountId, staffId, name, "1990-01-01", "FICTIONAL-" + accountId, grantAdmin);
    }

    /** Inserts one encrypted identity version and sets it as the account's current identity. */
    static void appendIdentity(JdbcTemplate jdbc, StaffIdentityProtection protection, UUID accountId,
            ProtectedIdentity identity, UUID changedByAccountId) {
        UUID version = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        var encrypted = protection.encrypt(accountId, version, identity);
        jdbc.update("""
                INSERT INTO staff_identity_version(id, staff_account_id, version, ciphertext, nonce, key_version,
                    normalization_version, document_digest, name_birth_digest, changed_by)
                SELECT ?, ?, coalesce(max(version), 0) + 1, ?, ?, 'v1', 1, ?, ?, ?
                FROM staff_identity_version WHERE staff_account_id = ?
                """, version, accountId, encrypted.ciphertext(), encrypted.nonce(),
                protection.documentDigest(identity), protection.nameDigest(identity), changedByAccountId, accountId);
        jdbc.update("UPDATE staff_account SET current_identity_id = ? WHERE id = ?", version, accountId);
    }

    /** Adds the first encrypted identity with the given details, and optionally the administrator permissions. */
    public static void completeIdentity(Connection connection, UUID accountId, String staffId, String name, String dateOfBirth,
            String documentNumber, boolean grantAdmin) {
        var mapper = new ObjectMapper();
        var protection = new StaffIdentityProtection(mapper, System.getenv("STAFF_IDENTITY_ENCRYPTION_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_MATCHING_KEY_FILE"), System.getenv("STAFF_IDENTITY_ZONE"));
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        var account = jdbc.queryForMap("SELECT * FROM staff_account WHERE id=? FOR UPDATE", accountId);
        if (account.get("current_identity_id") == null) {
            var identity = protection.validateIdentity(new IdentityInput(
                    name, dateOfBirth, "PASSPORT", "MY", documentNumber, "2030-12-31", true));
            appendIdentity(jdbc, protection, accountId, identity, accountId);
            jdbc.update("UPDATE staff_account SET revision=revision+1 WHERE id=?", accountId);
            audit(jdbc, "STAFF_LOCAL_IDENTITY_COMPLETE", staffId);
        }
        if (grantAdmin) {
            for (String permission : List.of("staff.accounts.manage", "staff.roles.manage",
                    "staff.assignments.manage", "dining.restaurants.manage")) {
                if (jdbc.update("INSERT INTO staff_admin_permission(staff_account_id,permission) VALUES (?,?) "
                        + "ON CONFLICT DO NOTHING", accountId, permission) == 1) {
                    jdbc.update("UPDATE staff_account SET revision=revision+1 WHERE id=?", accountId);
                    audit(jdbc, "STAFF_LOCAL_ADMIN_GRANT", staffId);
                }
            }
        }
    }

    /** Applies the staff password creation rules (PRD 15.7): length and the bundled blocklist. */
    public static void checkPassword(String password) {
        new StaffIdentityProtection(new ObjectMapper(), System.getenv("STAFF_IDENTITY_ENCRYPTION_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_MATCHING_KEY_FILE"), System.getenv("STAFF_IDENTITY_ZONE")).password(password);
    }

    /** Replaces the credential of an existing account with a generated temporary password. Returns the one-time password. */
    public static String resetPassword(Connection connection, String staffId) {
        var protection = new StaffIdentityProtection(new ObjectMapper(), System.getenv("STAFF_IDENTITY_ENCRYPTION_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_MATCHING_KEY_FILE"), System.getenv("STAFF_IDENTITY_ZONE"));
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        var rows = jdbc.queryForList("SELECT id,state FROM staff_account WHERE staff_id=? FOR UPDATE", staffId);
        if (rows.isEmpty() || rows.getFirst().get("state").equals("ARCHIVED")) {
            throw new IllegalArgumentException("Account unavailable");
        }
        UUID accountId = (UUID) rows.getFirst().get("id");
        String password = protection.generateTemporaryPassword();
        var expiry = java.sql.Timestamp.from(jdbc.queryForObject("SELECT clock_timestamp()", java.sql.Timestamp.class)
                .toInstant().plusSeconds(86400));
        if (jdbc.update("UPDATE staff_credential SET password_hash=?,kind='TEMPORARY',expires_at=? WHERE staff_account_id=?",
                new Argon2PasswordEncoder(16, 32, 1, 65536, 3).encode(password), expiry, accountId) != 1) {
            throw new IllegalArgumentException("Account unavailable");
        }
        jdbc.update("DELETE FROM spring_session WHERE principal_name=?", accountId.toString());
        jdbc.update("UPDATE staff_account SET revision=revision+1 WHERE id=?", accountId);
        audit(jdbc, "STAFF_LOCAL_PASSWORD_RESET", staffId);
        return password;
    }

    private static void audit(JdbcTemplate jdbc, String action, String staffId) {
        jdbc.update("INSERT INTO audit_event(occurred_at,action,target_type,target_id,outcome,request_id) "
                + "VALUES (clock_timestamp(),?,'STAFF_ACCOUNT',?,'SUCCESS',?)", action, staffId, UUID.randomUUID());
    }
}
