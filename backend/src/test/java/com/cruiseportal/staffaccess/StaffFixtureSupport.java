package com.cruiseportal.staffaccess;

import com.cruiseportal.staffaccess.api.StaffActor;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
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
    /** Adds the first encrypted identity with the given details, and optionally the administrator permissions. */
    public static void completeIdentity(Connection connection, UUID accountId, String staffId, String name, String dateOfBirth,
            String documentNumber, boolean grantAdmin) {
        var mapper = new ObjectMapper();
        var protection = new StaffIdentityProtection(mapper, System.getenv("STAFF_IDENTITY_ENCRYPTION_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_MATCHING_KEY_FILE"), System.getenv("STAFF_IDENTITY_ZONE"));
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        var accounts = new StaffAccountManagement(jdbc, null, protection, new Argon2PasswordEncoder(16, 32, 1, 65536, 3), mapper);
        var account = jdbc.queryForMap("SELECT * FROM staff_account WHERE id=? FOR UPDATE", accountId);
        if (account.get("current_identity_id") == null) {
            var identity = mapper.valueToTree(Map.of("fullName", name, "dateOfBirth", dateOfBirth, "documentType", "PASSPORT",
                    "issuingCountry", "MY", "documentNumber", documentNumber, "expirationDate", "2030-12-31"));
            accounts.appendIdentity(account, protection.identity(identity), new StaffActor(accountId, staffId), mapper.createObjectNode());
            jdbc.update("UPDATE staff_account SET revision=revision+1 WHERE id=?", accountId);
            audit(jdbc, "STAFF_LOCAL_IDENTITY_COMPLETE", staffId);
        }
        if (grantAdmin) {
            for (String permission : List.of("staff.accounts.manage", "staff.roles.manage", "staff.assignments.manage", "dining.restaurants.manage")) {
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
