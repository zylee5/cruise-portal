package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.cruiseportal.staffaccess.api.StaffActor;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class StaffAccountManagementTests {
    private static final String PASSWORD = "Fictional permanent passphrase 97";
    private static final String TEMPORARY = "Fictional temporary passphrase 42";
    private static final String NEW_PASSWORD = "Fictional replacement passphrase 83";
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StaffAccountManagement accounts;
    @Autowired private StaffIdentityProtection protection;
    @Autowired private Argon2PasswordEncoder encoder;
    @Autowired private ObjectMapper mapper;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private org.springframework.security.web.FilterChainProxy chain;
    private record Response(int status, JsonNode body, String cookie) {}
    private Map<String, Object> identity() {
        return new LinkedHashMap<>(Map.of("fullName", "Fictional " + UUID.randomUUID(), "dateOfBirth", "1990-01-01", "documentType", "PASSPORT",
                "issuingCountry", "MY", "documentNumber", "TEST-" + UUID.randomUUID(), "expirationDate", "2030-12-31"));
    }
    private String permanent(boolean admin) {
        return new TransactionTemplate(manager).execute(status -> {
            var row = jdbc.queryForMap("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING *");
            UUID id = (UUID) row.get("id");
            String staffId = (String) row.get("staff_id");
            accounts.appendIdentity(row, mapper.valueToTree(identity()), new StaffActor(id, staffId), mapper.createObjectNode());
            jdbc.update("INSERT INTO staff_credential(staff_account_id,password_hash) VALUES (?,?)", id, encoder.encode(PASSWORD));
            if (admin) {
                jdbc.update("INSERT INTO staff_admin_permission(staff_account_id,permission) VALUES (?,'staff.accounts.manage')", id);
            }
            return staffId;
        });
    }
    private Response request(String method, String path, String cookie, String csrf, Object body) {
        try {
            var request = new org.springframework.mock.web.MockHttpServletRequest(method, "/api/v1/staff" + path);
            request.setSecure(true);
            if (cookie != null) {
                request.setCookies(new jakarta.servlet.http.Cookie("STAFF_SESSION", cookie));
            }
            if (csrf != null) {
                request.addHeader("X-CSRF-TOKEN", csrf);
            }
            if (method.equals("GET") && body instanceof Map<?, ?> query) {
                query.forEach((key, value) -> request.addParameter(key.toString(), value.toString()));
            } else if (body != null) {
                request.setContentType("application/json");
                request.setContent(mapper.writeValueAsBytes(body));
            }
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            chain.doFilter(request, response, (req, res) -> { throw new AssertionError("Unprotected dispatch"); });
            String header = response.getHeader("Set-Cookie");
            return new Response(response.getStatus(), response.getContentAsByteArray().length == 0 ? null : mapper.readTree(response.getContentAsByteArray()),
                    header == null ? null : header.substring(14, header.indexOf(';')));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
    private Response read(String path, String cookie) {
        return request("GET", path, cookie, null, null);
    }
    private Response write(String method, String path, String cookie, Object body) {
        var csrf = read("/auth/csrf", cookie);
        return request(method, path, csrf.cookie() == null ? cookie : csrf.cookie(), csrf.body().get("token").asString(), body);
    }
    private String login(String staffId, String password) {
        var response = write("POST", "/auth/login", null, Map.of("staffId", staffId, "password", password));
        assertThat(response.status()).isEqualTo(200);
        return response.cookie();
    }
    private Map<String, Object> createBody(Map<String, Object> identity) {
        return new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID().toString(), "identity", identity, "temporaryPassword", TEMPORARY));
    }
    private String create(String admin, Map<String, Object> identity) {
        var result = write("POST", "/accounts", admin, createBody(identity));
        assertThat(result.status()).as(result.body().toString()).isEqualTo(201);
        return result.body().get("staffId").asString();
    }
    private Map<String, Object> mutation(String cookie, String target) {
        var detail = read("/accounts/" + target, cookie);
        assertThat(detail.status()).isEqualTo(200);
        return new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", detail.body().get("revision").asLong(),
                "confirmedStaffId", target));
    }
    @Test
    void createsEncryptedIdentityAndRequiresPasswordChangeBeforeAccess() {
        String admin = login(permanent(true), PASSWORD);
        Map<String, Object> identity = identity();
        String id = create(admin, identity);
        var stored = jdbc.queryForMap("SELECT v.*,a.state FROM staff_identity_version v JOIN staff_account a ON a.current_identity_id=v.id WHERE a.staff_id=?", id);
        assertThat(stored.get("state")).isEqualTo("PENDING_ACTIVATION");
        assertThat(new String((byte[]) stored.get("ciphertext"), java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain(identity.get("documentNumber").toString(), identity.get("fullName").toString());
        String restricted = login(id, TEMPORARY);
        assertThat(read("/auth/session", restricted).body().get("passwordChangeRequired").asBoolean()).isTrue();
        assertThat(read("/auth/session", restricted).body().has("fullName")).isFalse();
        assertThat(read("/accounts", restricted).body().get("code").asString()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
        assertThat(read("/audit/events", restricted).status()).isEqualTo(403);
        var change = write("POST", "/auth/password", restricted,
                Map.of("temporaryPassword", TEMPORARY, "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD));
        assertThat(change.status()).isEqualTo(204);
        assertThat(change.cookie()).isEmpty();
        assertThat(read("/auth/session", restricted).status()).isEqualTo(401);
        var signedIn = write("POST", "/auth/login", null, Map.of("staffId", id, "password", NEW_PASSWORD));
        assertThat(signedIn.body().get("fullName").asString()).isEqualTo(identity.get("fullName"));
        String fresh = signedIn.cookie();
        assertThat(read("/auth/session", fresh).body().get("passwordChangeRequired").asBoolean()).isFalse();
        assertThat(read("/auth/session", fresh).body().get("fullName").asString()).isEqualTo(identity.get("fullName"));
        int audited = jdbc.queryForObject("SELECT count(*) FROM audit_event", Integer.class);
        read("/auth/session", fresh);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event", Integer.class)).isEqualTo(audited);
        assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE staff_id=?", String.class, id)).isEqualTo("ACTIVE");
    }
    @Test
    void duplicateDocumentsIncludeHistoryAndNormalizedNamesRequireVerifiedJustification() {
        String admin = login(permanent(true), PASSWORD);
        var first = identity();
        first.put("documentNumber", "AB-001 234");
        String id = create(admin, first);
        var sameDocument = identity();
        sameDocument.put("documentNumber", "ab001234");
        assertThat(write("POST", "/accounts", admin, createBody(sameDocument)).body().get("code").asString()).isEqualTo("DUPLICATE_IDENTITY");
        var changed = new LinkedHashMap<>(first);
        changed.put("documentNumber", "NEW-" + UUID.randomUUID());
        var replacement = mutation(admin, id);
        replacement.put("identity", changed);
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, replacement).status()).isEqualTo(200);
        assertThat(write("POST", "/accounts", admin, createBody(sameDocument)).status()).isEqualTo(409);
        var sameName = identity();
        sameName.put("fullName", "  " + first.get("fullName").toString().toUpperCase(java.util.Locale.ROOT).replace(" ", "   ") + "  ");
        var creation = createBody(sameName);
        assertThat(write("POST", "/accounts", admin, creation).body().get("code").asString()).isEqualTo("DUPLICATE_REVIEW_REQUIRED");
        creation.put("identityVerified", true);
        creation.put("duplicateJustification", "Fictional different person verified for disposable test.");
        creation.put("mutationId", UUID.randomUUID().toString());
        assertThat(write("POST", "/accounts", admin, creation).status()).isEqualTo(201);
        var history = read("/accounts/" + id + "/identity-history", admin).body().get("items");
        assertThat(history.size()).isEqualTo(2);
        assertThat(history.get(1).get("identity").get("documentNumber").asString()).isEqualTo("AB-001 234");
        assertThatThrownBy(() -> jdbc.update("UPDATE staff_identity_version SET version=999 WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", id))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    @Test
    void unchangedIdentityPreservesHistoryAndRevisionWithReplayAndOptionalExpiry() {
        String admin = login(permanent(true), PASSWORD);
        var identity = identity();
        identity.put("documentType", "NATIONAL_ID");
        identity.put("expirationDate", null);
        String id = create(admin, identity);
        var before = jdbc.queryForMap("SELECT current_identity_id,revision FROM staff_account WHERE staff_id=?", id);
        var body = mutation(admin, id);
        body.put("identity", identity);
        body.put("duplicateJustification", "A review note is not an identity change.");
        var saved = write("PUT", "/accounts/" + id + "/identity", admin, body);
        assertThat(saved.status()).isEqualTo(200);
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, body).body()).isEqualTo(saved.body());
        body.put("mutationId", UUID.randomUUID().toString());
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, body).status()).isEqualTo(200);
        assertThat(jdbc.queryForMap("SELECT current_identity_id,revision FROM staff_account WHERE staff_id=?", id)).isEqualTo(before);
        assertThat(read("/accounts/" + id + "/identity-history", admin).body().get("items").size()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE target_id=? AND action='STAFF_IDENTITY_CHANGE'", Integer.class, id)).isZero();
    }
    @Test
    void eachIdentityFieldChangeAndRestoringAnOlderIdentityCreateNewVersions() {
        String admin = login(permanent(true), PASSWORD);
        var original = identity();
        String id = create(admin, original);
        var changed = new LinkedHashMap<>(original);
        var replacements = Map.of("fullName", original.get("fullName") + " Updated", "dateOfBirth", "1989-02-03",
                "documentType", "NATIONAL_ID", "issuingCountry", "SG", "documentNumber", "CHANGED-" + UUID.randomUUID(), "expirationDate", "2031-12-31");
        int versions = 1;
        for (String field : StaffIdentityProtection.FIELDS) {
            changed.put(field, replacements.get(field));
            var update = mutation(admin, id);
            update.put("identity", changed);
            var saved = write("PUT", "/accounts/" + id + "/identity", admin, update);
            assertThat(saved.status()).as(field).isEqualTo(200);
            assertThat(saved.body().get("revision").asLong()).as(field).isEqualTo(versions);
            assertThat(read("/accounts/" + id + "/identity-history", admin).body().get("items").size()).as(field).isEqualTo(++versions);
        }
        var restore = mutation(admin, id);
        restore.put("identity", original);
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, restore).status()).isEqualTo(200);
        assertThat(read("/accounts/" + id + "/identity-history", admin).body().get("items").size()).isEqualTo(++versions);
    }
    @Test
    void receiptsReplayCommittedResultsAndRejectChangedPayloadAndStaleRevision() {
        String admin = login(permanent(true), PASSWORD);
        var body = createBody(identity());
        var first = write("POST", "/accounts", admin, body);
        var second = write("POST", "/accounts", admin, body);
        assertThat(first.status()).isEqualTo(201);
        assertThat(second.body()).isEqualTo(first.body());
        body.put("temporaryPassword", "Another fictional password 123");
        assertThat(write("POST", "/accounts", admin, body).body().get("code").asString()).isEqualTo("REQUEST_ID_REUSED");
        String id = first.body().get("staffId").asString();
        var stale = mutation(admin, id);
        stale.put("identity", identity());
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, stale).status()).isEqualTo(200);
        stale.put("mutationId", UUID.randomUUID().toString());
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, stale).body().get("code").asString()).isEqualTo("REVISION_CONFLICT");
    }
    @Test
    void disablingAndRecoveryRevokeEverySessionAndReactivationPreservesPermissions() {
        String administrator = permanent(true);
        String admin = login(administrator, PASSWORD);
        String id = permanent(false);
        String first = login(id, PASSWORD);
        String second = login(id, PASSWORD);
        var disable = mutation(admin, id);
        disable.put("state", "DISABLED");
        assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(200);
        assertThat(read("/auth/session", first).status()).isEqualTo(401);
        assertThat(read("/auth/session", second).status()).isEqualTo(401);
        var recover = mutation(admin, id);
        recover.put("temporaryPassword", TEMPORARY);
        assertThat(write("POST", "/accounts/" + id + "/recovery", admin, recover).status()).isEqualTo(200);
        var unavailable = write("POST", "/auth/login", null, Map.of("staffId", id, "password", TEMPORARY));
        assertThat(unavailable.status()).isEqualTo(401);
        var reactivate = mutation(admin, id);
        reactivate.put("state", "ACTIVE");
        assertThat(write("POST", "/accounts/" + id + "/status", admin, reactivate).status()).isEqualTo(400);
        reactivate.put("accessReviewed", true);
        assertThat(write("POST", "/accounts/" + id + "/status", admin, reactivate).status()).isEqualTo(200);
        String restricted = login(id, TEMPORARY);
        var newer = mutation(admin, id);
        newer.put("temporaryPassword", "Second fictional temporary password 67");
        assertThat(write("POST", "/accounts/" + id + "/recovery", admin, newer).status()).isEqualTo(200);
        assertThat(read("/auth/session", restricted).status()).isEqualTo(401);
        var selfDisable = mutation(admin, administrator);
        selfDisable.put("state", "DISABLED");
        assertThat(write("POST", "/accounts/" + administrator + "/status", admin, selfDisable).status()).isEqualTo(403);
    }
    @Test
    void reactivationCanAtomicallyResetCredentialsForActiveAndPendingAccounts() {
        String admin = login(permanent(true), PASSWORD);
        for (boolean activated : List.of(true, false)) {
            String id = activated ? permanent(false) : create(admin, identity());
            var disable = mutation(admin, id);
            disable.put("state", "DISABLED");
            assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(200);
            var body = mutation(admin, id);
            body.put("state", activated ? "ACTIVE" : "PENDING_ACTIVATION");
            body.put("accessReviewed", true);
            body.put("resetPassword", "true");
            assertThat(write("POST", "/accounts/" + id + "/status", admin, body).status()).isEqualTo(400);
            body.put("resetPassword", true);
            body.put("temporaryPassword", "short");
            assertThat(write("POST", "/accounts/" + id + "/status", admin, body).status()).isEqualTo(400);
            assertThat(read("/accounts/" + id, admin).body().get("state").asString()).isEqualTo("DISABLED");
            body.put("temporaryPassword", NEW_PASSWORD);
            var result = write("POST", "/accounts/" + id + "/status", admin, body);
            assertThat(result.status()).isEqualTo(200);
            assertThat(result.body().get("revision").asLong()).isEqualTo(((Number) body.get("expectedRevision")).longValue() + 1);
            var expiry = java.time.Instant.parse(result.body().get("expiresAt").asString());
            assertThat(expiry).isBetween(java.time.Instant.now().plusSeconds(86300), java.time.Instant.now().plusSeconds(86410));
            assertThat(write("POST", "/accounts/" + id + "/status", admin, body).body()).isEqualTo(result.body());
            assertThat(write("POST", "/auth/login", null, Map.of("staffId", id, "password", activated ? PASSWORD : TEMPORARY)).status()).isEqualTo(401);
            String restricted = login(id, NEW_PASSWORD);
            assertThat(read("/auth/session", restricted).body().get("passwordChangeRequired").asBoolean()).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE target_id=? AND action='STAFF_RECOVERY_ISSUE'", Integer.class, id)).isEqualTo(1);
            var stale = new LinkedHashMap<>(body);
            stale.put("mutationId", UUID.randomUUID().toString());
            assertThat(write("POST", "/accounts/" + id + "/status", admin, stale).body().get("code").asString()).isEqualTo("REVISION_CONFLICT");
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"credential", "account", "recovery-audit", "status-audit", "receipt"})
    void combinedReactivationRollsBackBothChangesAtEveryWriteBoundary(String boundary) {
        String admin = login(permanent(true), PASSWORD);
        String target = permanent(false);
        var disable = mutation(admin, target);
        disable.put("state", "DISABLED");
        assertThat(write("POST", "/accounts/" + target + "/status", admin, disable).status()).isEqualTo(200);
        UUID targetId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, target);
        String hash = jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=?", String.class, targetId);
        var body = mutation(admin, target);
        body.put("state", "ACTIVE");
        body.put("accessReviewed", true);
        body.put("resetPassword", true);
        body.put("temporaryPassword", NEW_PASSWORD);
        String table = switch (boundary) {
            case "credential" -> "staff_credential";
            case "account" -> "staff_account";
            case "receipt" -> "staff_mutation_receipt";
            default -> "audit_event";
        };
        String check = switch (boundary) {
            case "credential" -> "staff_account_id<>'" + targetId + "'::uuid";
            case "account" -> "id<>'" + targetId + "'::uuid";
            case "receipt" -> "target_staff_id<>'" + target + "'";
            default -> "target_id<>'" + target + "' OR action<>'" + (boundary.equals("recovery-audit") ? "STAFF_RECOVERY_ISSUE" : "STAFF_ACCOUNT_STATUS_CHANGE") + "'";
        };
        jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT test_f06_combined CHECK(" + check + ") NOT VALID");
        try {
            assertThat(write("POST", "/accounts/" + target + "/status", admin, body).status()).isEqualTo(503);
            var after = read("/accounts/" + target, admin).body();
            assertThat(after.get("state").asString()).isEqualTo("DISABLED");
            assertThat(after.get("revision").asLong()).isEqualTo(((Number) body.get("expectedRevision")).longValue());
            assertThat(jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=?", String.class, targetId)).isEqualTo(hash);
            assertThat(jdbc.queryForObject("SELECT kind FROM staff_credential WHERE staff_account_id=?", String.class, targetId)).isEqualTo("PERMANENT");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_mutation_receipt WHERE client_request_id=?::uuid", Integer.class, body.get("mutationId"))).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE target_id=? AND action='STAFF_RECOVERY_ISSUE'", Integer.class, target)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE " + table + " DROP CONSTRAINT test_f06_combined");
        }
        assertThat(write("POST", "/accounts/" + target + "/status", admin, body).status()).isEqualTo(200);
        login(target, NEW_PASSWORD);
    }
    @Test
    void pendingReactivationDoesNotActivateAndArchiveIsRejected() {
        String admin = login(permanent(true), PASSWORD);
        String id = create(admin, identity());
        var disable = mutation(admin, id);
        disable.put("state", "DISABLED");
        assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(200);
        var restore = mutation(admin, id);
        restore.put("state", "ACTIVE");
        restore.put("accessReviewed", true);
        assertThat(write("POST", "/accounts/" + id + "/status", admin, restore).status()).isEqualTo(409);
        restore.put("state", "PENDING_ACTIVATION");
        assertThat(write("POST", "/accounts/" + id + "/status", admin, restore).status()).isEqualTo(200);
        var archive = mutation(admin, id);
        archive.put("state", "ARCHIVED");
        assertThat(write("POST", "/accounts/" + id + "/status", admin, archive).status()).isEqualTo(409);
    }
    @Test
    void temporaryExpiryAndPasswordValidationRejectUnsafeChanges() {
        String admin = login(permanent(true), PASSWORD);
        String id = create(admin, identity());
        String restricted = login(id, TEMPORARY);
        for (String password : List.of("short", TEMPORARY, "é".repeat(129))) {
            var invalid = write("POST", "/auth/password", restricted,
                    Map.of("temporaryPassword", TEMPORARY, "newPassword", password, "confirmPassword", password));
            assertThat(invalid.status()).isEqualTo(400);
            assertThat(invalid.body().get("fields").get(0).asString()).isEqualTo("newPassword");
        }
        var mismatch = write("POST", "/auth/password", restricted,
                Map.of("temporaryPassword", TEMPORARY, "newPassword", NEW_PASSWORD, "confirmPassword", "Different fictional password 99"));
        assertThat(mismatch.status()).isEqualTo(400);
        assertThat(mismatch.body().get("fields").get(0).asString()).isEqualTo("confirmPassword");
        jdbc.update("UPDATE staff_credential SET expires_at=clock_timestamp() WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", id);
        assertThat(write("POST", "/auth/password", restricted,
                Map.of("temporaryPassword", TEMPORARY, "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD)).status()).isEqualTo(401);
        assertThat(write("POST", "/auth/login", null, Map.of("staffId", id, "password", TEMPORARY)).body().get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
    }
    @Test
    void deniesUnauthorizedCsrfInvalidAndInvalidIdentityRequests() {
        String ordinary = login(permanent(false), PASSWORD);
        assertThat(read("/accounts", ordinary).status()).isEqualTo(403);
        assertThat(write("POST", "/accounts", ordinary, createBody(identity())).status()).isEqualTo(403);
        assertThat(read("/accounts", null).status()).isEqualTo(401);
        String admin = login(permanent(true), PASSWORD);
        assertThat(request("POST", "/accounts", admin, null, createBody(identity())).status()).isEqualTo(403);
        for (String field : List.of("fullName", "dateOfBirth", "documentType", "issuingCountry", "documentNumber", "expirationDate")) {
            var invalid = identity();
            invalid.put(field, "");
            var rejected = write("POST", "/accounts", admin, createBody(invalid));
            assertThat(rejected.status()).as(field).isEqualTo(400);
            assertThat(rejected.body().get("fields").get(0).asString()).isEqualTo("identity." + field);
            assertThat(rejected.body().toString()).doesNotContain(TEMPORARY);
            if (!invalid.get("documentNumber").toString().isEmpty()) {
                assertThat(rejected.body().toString()).doesNotContain(invalid.get("documentNumber").toString());
            }
        }
        var national = identity();
        national.put("documentType", "NATIONAL_ID");
        national.put("expirationDate", null);
        assertThat(write("POST", "/accounts", admin, createBody(national)).status()).isEqualTo(201);
        assertThat(read("/accounts/STAFF-999997", admin).status()).isEqualTo(404);
    }
    @Test
    void auditFailureRollsBackAccountCreationAndPasswordConsumption() {
        String admin = login(permanent(true), PASSWORD);
        int before = jdbc.queryForObject("SELECT count(*) FROM staff_account", Integer.class);
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT test_f06_creation CHECK(action<>'STAFF_ACCOUNT_CREATE') NOT VALID");
        try {
            assertThat(write("POST", "/accounts", admin, createBody(identity())).status()).isEqualTo(503);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_account", Integer.class)).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT test_f06_creation");
        }
        String id = create(admin, identity());
        String restricted = login(id, TEMPORARY);
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT test_f06_password CHECK(action<>'STAFF_PASSWORD_CHANGE') NOT VALID");
        try {
            assertThat(write("POST", "/auth/password", restricted,
                    Map.of("temporaryPassword", TEMPORARY, "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD)).status()).isEqualTo(503);
            assertThat(read("/auth/session", restricted).status()).isEqualTo(200);
            assertThat(jdbc.queryForObject("SELECT kind FROM staff_credential WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", String.class, id)).isEqualTo("TEMPORARY");
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT test_f06_password");
        }
    }
    @Test
    void concurrentDuplicateCreationCommitsExactlyOneAccount() throws Exception {
        String admin = login(permanent(true), PASSWORD);
        var csrf = read("/auth/csrf", admin);
        var identity = identity();
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var results = pool.invokeAll(List.of(
                    () -> request("POST", "/accounts", admin, csrf.body().get("token").asString(), createBody(identity)).status(),
                    () -> request("POST", "/accounts", admin, csrf.body().get("token").asString(), createBody(identity)).status()));
            assertThat(List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(201, 409);
        }
    }
    @Test
    void concurrentCrossDisableLeavesAnActiveAdministrator() throws Exception {
        String a = permanent(true);
        String b = permanent(true);
        String first = login(a, PASSWORD);
        String second = login(b, PASSWORD);
        var disableB = mutation(first, b);
        disableB.put("state", "DISABLED");
        var disableA = mutation(second, a);
        disableA.put("state", "DISABLED");
        var csrfA = read("/auth/csrf", first);
        var csrfB = read("/auth/csrf", second);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var results = pool.invokeAll(List.of(
                    () -> request("POST", "/accounts/" + b + "/status", first, csrfA.body().get("token").asString(), disableB).status(),
                    () -> request("POST", "/accounts/" + a + "/status", second, csrfB.body().get("token").asString(), disableA).status()));
            assertThat(List.of(results.get(0).get(), results.get(1).get())).contains(200);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_account WHERE staff_id IN (?,?) AND state='ACTIVE'", Integer.class, a, b)).isEqualTo(1);
        }
    }
    @Test
    void warningBoundariesCaseFoldingAndCiphertextAuthentication() {
        var document = identity();
        LocalDate reference = LocalDate.of(2026, 11, 4);
        for (String date : List.of("2020-01-01", "2027-02-03", "2027-02-04")) {
            document.put("expirationDate", date);
            assertThat(StaffIdentityProtection.warnings(mapper.valueToTree(document), reference)).containsExactly("PASSPORT_EXPIRING");
        }
        document.put("expirationDate", "2027-02-05");
        assertThat(StaffIdentityProtection.warnings(mapper.valueToTree(document), reference)).isEmpty();
        document.put("expirationDate", "2027-02-28");
        assertThat(StaffIdentityProtection.warnings(mapper.valueToTree(document), LocalDate.of(2026, 11, 30))).isNotEmpty();
        assertThat(protection.normalize("  STRAßE   Éva  ", false)).isEqualTo("strasse éva");
        assertThat(protection.normalize("00-AB 12", true)).isEqualTo("00ab12");
        UUID owner = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        var encrypted = protection.encrypt(owner, version, mapper.valueToTree(document));
        assertThat(protection.decrypt(owner, version, encrypted.nonce(), encrypted.ciphertext())).isEqualTo(mapper.valueToTree(document));
        assertThatThrownBy(() -> protection.decrypt(UUID.randomUUID(), version, encrypted.nonce(), encrypted.ciphertext())).isInstanceOf(IllegalStateException.class);
        encrypted.ciphertext()[0] ^= 1;
        assertThatThrownBy(() -> protection.decrypt(owner, version, encrypted.nonce(), encrypted.ciphertext())).isInstanceOf(IllegalStateException.class);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"audit", "receipt", "session", "history", "credential", "account"})
    void persistenceFailuresRollBackIdentityCredentialsSessionsAndReceipts(String boundary) {
        String administrator = permanent(true);
        String admin = login(administrator, PASSWORD);
        String target = permanent(false);
        String active = login(target, PASSWORD);
        UUID targetId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, target);
        String hash = jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=?", String.class, targetId);
        var body = mutation(admin, target);
        long revision = ((Number) body.get("expectedRevision")).longValue();
        boolean identityChange = boundary.equals("history");
        String table = switch (boundary) {
            case "audit" -> "audit_event";
            case "receipt" -> "staff_mutation_receipt";
            case "history" -> "staff_identity_version";
            case "credential" -> "staff_credential";
            default -> "staff_account";
        };
        if (identityChange) {
            body.put("identity", identity());
        } else {
            body.put("temporaryPassword", TEMPORARY);
        }
        if (boundary.equals("session")) {
            jdbc.execute("CREATE FUNCTION test_f06_session_delete() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                    + "IF OLD.principal_name='" + targetId + "' THEN RAISE EXCEPTION 'Disposable persistence failure'; END IF; RETURN OLD; END $$");
            jdbc.execute("CREATE TRIGGER test_f06_delete BEFORE DELETE ON spring_session FOR EACH ROW EXECUTE FUNCTION test_f06_session_delete()");
        } else {
            String check = switch (boundary) {
                case "audit" -> "target_id<>'" + target + "' OR action<>'STAFF_RECOVERY_ISSUE'";
                case "receipt" -> "target_staff_id<>'" + target + "'";
                case "history", "credential" -> "staff_account_id<>'" + targetId + "'::uuid";
                default -> "id<>'" + targetId + "'::uuid";
            };
            jdbc.execute("ALTER TABLE " + table + " ADD CONSTRAINT test_f06_boundary CHECK(" + check + ") NOT VALID");
        }
        try {
            assertThat(write(identityChange ? "PUT" : "POST", "/accounts/" + target + (identityChange ? "/identity" : "/recovery"), admin, body).status()).isEqualTo(503);
            assertThat(jdbc.queryForObject("SELECT revision FROM staff_account WHERE id=?", Long.class, targetId)).isEqualTo(revision);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_identity_version WHERE staff_account_id=?", Integer.class, targetId)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=?", String.class, targetId)).isEqualTo(hash);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_mutation_receipt WHERE client_request_id=?::uuid", Integer.class, body.get("mutationId"))).isZero();
            assertThat(read("/auth/session", active).status()).isEqualTo(200);
        } finally {
            if (boundary.equals("session")) {
                jdbc.execute("DROP TRIGGER test_f06_delete ON spring_session");
                jdbc.execute("DROP FUNCTION test_f06_session_delete()");
            } else {
                jdbc.execute("ALTER TABLE " + table + " DROP CONSTRAINT test_f06_boundary");
            }
        }
    }
    @Test
    void currentIdentityOwnershipAndNewAccountIdentityAreDatabaseConstraints() {
        String first = permanent(false);
        String second = permanent(false);
        assertThatThrownBy(() -> jdbc.update("UPDATE staff_account SET current_identity_id=(SELECT current_identity_id FROM staff_account WHERE staff_id=?) WHERE staff_id=?",
                first, second)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO staff_account(state) VALUES ('ACTIVE')"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE staff_identity_version CASCADE"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
}
