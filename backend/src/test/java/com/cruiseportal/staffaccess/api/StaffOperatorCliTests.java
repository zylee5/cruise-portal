package com.cruiseportal.staffaccess.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import tools.jackson.databind.ObjectMapper;

/** End-to-end integration tests for the production staff operator CLI (OPS-01). */
class StaffOperatorCliTests {
    private static final Pattern GENERATED_PASSWORD = Pattern.compile("[A-Z2-9]{5}-[A-Z2-9]{5}-[A-Z2-9]{5}-[A-Z2-9]{5}");
    private static final List<String> ALL_PERMISSIONS = List.of(
            "audit.read",
            "dining.restaurants.manage",
            "staff.accounts.manage",
            "staff.assignments.manage",
            "staff.roles.manage");

    private final String adminUrl = System.getenv("SPRING_DATASOURCE_URL");
    private final String username = System.getenv("SPRING_DATASOURCE_USERNAME");
    private final String password = System.getenv("SPRING_DATASOURCE_PASSWORD");
    private String database;
    private String url;

    record CliOutput(int exitCode, String stdout, String stderr) {}

    @BeforeEach
    void createDisposableDatabase() throws Exception {
        assertThat(adminUrl).as("Use the containerized test database").endsWith("/cruise_portal_test");
        database = "staff_cli_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = connect(adminUrl); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database;
        Flyway.configure().dataSource(url, username, password)
                .defaultSchema("public").schemas("public")
                .locations("classpath:db/migration").load().migrate();
    }

    @AfterEach
    void dropDisposableDatabase() throws Exception {
        if (url != null) {
            try (var connection = connect(adminUrl); var statement = connection.createStatement()) {
                statement.execute("DROP DATABASE " + database + " WITH (FORCE)");
            }
        }
    }

    private Connection connect(String jdbcUrl) throws Exception {
        return DriverManager.getConnection(jdbcUrl, username, password);
    }

    private CliOutput runCli(String stdin, Map<String, Object> extra, String... args) {
        var in = new ByteArrayInputStream(stdin.getBytes(StandardCharsets.UTF_8));
        var outBytes = new ByteArrayOutputStream();
        var errBytes = new ByteArrayOutputStream();
        var properties = new java.util.LinkedHashMap<String, Object>();
        properties.put("spring.datasource.url", url);
        properties.put("spring.datasource.username", username);
        properties.put("spring.datasource.password", password);
        properties.putAll(extra);
        int code = StaffOperatorCli.execute(args, in, new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8), properties);
        return new CliOutput(code, outBytes.toString(StandardCharsets.UTF_8), errBytes.toString(StandardCharsets.UTF_8));
    }

    private CliOutput runCli(String stdin, String... args) {
        return runCli(stdin, Map.of(), args);
    }

    private static String extractPassword(String stdout) {
        var matcher = GENERATED_PASSWORD.matcher(stdout);
        assertThat(matcher.find()).as("Expected generated password in stdout:\n%s", stdout).isTrue();
        return matcher.group();
    }

    @Test
    void helpAndUnknownCommandsReportUsageAndPermissions() {
        var help = runCli("", "help");
        assertThat(help.exitCode()).isZero();
        for (String permission : ALL_PERMISSIONS) {
            assertThat(help.stdout()).contains(permission);
        }
        var empty = runCli("");
        assertThat(empty.exitCode()).isEqualTo(1);
        var unknown = runCli("", "unknown-cmd");
        assertThat(unknown.exitCode()).isEqualTo(1);
        assertThat(unknown.stderr()).contains("Unknown command");
    }

    @Test
    void bootstrapAdminCreatesEncryptedPendingAdminAndRefusesSecondBootstrap() throws Exception {
        String stdin = String.join("\n",
                "Fictional First Admin",
                "1985-04-17",
                "passport",
                "my",
                "A31458207",
                "2026-12-15") + "\n";
        var result = runCli(stdin, "bootstrap-admin");
        assertThat(result.exitCode()).as(result.stderr()).isZero();
        assertThat(result.stderr()).isEmpty();
        assertThat(result.stdout()).contains("Created administrator account: STAFF-000001");
        assertThat(result.stdout()).contains("State: PENDING_ACTIVATION");
        assertThat(result.stdout()).contains("Warning: passport expires within three months");
        assertThat(result.stdout()).doesNotContain("Spring");
        String tempPassword = extractPassword(result.stdout());

        var protection = new StaffIdentityProtection(new ObjectMapper(),
                System.getenv("STAFF_IDENTITY_ENCRYPTION_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_MATCHING_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_ZONE"));
        var encoder = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);

        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            var account = jdbc.queryForMap("SELECT * FROM staff_account WHERE staff_id = 'STAFF-000001'");
            UUID accountId = (UUID) account.get("id");
            assertThat(account.get("state")).isEqualTo("PENDING_ACTIVATION");
            assertThat(account.get("activated_at")).isNull();

            var version = jdbc.queryForMap("SELECT * FROM staff_identity_version WHERE staff_account_id = ?", accountId);
            assertThat(version.get("changed_by")).isEqualTo(accountId);
            var decoded = protection.decrypt(accountId, (UUID) version.get("id"),
                    (byte[]) version.get("nonce"), (byte[]) version.get("ciphertext"));
            assertThat(decoded.fullName()).isEqualTo("Fictional First Admin");
            assertThat(decoded.documentType()).isEqualTo("PASSPORT");
            assertThat(decoded.issuingCountry()).isEqualTo("MY");

            var credential = jdbc.queryForMap("SELECT * FROM staff_credential WHERE staff_account_id = ?", accountId);
            assertThat(credential.get("kind")).isEqualTo("TEMPORARY");
            assertThat(credential.get("expires_at")).isNotNull();
            assertThat(encoder.matches(tempPassword, (String) credential.get("password_hash"))).isTrue();

            var perms = jdbc.queryForList(
                    "SELECT permission FROM staff_admin_permission WHERE staff_account_id = ? ORDER BY permission",
                    String.class, accountId);
            assertThat(perms).containsExactlyElementsOf(ALL_PERMISSIONS);

            var audit = jdbc.queryForList(
                    "SELECT actor_account_id, outcome, reason_code FROM audit_event WHERE action = 'STAFF_OPERATOR_BOOTSTRAP' AND target_id = 'STAFF-000001'");
            assertThat(audit).hasSize(1);
            assertThat(audit.getFirst().get("actor_account_id")).isNull();
            assertThat(audit.getFirst().get("outcome")).isEqualTo("SUCCESS");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event a WHERE a::text LIKE '%' || ? || '%'",
                    Integer.class, tempPassword)).isZero();
        }

        // Second bootstrap fails while first admin is PENDING_ACTIVATION.
        String secondStdin = String.join("\n",
                "Fictional Second Admin",
                "1988-02-10",
                "NATIONAL_ID",
                "MY",
                "880210-14-5123",
                "") + "\n";
        var refusedPending = runCli(secondStdin, "bootstrap-admin");
        assertThat(refusedPending.exitCode()).isEqualTo(1);
        assertThat(refusedPending.stderr()).contains("already exists");

        // Second bootstrap also fails when first admin is ACTIVE.
        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.update("UPDATE staff_account SET state = 'ACTIVE', activated_at = clock_timestamp() WHERE staff_id = 'STAFF-000001'");
        }
        var refusedActive = runCli(secondStdin, "bootstrap-admin");
        assertThat(refusedActive.exitCode()).isEqualTo(1);
        assertThat(refusedActive.stderr()).contains("already exists");
    }

    @Test
    void bootstrapAdminSupportsNationalIdWithoutExpiryAndRejectsInvalidOrDuplicateIdentity() throws Exception {
        String invalidPassport = String.join("\n",
                "Fictional Invalid",
                "1990-01-01",
                "PASSPORT",
                "MY",
                "P123456",
                "") + "\n";
        var bad = runCli(invalidPassport, "bootstrap-admin");
        assertThat(bad.exitCode()).isEqualTo(1);

        String validNationalId = String.join("\n",
                "Fictional National Admin",
                "1990-01-01",
                "NATIONAL_ID",
                "MY",
                "900101-10-1234",
                "") + "\n";
        var ok = runCli(validNationalId, "bootstrap-admin");
        assertThat(ok.exitCode()).as(ok.stderr()).isZero();
        assertThat(ok.stdout()).contains("STAFF-000001");

        // Disable the first admin so bootstrap-admin is allowed again, then verify duplicate identity is rejected.
        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.update("UPDATE staff_account SET state = 'DISABLED' WHERE staff_id = 'STAFF-000001'");
        }
        var duplicate = runCli(validNationalId, "bootstrap-admin");
        assertThat(duplicate.exitCode()).isEqualTo(1);
        assertThat(duplicate.stderr()).contains("matching identity");
    }

    @Test
    void grantAndRevokeAdminPermissionsEnforceValidationIdempotencyAndLastAdminSafeguard() throws Exception {
        UUID firstId;
        UUID secondId;
        try (var connection = connect(url)) {
            connection.setAutoCommit(false);
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            firstId = insertActiveStaff(jdbc, "Fictional Admin One", "A1000001", true);
            secondId = insertActiveStaff(jdbc, "Fictional Staff Two", "A1000002", false);
            connection.commit();
        }

        // Reject invalid permission without side effects.
        var invalidPerm = runCli("", "grant-admin", "STAFF-000002", "audit.read", "not.a.permission");
        assertThat(invalidPerm.exitCode()).isEqualTo(1);
        assertThat(invalidPerm.stderr()).contains("Unknown administrative permission");

        // Grant two permissions (with duplicate arg deduplicated).
        var granted = runCli("", "grant-admin", "STAFF-000002", "audit.read", "dining.restaurants.manage", "audit.read");
        assertThat(granted.exitCode()).as(granted.stderr()).isZero();
        assertThat(granted.stdout()).contains("Granted: audit.read, dining.restaurants.manage");

        // Re-granting is idempotent: no revision bump or extra audit row.
        long revAfterGrant;
        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            revAfterGrant = jdbc.queryForObject("SELECT revision FROM staff_account WHERE id = ?", Long.class, secondId);
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action = 'STAFF_OPERATOR_ADMIN_GRANT' AND target_id = 'STAFF-000002'",
                    Integer.class)).isEqualTo(2);
        }
        var idempotent = runCli("", "grant-admin", "STAFF-000002", "audit.read");
        assertThat(idempotent.exitCode()).isZero();
        assertThat(idempotent.stdout()).contains("Already held: audit.read");
        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertThat(jdbc.queryForObject("SELECT revision FROM staff_account WHERE id = ?", Long.class, secondId))
                    .isEqualTo(revAfterGrant);
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action = 'STAFF_OPERATOR_ADMIN_GRANT' AND target_id = 'STAFF-000002'",
                    Integer.class)).isEqualTo(2);
        }

        // Cannot revoke staff.accounts.manage from the sole active account administrator (rolls back bundled revoke too).
        var refusedLast = runCli("", "revoke-admin", "STAFF-000001", "audit.read", "staff.accounts.manage");
        assertThat(refusedLast.exitCode()).isEqualTo(1);
        assertThat(refusedLast.stderr()).contains("last active account administrator");
        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertThat(jdbc.queryForList(
                    "SELECT permission FROM staff_admin_permission WHERE staff_account_id = ? ORDER BY permission",
                    String.class, firstId)).containsExactlyElementsOf(ALL_PERMISSIONS);
        }

        // Promote second account to account admin, then revoke from first succeeds.
        assertThat(runCli("", "grant-admin", "STAFF-000002", "staff.accounts.manage").exitCode()).isZero();
        var revoked = runCli("", "revoke-admin", "STAFF-000001", "staff.accounts.manage", "audit.read");
        assertThat(revoked.exitCode()).as(revoked.stderr()).isZero();
        assertThat(revoked.stdout()).contains("Revoked: staff.accounts.manage, audit.read");
        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertThat(jdbc.queryForList(
                    "SELECT permission FROM staff_admin_permission WHERE staff_account_id = ? ORDER BY permission",
                    String.class, firstId)).containsExactly("dining.restaurants.manage", "staff.assignments.manage", "staff.roles.manage");
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action = 'STAFF_OPERATOR_ADMIN_REVOKE' AND target_id = 'STAFF-000001'",
                    Integer.class)).isEqualTo(2);
        }
    }

    @Test
    void resetPasswordRevokesSessionsWorksOnGuardedAndDisabledAccountsAndRejectsArchived() throws Exception {
        UUID accountId;
        try (var connection = connect(url)) {
            connection.setAutoCommit(false);
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            accountId = insertActiveStaff(jdbc, "Fictional Guarded Admin", "A2000001", true);
            jdbc.update("UPDATE staff_account SET demo_guarded = true WHERE id = ?", accountId);
            jdbc.update("""
                    INSERT INTO spring_session(primary_id, session_id, creation_time, last_access_time, max_inactive_interval, expiry_time, principal_name)
                    VALUES ('p-1', 's-1', 1000, 1000, 1800, 9999999999999, ?)
                    """, accountId.toString());
            connection.commit();
        }

        // Works even when staff.demo-account-guard=on (operator CLI bypasses demo guard).
        var activeReset = runCli("", Map.of("staff.demo-account-guard", "on"), "reset-password", "STAFF-000001");
        assertThat(activeReset.exitCode()).as(activeReset.stderr()).isZero();
        String newPassword = extractPassword(activeReset.stdout());
        var encoder = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);

        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE principal_name = ?",
                    Integer.class, accountId.toString())).isZero();
            var cred = jdbc.queryForMap("SELECT kind, password_hash, expires_at FROM staff_credential WHERE staff_account_id = ?", accountId);
            assertThat(cred.get("kind")).isEqualTo("TEMPORARY");
            assertThat(cred.get("expires_at")).isNotNull();
            assertThat(encoder.matches(newPassword, (String) cred.get("password_hash"))).isTrue();
            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE id = ?", String.class, accountId))
                    .isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action = 'STAFF_OPERATOR_PASSWORD_RESET' AND target_id = 'STAFF-000001' AND actor_account_id IS NULL",
                    Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event a WHERE a::text LIKE '%' || ? || '%'",
                    Integer.class, newPassword)).isZero();

            // DISABLED account preserves state.
            jdbc.update("UPDATE staff_account SET state = 'DISABLED' WHERE id = ?", accountId);
        }
        var disabledReset = runCli("", "reset-password", "STAFF-000001");
        assertThat(disabledReset.exitCode()).isZero();
        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE id = ?", String.class, accountId))
                    .isEqualTo("DISABLED");
            jdbc.update("UPDATE staff_account SET state = 'ARCHIVED' WHERE id = ?", accountId);
        }

        // ARCHIVED and unknown accounts are rejected.
        assertThat(runCli("", "reset-password", "STAFF-000001").exitCode()).isEqualTo(1);
        assertThat(runCli("", "reset-password", "STAFF-999999").exitCode()).isEqualTo(1);
    }

    @Test
    void disableAndReactivateManageActivePendingGuardedAccountsAndEnforceUsablePermanentLastAdmin() throws Exception {
        UUID firstAdmin;
        UUID secondAdmin;
        UUID pendingAccount;
        try (var connection = connect(url)) {
            connection.setAutoCommit(false);
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            firstAdmin = insertActiveStaff(jdbc, "Fictional Permanent Admin", "A3000001", true);
            secondAdmin = insertActiveStaff(jdbc, "Fictional Temp Admin", "A3000002", true);
            jdbc.update("UPDATE staff_account SET demo_guarded = true WHERE id = ?", secondAdmin);
            // Put secondAdmin on a TEMPORARY credential so only firstAdmin is a usable PERMANENT admin (SEC-26).
            jdbc.update("""
                    UPDATE staff_credential SET kind = 'TEMPORARY', expires_at = clock_timestamp() - interval '1 hour'
                    WHERE staff_account_id = ?
                    """, secondAdmin);
            // Add an unactivated PENDING_ACTIVATION account with a valid identity.
            pendingAccount = insertPendingStaff(jdbc, "Fictional Pending Crew", "A3000003");
            jdbc.update("""
                    INSERT INTO spring_session(primary_id, session_id, creation_time, last_access_time, max_inactive_interval, expiry_time, principal_name)
                    VALUES ('p-s2', 's-s2', 1000, 1000, 1800, 9999999999999, ?)
                    """, secondAdmin.toString());
            connection.commit();
        }

        // Last usable permanent admin cannot be revoked or disabled even though secondAdmin is ACTIVE with TEMPORARY credential.
        var blockedRevoke = runCli("", "revoke-admin", "STAFF-000001", "staff.accounts.manage");
        assertThat(blockedRevoke.exitCode()).isEqualTo(1);
        assertThat(blockedRevoke.stderr()).contains("last active account administrator");
        var blockedDisable = runCli("", "disable", "STAFF-000001", "Temporary suspension");
        assertThat(blockedDisable.exitCode()).isEqualTo(1);
        assertThat(blockedDisable.stderr()).contains("last active account administrator");

        // Invalid reasons fail.
        assertThat(runCli("", "disable", "STAFF-000002", "   ").exitCode()).isEqualTo(1);
        assertThat(runCli("", "disable", "STAFF-000002", "bad\nreason").exitCode()).isEqualTo(1);
        assertThat(runCli("", "disable", "STAFF-000002", "x".repeat(501)).exitCode()).isEqualTo(1);

        // Disable demo_guarded ACTIVE account (bypassing DEMO_ACCOUNT_GUARD=on).
        var disabled = runCli("", Map.of("staff.demo-account-guard", "on"),
                "disable", "STAFF-000002", "Operator security hold");
        assertThat(disabled.exitCode()).as(disabled.stderr()).isZero();
        assertThat(disabled.stdout()).contains("STAFF-000002").contains("DISABLED");

        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE id = ?", String.class, secondAdmin))
                    .isEqualTo("DISABLED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE principal_name = ?",
                    Integer.class, secondAdmin.toString())).isZero();
            var change = jdbc.queryForMap(
                    "SELECT from_state, to_state, reason, changed_by FROM staff_status_change WHERE staff_account_id = ? ORDER BY id DESC LIMIT 1",
                    secondAdmin);
            assertThat(change.get("from_state")).isEqualTo("ACTIVE");
            assertThat(change.get("to_state")).isEqualTo("DISABLED");
            assertThat(change.get("reason")).isEqualTo("Operator security hold");
            assertThat(change.get("changed_by")).isNull();
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action = 'STAFF_OPERATOR_DISABLE' AND target_id = 'STAFF-000002' AND actor_account_id IS NULL",
                    Integer.class)).isEqualTo(1);
        }

        // Cannot disable an already-DISABLED account.
        assertThat(runCli("", "disable", "STAFF-000002", "Duplicate").exitCode()).isEqualTo(1);

        // Reactivate restores ACTIVE and preserves permissions.
        var reactivated = runCli("", Map.of("staff.demo-account-guard", "on"), "reactivate", "STAFF-000002");
        assertThat(reactivated.exitCode()).as(reactivated.stderr()).isZero();
        assertThat(reactivated.stdout()).contains("STAFF-000002").contains("ACTIVE");

        // Disable and reactivate a never-activated PENDING_ACTIVATION account -> restores PENDING_ACTIVATION.
        assertThat(runCli("", "disable", "STAFF-000003", "Onboarding paused").exitCode()).isZero();
        var reactivatedPending = runCli("", "reactivate", "STAFF-000003");
        assertThat(reactivatedPending.exitCode()).as(reactivatedPending.stderr()).isZero();
        assertThat(reactivatedPending.stdout()).contains("PENDING_ACTIVATION");

        try (var connection = connect(url)) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE id = ?", String.class, secondAdmin))
                    .isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE id = ?", String.class, pendingAccount))
                    .isEqualTo("PENDING_ACTIVATION");
            assertThat(jdbc.queryForList(
                    "SELECT permission FROM staff_admin_permission WHERE staff_account_id = ? ORDER BY permission",
                    String.class, secondAdmin)).containsExactlyElementsOf(ALL_PERMISSIONS);
            var reactivateChange = jdbc.queryForMap(
                    "SELECT from_state, to_state, reason, changed_by FROM staff_status_change WHERE staff_account_id = ? ORDER BY id DESC LIMIT 1",
                    secondAdmin);
            assertThat(reactivateChange.get("from_state")).isEqualTo("DISABLED");
            assertThat(reactivateChange.get("to_state")).isEqualTo("ACTIVE");
            assertThat(reactivateChange.get("reason")).isNull();
            assertThat(reactivateChange.get("changed_by")).isNull();
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action = 'STAFF_OPERATOR_REACTIVATE' AND target_id = 'STAFF-000002' AND actor_account_id IS NULL",
                    Integer.class)).isEqualTo(1);
            // Reactivating an ACTIVE or ARCHIVED account fails.
            jdbc.update("UPDATE staff_account SET state = 'ARCHIVED' WHERE id = ?", pendingAccount);
        }
        assertThat(runCli("", "reactivate", "STAFF-000002").exitCode()).isEqualTo(1);
        assertThat(runCli("", "disable", "STAFF-000003", "Archived").exitCode()).isEqualTo(1);
        assertThat(runCli("", "reactivate", "STAFF-000003").exitCode()).isEqualTo(1);
        assertThat(runCli("", "disable", "STAFF-999999", "Unknown").exitCode()).isEqualTo(1);
        assertThat(runCli("", "reactivate", "STAFF-999999").exitCode()).isEqualTo(1);
        assertThat(firstAdmin).isNotNull();
    }

    private UUID insertActiveStaff(JdbcTemplate jdbc, String name, String document, boolean allAdmin) {
        var protection = new StaffIdentityProtection(new ObjectMapper(),
                System.getenv("STAFF_IDENTITY_ENCRYPTION_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_MATCHING_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_ZONE"));
        var encoder = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);
        UUID id = jdbc.queryForObject(
                "INSERT INTO staff_account(state, activated_at) VALUES ('ACTIVE', clock_timestamp()) RETURNING id",
                UUID.class);
        var identity = protection.validateIdentity(new StaffIdentityProtection.IdentityInput(
                name, "1990-01-01", "PASSPORT", "MY", document, "2030-12-31", true));
        UUID versionId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        var encrypted = protection.encrypt(id, versionId, identity);
        jdbc.update("""
                INSERT INTO staff_identity_version(id, staff_account_id, version, ciphertext, nonce, key_version,
                    normalization_version, document_digest, name_birth_digest, changed_by)
                VALUES (?, ?, 1, ?, ?, 'v1', 1, ?, ?, ?)
                """, versionId, id, encrypted.ciphertext(), encrypted.nonce(),
                protection.documentDigest(identity), protection.nameDigest(identity), id);
        jdbc.update("UPDATE staff_account SET current_identity_id = ? WHERE id = ?", versionId, id);
        jdbc.update("INSERT INTO staff_credential(staff_account_id, password_hash, kind) VALUES (?, ?, 'PERMANENT')",
                id, encoder.encode("Disposable-Initial-Pass-1"));
        if (allAdmin) {
            for (String permission : ALL_PERMISSIONS) {
                jdbc.update("INSERT INTO staff_admin_permission(staff_account_id, permission) VALUES (?, ?)", id, permission);
            }
        }
        return id;
    }

    private UUID insertPendingStaff(JdbcTemplate jdbc, String name, String document) {
        var protection = new StaffIdentityProtection(new ObjectMapper(),
                System.getenv("STAFF_IDENTITY_ENCRYPTION_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_MATCHING_KEY_FILE"),
                System.getenv("STAFF_IDENTITY_ZONE"));
        var encoder = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);
        UUID id = jdbc.queryForObject(
                "INSERT INTO staff_account(state) VALUES ('PENDING_ACTIVATION') RETURNING id", UUID.class);
        var identity = protection.validateIdentity(new StaffIdentityProtection.IdentityInput(
                name, "1992-05-05", "PASSPORT", "MY", document, "2030-12-31", true));
        UUID versionId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        var encrypted = protection.encrypt(id, versionId, identity);
        jdbc.update("""
                INSERT INTO staff_identity_version(id, staff_account_id, version, ciphertext, nonce, key_version,
                    normalization_version, document_digest, name_birth_digest, changed_by)
                VALUES (?, ?, 1, ?, ?, 'v1', 1, ?, ?, ?)
                """, versionId, id, encrypted.ciphertext(), encrypted.nonce(),
                protection.documentDigest(identity), protection.nameDigest(identity), id);
        jdbc.update("UPDATE staff_account SET current_identity_id = ? WHERE id = ?", versionId, id);
        jdbc.update("""
                INSERT INTO staff_credential(staff_account_id, password_hash, kind, expires_at)
                VALUES (?, ?, 'TEMPORARY', clock_timestamp() + interval '1 day')
                """, id, encoder.encode("Disposable-Pending-Pass-1"));
        return id;
    }
}
