package com.cruiseportal.staffaccess;

import com.cruiseportal.staffaccess.api.StaffActor;
import java.sql.Connection;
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
        var mapper = new ObjectMapper();
        var protection = new StaffIdentityProtection(mapper, System.getenv("STAFF_IDENTITY_ENCRYPTION_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_MATCHING_KEY_FILE"), System.getenv("STAFF_IDENTITY_ZONE"));
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
        var accounts = new StaffAccountManagement(jdbc, null, protection, new Argon2PasswordEncoder(16, 32, 1, 65536, 3), mapper);
        var account = jdbc.queryForMap("SELECT * FROM staff_account WHERE id=? FOR UPDATE", accountId);
        if (account.get("current_identity_id") == null) {
            var identity = mapper.valueToTree(Map.of("fullName", "Fictional " + label, "dateOfBirth", "1990-01-01", "documentType", "PASSPORT",
                    "issuingCountry", "MY", "documentNumber", "FICTIONAL-" + accountId, "expirationDate", "2030-12-31"));
            accounts.appendIdentity(account, protection.identity(identity), new StaffActor(accountId, staffId), mapper.createObjectNode());
            jdbc.update("UPDATE staff_account SET revision=revision+1 WHERE id=?", accountId);
            audit(jdbc, "STAFF_LOCAL_IDENTITY_COMPLETE", staffId);
        }
        if (grantAdmin && jdbc.update("INSERT INTO staff_admin_permission(staff_account_id,permission) VALUES (?,'staff.accounts.manage') "
                + "ON CONFLICT DO NOTHING", accountId) == 1) {
            jdbc.update("UPDATE staff_account SET revision=revision+1 WHERE id=?", accountId);
            audit(jdbc, "STAFF_LOCAL_ADMIN_GRANT", staffId);
        }
    }
    private static void audit(JdbcTemplate jdbc, String action, String staffId) {
        jdbc.update("INSERT INTO audit_event(occurred_at,action,target_type,target_id,outcome,request_id) "
                + "VALUES (clock_timestamp(),?,'STAFF_ACCOUNT',?,'SUCCESS',?)", action, staffId, UUID.randomUUID());
    }
}
