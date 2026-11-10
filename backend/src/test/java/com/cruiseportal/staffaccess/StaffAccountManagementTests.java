package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffActor;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest
class StaffAccountManagementTests {
    private static final String PASSWORD = "Fictional permanent passphrase 97";
    private static final java.util.regex.Pattern GENERATED = java.util.regex.Pattern.compile("[A-HJKMNP-Z2-9]{5}(-[A-HJKMNP-Z2-9]{5}){3}");
    private final Map<String, String> temporaries = new java.util.concurrent.ConcurrentHashMap<>();
    private static final String REASON = "Fictional leave of absence";
    private static final String NEW_PASSWORD = "Fictional replacement passphrase 83";
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StaffAccountManagement accounts;
    @Autowired private StaffAccessService access;
    @Autowired private StaffIdentityProtection protection;
    @Autowired private Argon2PasswordEncoder encoder;
    @Autowired private ObjectMapper mapper;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private org.springframework.security.web.FilterChainProxy chain;
    @Autowired private javax.sql.DataSource dataSource;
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
        return new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID().toString(), "identity", identity));
    }
    private String temp(String staffId) {
        return temporaries.get(staffId);
    }
    private String recover(String admin, String target) {
        var result = write("POST", "/accounts/" + target + "/recovery", admin, mutation(admin, target));
        assertThat(result.status()).as(result.body().toString()).isEqualTo(200);
        temporaries.put(target, result.body().get("temporaryPassword").asString());
        return temp(target);
    }
    private String create(String admin, Map<String, Object> identity) {
        var result = write("POST", "/accounts", admin, createBody(identity));
        assertThat(result.status()).as(result.body().toString()).isEqualTo(201);
        temporaries.put(result.body().get("staffId").asString(), result.body().get("temporaryPassword").asString());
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
        assertThat(temp(id)).matches(GENERATED);
        String restricted = login(id, temp(id));
        assertThat(read("/auth/session", restricted).body().get("passwordChangeRequired").asBoolean()).isTrue();
        assertThat(read("/auth/session", restricted).body().has("fullName")).isFalse();
        assertThat(read("/accounts", restricted).body().get("code").asString()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
        assertThat(read("/audit/events", restricted).status()).isEqualTo(403);
        var change = write("POST", "/auth/password", restricted,
                Map.of("temporaryPassword", temp(id), "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD));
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
        assertThat(first.body().get("temporaryPassword").asString()).matches(GENERATED);
        assertThat(second.status()).isEqualTo(201);
        assertThat(second.body().has("temporaryPassword")).isFalse();
        assertThat(second.body().get("staffId")).isEqualTo(first.body().get("staffId"));
        assertThat(second.body().get("expiresAt")).isEqualTo(first.body().get("expiresAt"));
        body.put("identity", identity());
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
        disable.put("reason", REASON);
        assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(200);
        assertThat(read("/auth/session", first).status()).isEqualTo(401);
        assertThat(read("/auth/session", second).status()).isEqualTo(401);
        String issued = recover(admin, id);
        var unavailable = write("POST", "/auth/login", null, Map.of("staffId", id, "password", issued));
        assertThat(unavailable.status()).isEqualTo(401);
        var reactivate = mutation(admin, id);
        reactivate.put("state", "ACTIVE");
        assertThat(write("POST", "/accounts/" + id + "/status", admin, reactivate).status()).isEqualTo(400);
        reactivate.put("accessReviewed", true);
        assertThat(write("POST", "/accounts/" + id + "/status", admin, reactivate).status()).isEqualTo(200);
        String restricted = login(id, issued);
        String newer = recover(admin, id);
        assertThat(newer).isNotEqualTo(issued);
        assertThat(read("/auth/session", restricted).status()).isEqualTo(401);
        assertThat(write("POST", "/auth/login", null, Map.of("staffId", id, "password", issued)).status()).isEqualTo(401);
        var selfDisable = mutation(admin, administrator);
        selfDisable.put("state", "DISABLED");
        assertThat(write("POST", "/accounts/" + administrator + "/status", admin, selfDisable).status()).isEqualTo(403);
    }
    @Test
    void reactivationRejectsPasswordFieldsAndPreservesCredentialsThenPasswordIssueIsSeparate() {
        String admin = login(permanent(true), PASSWORD);
        for (boolean activated : List.of(true, false)) {
            String id = activated ? permanent(false) : create(admin, identity());
            var disable = mutation(admin, id);
            disable.put("state", "DISABLED");
            disable.put("reason", REASON);
            assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(200);
            UUID targetId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, id);
            var credential = jdbc.queryForMap("SELECT password_hash,kind,expires_at FROM staff_credential WHERE staff_account_id=?", targetId);
            var body = mutation(admin, id);
            body.put("state", activated ? "ACTIVE" : "PENDING_ACTIVATION");
            body.put("accessReviewed", true);
            for (Map<String, Object> extra : List.<Map<String, Object>>of(Map.of("resetPassword", true), Map.of("resetPassword", false),
                    Map.of("temporaryPassword", NEW_PASSWORD))) {
                var rejected = new LinkedHashMap<>(body);
                rejected.putAll(extra);
                rejected.put("mutationId", UUID.randomUUID().toString());
                assertThat(write("POST", "/accounts/" + id + "/status", admin, rejected).status()).isEqualTo(400);
            }
            assertThat(read("/accounts/" + id, admin).body().get("state").asString()).isEqualTo("DISABLED");
            var result = write("POST", "/accounts/" + id + "/status", admin, body);
            assertThat(result.status()).isEqualTo(200);
            assertThat(result.body().get("revision").asLong()).isEqualTo(((Number) body.get("expectedRevision")).longValue() + 1);
            assertThat(result.body().get("expiresAt").isNull()).isTrue();
            assertThat(result.body().has("temporaryPassword")).isFalse();
            assertThat(jdbc.queryForMap("SELECT password_hash,kind,expires_at FROM staff_credential WHERE staff_account_id=?", targetId)).isEqualTo(credential);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE target_id=? AND action='STAFF_RECOVERY_ISSUE'", Integer.class, id)).isZero();
            String previous = activated ? PASSWORD : temp(id);
            String issued = recover(admin, id);
            assertThat(write("POST", "/auth/login", null, Map.of("staffId", id, "password", previous)).status()).isEqualTo(401);
            assertThat(read("/auth/session", login(id, issued)).body().get("passwordChangeRequired").asBoolean()).isTrue();
        }
    }
    @Test
    void generatedPasswordsAreRandomShapedAndNeverStoredOrAudited() {
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int n = 0; n < 2000; n++) {
            String value = protection.generateTemporaryPassword();
            assertThat(value).matches(GENERATED).hasSize(23);
            protection.password(value);
            assertThat(seen.add(value)).isTrue();
        }
        String admin = login(permanent(true), PASSWORD);
        String id = create(admin, identity());
        String created = temp(id);
        String reset = recover(admin, id);
        for (String password : List.of(created, reset)) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_mutation_receipt r WHERE r::text LIKE '%' || ? || '%'", Integer.class, password)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event a WHERE a::text LIKE '%' || ? || '%'", Integer.class, password)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_credential c WHERE c::text LIKE '%' || ? || '%'", Integer.class, password)).isZero();
        }
        assertThat(jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", String.class, id))
                .startsWith("$argon2id$");
        assertThat(jdbc.queryForObject("SELECT kind FROM staff_credential WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", String.class, id)).isEqualTo("TEMPORARY");
        var expiry = jdbc.queryForObject("SELECT expires_at FROM staff_credential WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", java.sql.Timestamp.class, id).toInstant();
        assertThat(expiry).isBetween(java.time.Instant.now().plusSeconds(86300), java.time.Instant.now().plusSeconds(86410));
    }
    @Test
    void clientSuppliedTemporaryPasswordsAreRejectedOnCreationAndRecovery() {
        String admin = login(permanent(true), PASSWORD);
        int before = jdbc.queryForObject("SELECT count(*) FROM staff_account", Integer.class);
        var creation = createBody(identity());
        creation.put("temporaryPassword", NEW_PASSWORD);
        assertThat(write("POST", "/accounts", admin, creation).status()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_account", Integer.class)).isEqualTo(before);
        String id = create(admin, identity());
        String current = jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", String.class, id);
        var recovery = mutation(admin, id);
        recovery.put("temporaryPassword", NEW_PASSWORD);
        assertThat(write("POST", "/accounts/" + id + "/recovery", admin, recovery).status()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", String.class, id)).isEqualTo(current);
    }
    @Test
    void administratorsCannotResetTheirOwnAccountButAnotherAdministratorCan() {
        String first = permanent(true);
        String second = permanent(true);
        String firstSession = login(first, PASSWORD);
        String secondSession = login(second, PASSWORD);
        var own = mutation(firstSession, first);
        String hash = jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", String.class, first);
        var denied = write("POST", "/accounts/" + first + "/recovery", firstSession, own);
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.body().get("code").asString()).isEqualTo("ACCESS_DENIED");
        assertThat(jdbc.queryForObject("SELECT password_hash FROM staff_credential WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", String.class, first)).isEqualTo(hash);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE target_id=? AND action='STAFF_RECOVERY_ISSUE' AND outcome='DENIED'", Integer.class, first)).isEqualTo(1);
        assertThat(read("/auth/session", firstSession).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_mutation_receipt WHERE client_request_id=?::uuid", Integer.class, own.get("mutationId"))).isZero();
        var ownDisable = mutation(firstSession, first);
        ownDisable.put("state", "DISABLED");
        assertThat(write("POST", "/accounts/" + first + "/status", firstSession, ownDisable).status()).isEqualTo(403);
        recover(secondSession, first);
        assertThat(read("/auth/session", firstSession).status()).isEqualTo(401);
    }
    @Test
    void localPasswordResetReplacesTheCredentialRevokesSessionsAndWritesOneNullActorAudit() throws Exception {
        String id = permanent(true);
        String session = login(id, PASSWORD);
        long revision = jdbc.queryForObject("SELECT revision FROM staff_account WHERE staff_id=?", Long.class, id);
        String password;
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            password = StaffFixtureSupport.resetPassword(connection, id);
            connection.commit();
        }
        assertThat(password).matches(GENERATED);
        assertThat(read("/auth/session", session).status()).isEqualTo(401);
        assertThat(write("POST", "/auth/login", null, Map.of("staffId", id, "password", PASSWORD)).status()).isEqualTo(401);
        assertThat(read("/auth/session", login(id, password)).body().get("passwordChangeRequired").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("SELECT revision FROM staff_account WHERE staff_id=?", Long.class, id)).isEqualTo(revision + 1);
        var audit = jdbc.queryForList("SELECT actor_account_id,outcome,reason_code FROM audit_event WHERE target_id=? AND action='STAFF_LOCAL_PASSWORD_RESET'", id);
        assertThat(audit).hasSize(1);
        assertThat(audit.getFirst().get("actor_account_id")).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event a WHERE a::text LIKE '%' || ? || '%'", Integer.class, password)).isZero();
        jdbc.update("UPDATE staff_account SET state='DISABLED' WHERE staff_id=?", id);
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            StaffFixtureSupport.resetPassword(connection, id);
            connection.commit();
        }
        assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE staff_id=?", String.class, id)).isEqualTo("DISABLED");
        for (String rejected : List.of("STAFF-999998")) {
            try (var connection = dataSource.getConnection()) {
                assertThatThrownBy(() -> StaffFixtureSupport.resetPassword(connection, rejected)).isInstanceOf(IllegalArgumentException.class);
            }
        }
        jdbc.update("UPDATE staff_account SET state='ARCHIVED' WHERE staff_id=?", id);
        try (var connection = dataSource.getConnection()) {
            assertThatThrownBy(() -> StaffFixtureSupport.resetPassword(connection, id)).isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test
    void pendingReactivationDoesNotActivateAndArchiveIsRejected() {
        String admin = login(permanent(true), PASSWORD);
        String id = create(admin, identity());
        var disable = mutation(admin, id);
        disable.put("state", "DISABLED");
        disable.put("reason", REASON);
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
        String temporary = temp(id);
        String restricted = login(id, temporary);
        for (String password : List.of("short", temporary, "é".repeat(129))) {
            var invalid = write("POST", "/auth/password", restricted,
                    Map.of("temporaryPassword", temporary, "newPassword", password, "confirmPassword", password));
            assertThat(invalid.status()).isEqualTo(400);
            assertThat(invalid.body().get("fields").get(0).asString()).isEqualTo("newPassword");
        }
        var mismatch = write("POST", "/auth/password", restricted,
                Map.of("temporaryPassword", temporary, "newPassword", NEW_PASSWORD, "confirmPassword", "Different fictional password 99"));
        assertThat(mismatch.status()).isEqualTo(400);
        assertThat(mismatch.body().get("fields").get(0).asString()).isEqualTo("confirmPassword");
        jdbc.update("UPDATE staff_credential SET expires_at=clock_timestamp() WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", id);
        assertThat(write("POST", "/auth/password", restricted,
                Map.of("temporaryPassword", temporary, "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD)).status()).isEqualTo(401);
        assertThat(write("POST", "/auth/login", null, Map.of("staffId", id, "password", temporary)).body().get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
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
        String restricted = login(id, temp(id));
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT test_f06_password CHECK(action<>'STAFF_PASSWORD_CHANGE') NOT VALID");
        try {
            assertThat(write("POST", "/auth/password", restricted,
                    Map.of("temporaryPassword", temp(id), "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD)).status()).isEqualTo(503);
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
        disableB.put("reason", REASON);
        var disableA = mutation(second, a);
        disableA.put("state", "DISABLED");
        disableA.put("reason", REASON);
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
    private static Map<String, JsonNode> byField(JsonNode changes) {
        var result = new LinkedHashMap<String, JsonNode>();
        changes.forEach(change -> result.put(change.get("field").asString(), change));
        return result;
    }
    @Test
    void detailShowsSignInStatusForEveryCredentialConditionAndSignedInNow() {
        String admin = login(permanent(true), PASSWORD);
        String id = create(admin, identity());
        var pending = read("/accounts/" + id, admin).body();
        assertThat(pending.get("signInStatus").asString()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
        assertThat(pending.get("signedInNow").asBoolean()).isFalse();
        assertThat(pending.get("temporaryPasswordExpiresAt").isNull()).isFalse();
        assertThat(pending.get("lastSignInAt").isNull()).isTrue();
        String restricted = login(id, temp(id));
        assertThat(read("/accounts/" + id, admin).body().get("signedInNow").asBoolean()).isTrue();
        assertThat(read("/accounts/" + id, admin).body().get("lastSignInAt").isNull()).isFalse();
        UUID targetId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, id);
        // One second before expiry and exactly at expiry.
        jdbc.update("UPDATE staff_credential SET expires_at=clock_timestamp()+interval '1 hour' WHERE staff_account_id=?", targetId);
        assertThat(read("/accounts/" + id, admin).body().get("signInStatus").asString()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
        jdbc.update("UPDATE staff_credential SET expires_at=clock_timestamp() WHERE staff_account_id=?", targetId);
        var expired = read("/accounts/" + id, admin).body();
        assertThat(expired.get("signInStatus").asString()).isEqualTo("TEMPORARY_PASSWORD_EXPIRED");
        assertThat(expired.get("temporaryPasswordExpiresAt").isNull()).isFalse();
        jdbc.update("UPDATE spring_session SET expiry_time=(extract(epoch FROM clock_timestamp())*1000)::bigint WHERE principal_name=?", targetId.toString());
        assertThat(read("/accounts/" + id, admin).body().get("signedInNow").asBoolean()).isFalse();
        // A disabled account is blocked even when its temporary password also expired.
        var disable = mutation(admin, id);
        disable.put("state", "DISABLED");
        disable.put("reason", REASON);
        assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(200);
        var disabled = read("/accounts/" + id, admin).body();
        assertThat(disabled.get("signInStatus").asString()).isEqualTo("BLOCKED");
        assertThat(disabled.get("signedInNow").asBoolean()).isFalse();
        assertThat(disabled.toString()).doesNotContain("sessionId", "STAFF_SESSION");
        String permanentId = permanent(false);
        var permanentDetail = read("/accounts/" + permanentId, admin).body();
        assertThat(permanentDetail.get("signInStatus").asString()).isEqualTo("CAN_SIGN_IN");
        assertThat(permanentDetail.get("temporaryPasswordExpiresAt").isNull()).isTrue();
        assertThat(restricted).isNotBlank();
    }
    @Test
    void signedInNowDoesNotChangeTheSessionExpiry() {
        String admin = login(permanent(true), PASSWORD);
        String id = permanent(false);
        login(id, PASSWORD);
        UUID targetId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, id);
        var before = jdbc.queryForMap("SELECT last_access_time,expiry_time FROM spring_session WHERE principal_name=?", targetId.toString());
        assertThat(read("/accounts/" + id, admin).body().get("signedInNow").asBoolean()).isTrue();
        assertThat(jdbc.queryForMap("SELECT last_access_time,expiry_time FROM spring_session WHERE principal_name=?", targetId.toString())).isEqualTo(before);
    }
    @Test
    void detailShowsCreatorLastSignInAndMissingValuesWithoutAuditReadPermission() {
        String administrator = permanent(true);
        String admin = login(administrator, PASSWORD);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_admin_permission WHERE permission='audit.read' AND staff_account_id="
                + "(SELECT id FROM staff_account WHERE staff_id=?)", Integer.class, administrator)).isZero();
        String id = create(admin, identity());
        var created = read("/accounts/" + id, admin).body();
        assertThat(created.get("createdBy").asString()).isEqualTo(administrator);
        assertThat(created.get("createdAt").asString()).isNotBlank();
        assertThat(created.get("lastSignInAt").isNull()).isTrue();
        // Failed attempts do not count as a sign-in.
        assertThat(write("POST", "/auth/login", null, Map.of("staffId", id, "password", "Fictional wrong passphrase 11")).status()).isEqualTo(401);
        assertThat(read("/accounts/" + id, admin).body().get("lastSignInAt").isNull()).isTrue();
        login(id, temp(id));
        assertThat(read("/accounts/" + id, admin).body().get("lastSignInAt").isNull()).isFalse();
        // An account loaded without a creation event shows no creator.
        var unrecorded = read("/accounts/" + permanent(false), admin).body();
        assertThat(unrecorded.get("createdBy").isNull()).isTrue();
        assertThat(unrecorded.get("lastSignInAt").isNull()).isTrue();
        // Staff without account management receive no detail.
        String ordinary = login(permanent(false), PASSWORD);
        assertThat(read("/accounts/" + id, ordinary).status()).isEqualTo(403);
    }
    @Test
    void disableRequiresAValidReasonAndRecordsTheLastStatusChange() {
        String administrator = permanent(true);
        String admin = login(administrator, PASSWORD);
        String id = permanent(false);
        assertThat(read("/accounts/" + id, admin).body().get("lastStatusChange").isNull()).isTrue();
        String tooLong = "x".repeat(501);
        for (Object invalid : new Object[] {null, "", "   ", tooLong, "line\nbreak", "tab\there", 7}) {
            var body = mutation(admin, id);
            body.put("state", "DISABLED");
            if (invalid != null) {
                body.put("reason", invalid);
            }
            var rejected = write("POST", "/accounts/" + id + "/status", admin, body);
            assertThat(rejected.status()).as(String.valueOf(invalid)).isEqualTo(400);
            assertThat(rejected.body().get("fields").get(0).asString()).isEqualTo("reason");
        }
        var disable = mutation(admin, id);
        disable.put("state", "DISABLED");
        disable.put("reason", " " + "é".repeat(498) + " ");
        assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(200);
        var last = read("/accounts/" + id, admin).body().get("lastStatusChange");
        assertThat(last.get("fromState").asString()).isEqualTo("ACTIVE");
        assertThat(last.get("toState").asString()).isEqualTo("DISABLED");
        assertThat(last.get("reason").asString()).isEqualTo(" " + "é".repeat(498) + " ");
        assertThat(last.get("changedBy").asString()).isEqualTo(administrator);
        var reactivate = mutation(admin, id);
        reactivate.put("state", "ACTIVE");
        reactivate.put("accessReviewed", true);
        reactivate.put("reason", REASON);
        assertThat(write("POST", "/accounts/" + id + "/status", admin, reactivate).status()).isEqualTo(400);
        reactivate.remove("reason");
        assertThat(write("POST", "/accounts/" + id + "/status", admin, reactivate).status()).isEqualTo(200);
        var after = read("/accounts/" + id, admin).body().get("lastStatusChange");
        assertThat(after.get("toState").asString()).isEqualTo("ACTIVE");
        assertThat(after.get("reason").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_status_change WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)",
                Integer.class, id)).isEqualTo(2);
    }
    @Test
    void ownAccountDisableStillReturnsForbiddenBeforeReasonValidation() {
        String administrator = permanent(true);
        String admin = login(administrator, PASSWORD);
        var body = mutation(admin, administrator);
        body.put("state", "DISABLED");
        assertThat(write("POST", "/accounts/" + administrator + "/status", admin, body).status()).isEqualTo(403);
        body.put("mutationId", UUID.randomUUID().toString());
        body.put("reason", REASON);
        assertThat(write("POST", "/accounts/" + administrator + "/status", admin, body).status()).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_status_change WHERE changed_by=(SELECT id FROM staff_account WHERE staff_id=?)",
                Integer.class, administrator)).isZero();
    }
    @Test
    void reasonStaysOutOfAuditReceiptsAndRetriesCompareTheReason() {
        String admin = login(permanent(true), PASSWORD);
        String id = permanent(false);
        String secret = "Fictional private reason " + UUID.randomUUID();
        var disable = mutation(admin, id);
        disable.put("state", "DISABLED");
        disable.put("reason", secret);
        var first = write("POST", "/accounts/" + id + "/status", admin, disable);
        var retry = write("POST", "/accounts/" + id + "/status", admin, disable);
        assertThat(first.status()).isEqualTo(200);
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(first.body().toString()).doesNotContain(secret);
        disable.put("reason", secret + " changed");
        assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).body().get("code").asString()).isEqualTo("REQUEST_ID_REUSED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_status_change WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)",
                Integer.class, id)).isEqualTo(1);
        for (String table : List.of("audit_event", "staff_mutation_receipt")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table + " t WHERE t::text LIKE ?", Integer.class, "%" + secret + "%")).as(table).isZero();
        }
    }
    @Test
    void statusRowsAreImmutableAndConstrainedByTransition() {
        String admin = permanent(true);
        String id = permanent(false);
        UUID adminId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, admin);
        UUID targetId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, id);
        String insert = "INSERT INTO staff_status_change(staff_account_id,from_state,to_state,reason,changed_by) VALUES (?,?,?,?,?)";
        for (Object[] invalid : new Object[][] {{"ACTIVE", "DISABLED", null}, {"ACTIVE", "DISABLED", ""}, {"ACTIVE", "DISABLED", "  "},
                {"ACTIVE", "DISABLED", "x".repeat(501)}, {"ACTIVE", "DISABLED", "a\nb"}, {"DISABLED", "ACTIVE", "reason"},
                {"ACTIVE", "ARCHIVED", null}, {"ACTIVE", "PENDING_ACTIVATION", null}}) {
            assertThatThrownBy(() -> jdbc.update(insert, targetId, invalid[0], invalid[1], invalid[2], adminId)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
        jdbc.update(insert, targetId, "ACTIVE", "DISABLED", "Fictional reason", adminId);
        assertThatThrownBy(() -> jdbc.update("UPDATE staff_status_change SET reason='Changed'")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM staff_status_change")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE staff_status_change")).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    @Test
    void statusRowFailureRollsBackStateRevisionSessionsAndReceipt() {
        String admin = login(permanent(true), PASSWORD);
        String id = permanent(false);
        String active = login(id, PASSWORD);
        UUID targetId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, id);
        var disable = mutation(admin, id);
        disable.put("state", "DISABLED");
        disable.put("reason", REASON);
        jdbc.execute("ALTER TABLE staff_status_change ADD CONSTRAINT test_f062_boundary CHECK(staff_account_id<>'" + targetId + "'::uuid) NOT VALID");
        try {
            assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(503);
            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE id=?", String.class, targetId)).isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject("SELECT revision FROM staff_account WHERE id=?", Long.class, targetId)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_mutation_receipt WHERE client_request_id=?::uuid", Integer.class, disable.get("mutationId"))).isZero();
            assertThat(read("/auth/session", active).status()).isEqualTo(200);
        } finally {
            jdbc.execute("ALTER TABLE staff_status_change DROP CONSTRAINT test_f062_boundary");
        }
    }
    @Test
    void identityTimelineListsOnlyChangedFieldsAcrossVersionsAndPageBoundaries() {
        String admin = login(permanent(true), PASSWORD);
        var original = identity();
        String id = create(admin, original);
        var second = new LinkedHashMap<>(original);
        second.put("fullName", original.get("fullName") + " Renamed");
        var update = mutation(admin, id);
        update.put("identity", second);
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, update).status()).isEqualTo(200);
        var third = new LinkedHashMap<>(second);
        third.put("documentType", "NATIONAL_ID");
        third.put("expirationDate", null);
        var again = mutation(admin, id);
        again.put("identity", third);
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, again).status()).isEqualTo(200);
        var restore = mutation(admin, id);
        restore.put("identity", original);
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, restore).status()).isEqualTo(200);
        var history = read("/accounts/" + id + "/identity-history", admin).body().get("items");
        assertThat(history.size()).isEqualTo(4);
        assertThat(history.get(0).get("version").asLong()).isEqualTo(4);
        var restored = byField(history.get(0).get("changes"));
        assertThat(restored.keySet()).containsExactly("fullName", "documentType", "expirationDate");
        assertThat(restored.get("documentType").get("before").asString()).isEqualTo("NATIONAL_ID");
        assertThat(restored.get("documentType").get("after").asString()).isEqualTo("PASSPORT");
        assertThat(restored.get("expirationDate").get("before").isNull()).isTrue();
        assertThat(restored.get("expirationDate").get("after").asString()).isEqualTo("2030-12-31");
        var removal = byField(history.get(1).get("changes"));
        assertThat(removal.keySet()).containsExactly("documentType", "expirationDate");
        assertThat(removal.get("expirationDate").get("before").asString()).isEqualTo("2030-12-31");
        assertThat(removal.get("expirationDate").get("after").isNull()).isTrue();
        assertThat(byField(history.get(2).get("changes")).keySet()).containsExactly("fullName");
        var initial = byField(history.get(3).get("changes"));
        assertThat(initial.keySet()).containsExactly(StaffIdentityProtection.FIELDS);
        initial.values().forEach(change -> assertThat(change.get("before").isNull()).isTrue());
        // The older version for the last item of a page is read from the next page.
        var firstPage = read("/accounts/" + id + "/identity-history", admin).body();
        var small = request("GET", "/accounts/" + id + "/identity-history", admin, null, Map.of("limit", "2")).body();
        assertThat(small.get("items").size()).isEqualTo(2);
        assertThat(byField(small.get("items").get(1).get("changes")).keySet()).containsExactly("documentType", "expirationDate");
        var next = request("GET", "/accounts/" + id + "/identity-history", admin, null, Map.of("limit", "2", "before", small.get("nextCursor").asString())).body();
        assertThat(byField(next.get("items").get(0).get("changes")).keySet()).containsExactly("fullName");
        assertThat(firstPage.get("nextCursor").isNull()).isTrue();
        // An unchanged save adds no entry.
        var unchanged = mutation(admin, id);
        unchanged.put("identity", original);
        assertThat(write("PUT", "/accounts/" + id + "/identity", admin, unchanged).status()).isEqualTo(200);
        assertThat(read("/accounts/" + id + "/identity-history", admin).body().get("items").size()).isEqualTo(4);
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

    private Response search(String cookie, Map<String, Object> body) {
        return write("POST", "/accounts/search", cookie, new LinkedHashMap<>(body));
    }
    private List<String> found(Response response) {
        assertThat(response.status()).as(String.valueOf(response.body())).isEqualTo(200);
        var ids = new java.util.ArrayList<String>();
        response.body().get("items").forEach(item -> ids.add(item.get("staffId").asString()));
        return ids;
    }
    private static String marker() {
        return "ZQ" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
    }
    private String named(String admin, String name) {
        var identity = identity();
        identity.put("fullName", name);
        return create(admin, identity);
    }
    private void disable(String admin, String id) {
        var disable = mutation(admin, id);
        disable.put("state", "DISABLED");
        disable.put("reason", REASON);
        assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(200);
    }
    @Test
    void searchMatchesNamesAndStaffIdsWithoutRegardToCaseOrSpacingButKeepsAccents() {
        String admin = login(permanent(true), PASSWORD);
        String marker = marker();
        String alpha = named(admin, marker + " Alpha  Quentin");
        String accent = named(admin, "José " + marker);
        String other = named(admin, "Other " + marker);
        assertThat(found(search(admin, Map.of("q", marker.toLowerCase())))).containsExactlyInAnyOrder(alpha, accent, other);
        assertThat(found(search(admin, Map.of("q", "  " + marker.toLowerCase() + "   ALPHA quentin  ")))).containsExactly(alpha);
        assertThat(found(search(admin, Map.of("q", "lpha")))).contains(alpha);
        assertThat(found(search(admin, Map.of("q", "jose " + marker)))).isEmpty();
        assertThat(found(search(admin, Map.of("q", "JOSÉ " + marker)))).containsExactly(accent);
        assertThat(found(search(admin, Map.of("q", alpha.toLowerCase())))).contains(alpha);
        assertThat(found(search(admin, Map.of("q", alpha.substring(alpha.length() - 4))))).contains(alpha);
        var none = search(admin, Map.of("q", marker + "NOMATCH"));
        assertThat(found(none)).isEmpty();
        assertThat(none.body().get("nextCursor").isNull()).isTrue();
        // The unfiltered list needs no body and still returns a page.
        assertThat(search(admin, Map.of()).body().get("items").size()).isPositive();
    }
    @Test
    void searchRejectsInvalidInputWithFieldNamesOnlyAndChecksAccessFirst() {
        String admin = login(permanent(true), PASSWORD);
        var nullText = new LinkedHashMap<String, Object>();
        nullText.put("q", null);
        for (var invalid : List.<Map<String, Object>>of(Map.of("q", ""), Map.of("q", "   "), Map.of("q", "x".repeat(101)),
                Map.of("q", "bad\u0007text"), Map.of("q", 5), nullText)) {
            var response = search(admin, invalid);
            assertThat(response.status()).as(invalid.toString()).isEqualTo(400);
            assertThat(response.body().get("code").asString()).isEqualTo("INVALID_REQUEST");
            assertThat(response.body().get("fields").toString()).isEqualTo("[\"q\"]");
            // The random request ID is hexadecimal and can contain "bad", so check every other field.
            var withoutRequestId = response.body().deepCopy();
            ((ObjectNode) withoutRequestId).remove("requestId");
            assertThat(withoutRequestId.toString()).doesNotContain("xxxx", "bad");
        }
        assertThat(search(admin, Map.of("q", "x".repeat(100))).status()).isEqualTo(200);
        assertThat(search(admin, Map.of("q", "é".repeat(100))).status()).isEqualTo(200);
        for (var invalid : List.<Map.Entry<String, Object>>of(Map.entry("state", "BOGUS"), Map.entry("state", "active"), Map.entry("state", 5),
                Map.entry("attention", "yes"), Map.entry("before", "not-a-uuid"), Map.entry("before", 5), Map.entry("limit", 0),
                Map.entry("limit", 101), Map.entry("limit", "5"), Map.entry("limit", 1.5))) {
            var response = search(admin, Map.of(invalid.getKey(), invalid.getValue()));
            assertThat(response.status()).as(invalid.toString()).isEqualTo(400);
            assertThat(response.body().get("fields").toString()).isEqualTo("[\"" + invalid.getKey() + "\"]");
            assertThat(response.body().toString()).doesNotContain("BOGUS", "not-a-uuid");
        }
        // Authorization comes before validation. Other callers get the usual rejections.
        String ordinary = login(permanent(false), PASSWORD);
        var denied = search(ordinary, Map.of("q", ""));
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.body().get("code").asString()).isEqualTo("ACCESS_DENIED");
        assertThat(write("POST", "/accounts/search", null, Map.of()).status()).isEqualTo(401);
        assertThat(request("POST", "/accounts/search", admin, null, Map.of()).status()).isEqualTo(403);
        assertThat(read("/accounts/search", admin).status()).isEqualTo(400);
        String pending = create(admin, identity());
        String restricted = login(pending, temp(pending));
        var blocked = search(restricted, Map.of());
        assertThat(blocked.status()).isEqualTo(403);
        assertThat(blocked.body().get("code").asString()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
    }
    @Test
    void statusFilterSeparatesStatesAndOffersArchivedOnlyOnRequest() {
        String admin = login(permanent(true), PASSWORD);
        String marker = marker();
        String pending = named(admin, marker + " One");
        String disabled = named(admin, marker + " Two");
        String archived = named(admin, marker + " Three");
        disable(admin, disabled);
        jdbc.update("UPDATE staff_account SET state='ARCHIVED' WHERE staff_id=?", archived);
        assertThat(found(search(admin, Map.of("q", marker, "state", "PENDING_ACTIVATION")))).containsExactly(pending);
        assertThat(found(search(admin, Map.of("q", marker, "state", "DISABLED")))).containsExactly(disabled);
        assertThat(found(search(admin, Map.of("q", marker, "state", "ARCHIVED")))).containsExactly(archived);
        assertThat(found(search(admin, Map.of("q", marker, "state", "ACTIVE")))).isEmpty();
        assertThat(found(search(admin, Map.of("q", marker)))).containsExactlyInAnyOrder(pending, disabled);
        assertThat(found(search(admin, Map.of("state", "ARCHIVED")))).contains(archived).doesNotContain(pending, disabled);
        var plain = request("GET", "/accounts", admin, null, Map.of("limit", "100")).body().get("items");
        plain.forEach(item -> assertThat(item.get("state").asString()).isNotEqualTo("ARCHIVED"));
        // Archived accounts never carry attention reasons.
        jdbc.update("UPDATE staff_credential SET expires_at=clock_timestamp() WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", archived);
        assertThat(found(search(admin, Map.of("q", marker, "state", "ARCHIVED", "attention", true)))).isEmpty();
        assertThat(search(admin, Map.of("q", marker, "state", "ARCHIVED")).body().get("items").get(0).get("attention").size()).isZero();
    }
    @Test
    void attentionListsExpiredTemporaryPasswordsAndExpiringDocumentsForLiveAccountsOnly() {
        String admin = login(permanent(true), PASSWORD);
        String marker = marker();
        LocalDate today = protection.today();
        java.util.function.BiFunction<String, String, String> document = (label, date) -> {
            var identity = identity();
            identity.put("fullName", marker + " " + label);
            identity.put("expirationDate", date);
            return create(admin, identity);
        };
        String expiredDocument = document.apply("Expired", today.minusDays(1).toString());
        String onToday = document.apply("Today", today.toString());
        String lastDay = document.apply("Last", today.plusMonths(3).toString());
        String dayAfter = document.apply("After", today.plusMonths(3).plusDays(1).toString());
        var national = identity();
        national.put("fullName", marker + " National");
        national.put("documentType", "NATIONAL_ID");
        national.put("expirationDate", null);
        String nonExpiring = create(admin, national);
        String expiredPassword = named(admin, marker + " Password");
        String freshPassword = named(admin, marker + " Fresh");
        String both = document.apply("Both", today.minusDays(5).toString());
        String disabled = document.apply("Disabled", today.minusDays(5).toString());
        disable(admin, disabled);
        for (String id : List.of(expiredPassword, both, disabled)) {
            // The expiry time is exactly the database clock time, which counts as expired.
            jdbc.update("UPDATE staff_credential SET expires_at=clock_timestamp() WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", id);
        }
        jdbc.update("UPDATE staff_credential SET expires_at=clock_timestamp()+interval '1 hour' WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", freshPassword);
        var everyone = search(admin, Map.of("q", marker)).body().get("items");
        var reasons = new java.util.HashMap<String, List<String>>();
        everyone.forEach(item -> {
            var codes = new java.util.ArrayList<String>();
            item.get("attention").forEach(code -> codes.add(code.asString()));
            reasons.put(item.get("staffId").asString(), codes);
        });
        assertThat(reasons).hasSize(9);
        assertThat(reasons.get(expiredDocument)).containsExactly("DOCUMENT_EXPIRED");
        assertThat(reasons.get(onToday)).containsExactly("DOCUMENT_EXPIRING");
        assertThat(reasons.get(lastDay)).containsExactly("DOCUMENT_EXPIRING");
        assertThat(reasons.get(dayAfter)).isEmpty();
        assertThat(reasons.get(nonExpiring)).isEmpty();
        assertThat(reasons.get(expiredPassword)).containsExactly("TEMPORARY_PASSWORD_EXPIRED");
        assertThat(reasons.get(freshPassword)).isEmpty();
        assertThat(reasons.get(both)).containsExactly("TEMPORARY_PASSWORD_EXPIRED", "DOCUMENT_EXPIRED");
        assertThat(reasons.get(disabled)).isEmpty();
        assertThat(found(search(admin, Map.of("q", marker, "attention", true))))
                .containsExactlyInAnyOrder(expiredDocument, onToday, lastDay, expiredPassword, both);
        assertThat(found(search(admin, Map.of("q", marker, "attention", false)))).hasSize(9);
        // The filters combine with all conditions required.
        assertThat(found(search(admin, Map.of("q", marker + " Both", "attention", true, "state", "PENDING_ACTIVATION")))).containsExactly(both);
        assertThat(found(search(admin, Map.of("q", marker, "attention", true, "state", "DISABLED")))).isEmpty();
        // An active account after a reset also needs attention once the temporary password expires.
        String active = permanent(false);
        recover(admin, active);
        jdbc.update("UPDATE staff_credential SET expires_at=clock_timestamp() WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", active);
        assertThat(found(search(admin, Map.of("q", active, "attention", true)))).containsExactly(active);
        // The plain list reports the same reasons.
        assertThat(read("/accounts", admin).body().get("items").get(0).has("attention")).isTrue();
    }
    @Test
    void attentionReasonsUseTheShipLocalDateAndCalendarMonthWindow() {
        LocalDate reference = LocalDate.of(2026, 11, 30);
        java.util.function.Function<String, List<String>> reasons = date -> StaffAccountManagement.attention("ACTIVE", false,
                mapper.valueToTree(Map.of("expirationDate", date)), reference);
        assertThat(reasons.apply("2026-11-29")).containsExactly("DOCUMENT_EXPIRED");
        assertThat(reasons.apply("2026-11-30")).containsExactly("DOCUMENT_EXPIRING");
        assertThat(reasons.apply("2027-02-28")).containsExactly("DOCUMENT_EXPIRING");
        assertThat(reasons.apply("2027-03-01")).isEmpty();
        assertThat(StaffAccountManagement.attention("PENDING_ACTIVATION", false, mapper.valueToTree(Map.of("expirationDate", "2026-01-01")), reference))
                .containsExactly("DOCUMENT_EXPIRED");
        for (String state : List.of("DISABLED", "ARCHIVED")) {
            assertThat(StaffAccountManagement.attention(state, true, mapper.valueToTree(Map.of("expirationDate", "2026-01-01")), reference)).isEmpty();
        }
        assertThat(StaffAccountManagement.attention("ACTIVE", false, mapper.valueToTree(Map.of("fullName", "No document date")), reference)).isEmpty();
        assertThat(StaffAccountManagement.attention("ACTIVE", false, null, reference)).isEmpty();
    }
    @Test
    void filteredPagesReturnEveryMatchOnceInDescendingOrderAndEndWithoutACursor() {
        String admin = login(permanent(true), PASSWORD);
        String marker = marker();
        var expected = new java.util.ArrayList<String>();
        for (int index = 0; index < 5; index++) {
            expected.addFirst(named(admin, marker + " Match " + index));
            named(admin, "Skipped " + index + " " + UUID.randomUUID());
        }
        for (int limit : new int[] {1, 2, 4}) {
            var seen = new java.util.ArrayList<String>();
            String cursor = null;
            int pages = 0;
            do {
                var body = new LinkedHashMap<String, Object>(Map.of("q", marker, "limit", limit));
                if (cursor != null) {
                    body.put("before", cursor);
                }
                var page = search(admin, body);
                seen.addAll(found(page));
                cursor = page.body().get("nextCursor").isNull() ? null : page.body().get("nextCursor").asString();
                pages++;
                assertThat(pages).isLessThan(10);
            } while (cursor != null);
            assertThat(seen).as("limit " + limit).isEqualTo(expected);
            assertThat(pages).isEqualTo((int) Math.ceil(5.0 / limit));
        }
        // A page that holds exactly the limit has no cursor.
        var exact = search(admin, Map.of("q", marker, "limit", 5));
        assertThat(found(exact)).isEqualTo(expected);
        assertThat(exact.body().get("nextCursor").isNull()).isTrue();
    }
    @Test
    void searchIsAuditedWithoutTheSearchTextAndChangesNothing() {
        String administrator = permanent(true);
        String admin = login(administrator, PASSWORD);
        String marker = marker();
        var identity = identity();
        identity.put("fullName", marker + " Audit");
        String id = create(admin, identity);
        var before = jdbc.queryForMap("SELECT revision,state FROM staff_account WHERE staff_id=?", id);
        int receipts = jdbc.queryForObject("SELECT count(*) FROM staff_mutation_receipt", Integer.class);
        int events = jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='STAFF_ACCOUNT_LIST_READ' AND actor_staff_id=? AND outcome='SUCCESS'",
                Integer.class, administrator);
        var response = search(admin, Map.of("q", marker, "state", "PENDING_ACTIVATION", "attention", false));
        assertThat(found(response)).containsExactly(id);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='STAFF_ACCOUNT_LIST_READ' AND actor_staff_id=? AND outcome='SUCCESS'",
                Integer.class, administrator)).isEqualTo(events + 1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event a WHERE a::text LIKE '%' || ? || '%'", Integer.class, marker)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_mutation_receipt", Integer.class)).isEqualTo(receipts);
        assertThat(jdbc.queryForMap("SELECT revision,state FROM staff_account WHERE staff_id=?", id)).isEqualTo(before);
        var text = response.body().toString();
        assertThat(text).doesNotContain(identity.get("documentNumber").toString(), "1990-01-01", "2030-12-31", "dateOfBirth", "expirationDate", "documentNumber");
        String ordinaryId = permanent(false);
        String ordinary = login(ordinaryId, PASSWORD);
        assertThat(search(ordinary, Map.of("q", marker)).status()).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='STAFF_ACCOUNT_LIST_READ' AND actor_staff_id=? AND outcome='DENIED' AND target_id IS NULL",
                Integer.class, ordinaryId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event a WHERE a::text LIKE '%' || ? || '%'", Integer.class, marker)).isZero();
    }
    @Test
    void listItemsShowTheLatestSuccessfulSignInOnlyAndAddNoAuditEvent() {
        String administrator = permanent(true);
        String admin = login(administrator, PASSWORD);
        String marker = marker();
        String never = named(admin, marker + " Never");
        String failed = named(admin, marker + " Failed");
        String temporary = named(admin, marker + " Temporary");
        var items = search(admin, Map.of("q", marker));
        for (var item : items.body().get("items")) {
            assertThat(item.get("lastSignInAt").isNull()).isTrue();
            assertThat(item.has("createdAt")).isFalse();
            assertThat(item.has("signInStatus")).isFalse();
        }
        assertThat(write("POST", "/auth/login", null, Map.of("staffId", failed, "password", "wrong-password-value")).status()).isNotEqualTo(200);
        login(temporary, temp(temporary));
        var byId = new LinkedHashMap<String, tools.jackson.databind.JsonNode>();
        search(admin, Map.of("q", marker)).body().get("items").forEach(item -> byId.put(item.get("staffId").asString(), item));
        search(admin, Map.of("q", administrator)).body().get("items").forEach(item -> byId.put(item.get("staffId").asString(), item));
        assertThat(byId.get(never).get("lastSignInAt").isNull()).isTrue();
        assertThat(byId.get(failed).get("lastSignInAt").isNull()).isTrue();
        assertThat(byId.get(temporary).get("lastSignInAt").isNull()).isFalse();
        assertThat(byId.get(administrator).get("lastSignInAt").isNull()).isFalse();
        assertThat(read("/accounts", admin).body().get("items").get(0).has("lastSignInAt")).isTrue();
        int events = jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='STAFF_LOGIN'", Integer.class);
        var searched = search(admin, Map.of("q", marker + " Temporary"));
        assertThat(found(searched)).containsExactly(temporary);
        assertThat(searched.body().get("items").get(0).get("lastSignInAt").isNull()).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='STAFF_LOGIN'", Integer.class)).isEqualTo(events);
    }

    @Test
    void venuePermissionsAndLabelsChangeInTheExistingSession() {
        String admin = venueAdmin();
        String staff = permanent(false);
        String session = login(staff, PASSWORD);
        String venueA = restaurant();
        String venueB = restaurant();
        String unassigned = restaurant();
        var scan = role(admin, "dining.attendance.scan");
        var menus = role(admin, "dining.menus.manage");
        assertThat(read("/auth/session", admin).body().get("roleLabel").asString()).isEqualTo("Administrator");
        assertThat(read("/auth/session", session).body().get("roleLabel").asString()).isEqualTo("No venue role");
        assertThat(assign(admin, staff, venueA, scan.get("id").asString(), 0).status()).isEqualTo(200);
        assertThat(read("/auth/session", session).body().get("roleLabel").asString()).isEqualTo(scan.get("name").asString());
        assertThat(assign(admin, staff, venueB, menus.get("id").asString(), 1).status()).isEqualTo(200);
        assertThat(read("/auth/session", session).body().get("roleLabel").asString()).isEqualTo("Multiple venue roles");
        var detail = read("/accounts/" + staff, admin).body();
        assertThat(detail.get("assignments").size()).isEqualTo(2);
        assertThat(detail.get("assignments").get(0).get("roleName").isString()).isTrue();

        var first = new VenueRef(VenueType.RESTAURANT, UUID.fromString(venueA));
        var second = new VenueRef(VenueType.RESTAURANT, UUID.fromString(venueB));
        try {
            var route = StaffApiRoutes.find("GET", "/dining/restaurants");
            access.execute(route, route.path(), session, Map.of(), UUID.randomUUID(), () -> {
                assertThat(access.requireVenuePermission(first, "dining.attendance.scan").staffId()).isEqualTo(staff);
                assertThat(access.requireVenuePermission(second, "dining.menus.manage").staffId()).isEqualTo(staff);
                assertThatThrownBy(() -> access.requireVenuePermission(second, "dining.attendance.scan")).isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, UUID.fromString(unassigned)),
                        "dining.attendance.scan")).isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> access.requireVenuePermission(first, "activity.sessions.manage")).isInstanceOf(IllegalArgumentException.class);
                return new StaffAccessService.Result(200, null, null, null);
            });
            var change = previewedChange(admin, scan, "Updated " + UUID.randomUUID(), "dining.sessions.manage");
            assertThat(write("PUT", "/roles/" + scan.get("id").asString(), admin, change).status()).isEqualTo(200);
            access.execute(route, route.path(), session, Map.of(), UUID.randomUUID(), () -> {
                assertThatThrownBy(() -> access.requireVenuePermission(first, "dining.attendance.scan")).isInstanceOf(AccessDeniedException.class);
                assertThat(access.requireVenuePermission(first, "dining.sessions.manage").staffId()).isEqualTo(staff);
                return new StaffAccessService.Result(200, null, null, null);
            });
            jdbc.update("UPDATE staff_account SET state='DISABLED' WHERE staff_id=?", staff);
            assertThatThrownBy(() -> access.requireVenuePermission(first, "dining.sessions.manage")).isInstanceOf(AccessDeniedException.class);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    @Test
    void roleChangesRequireThePreviewAndStoreImmutableRevisionsAndAudit() {
        String admin = venueAdmin();
        String staff = permanent(false);
        var role = role(admin, "dining.attendance.scan");
        String roleId = role.get("id").asString();
        String path = "/roles/" + roleId;
        String first = restaurant();
        String second = restaurant();
        assertThat(assign(admin, staff, first, roleId, 0).status()).isEqualTo(200);
        var proposed = Map.of("name", "Revised " + UUID.randomUUID(), "permissions", List.of("dining.menus.manage"));
        var preview = write("POST", path + "/preview", admin, proposed);
        assertThat(preview.status()).isEqualTo(200);
        var affected = preview.body().get("affected").get(0);
        assertThat(affected.get("staffId").asString()).isEqualTo(staff);
        assertThat(affected.get("name").asString()).startsWith("Fictional ");
        assertThat(affected.get("venues").get(0).get("venueId").asString()).isEqualTo(first);
        assertThat(preview.body().get("addedPermissions").get(0).asString()).isEqualTo("dining.menus.manage");
        assertThat(preview.body().get("removedPermissions").get(0).asString()).isEqualTo("dining.attendance.scan");
        var change = new LinkedHashMap<String, Object>(proposed);
        change.put("mutationId", UUID.randomUUID());
        change.put("expectedRevision", preview.body().get("revision").asLong());
        change.put("impactToken", preview.body().get("impactToken").asString());
        assertThat(write("PUT", path, admin, change).status()).isEqualTo(400);
        change.put("confirmed", true);
        assertThat(assign(admin, staff, second, roleId, 1).status()).isEqualTo(200);
        assertThat(write("PUT", path, admin, change).body().get("code").asString()).isEqualTo("PREVIEW_STALE");
        change.put("impactToken", write("POST", path + "/preview", admin, proposed).body().get("impactToken").asString());
        var differentProposal = new LinkedHashMap<>(change);
        differentProposal.put("permissions", List.of("dining.sessions.manage"));
        assertThat(write("PUT", path, admin, differentProposal).body().get("code").asString()).isEqualTo("PREVIEW_STALE");

        var saved = write("PUT", path, admin, change);
        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.body().get("assignedStaffCount").asInt()).isEqualTo(1);
        assertThat(saved.body().get("assignedVenueCount").asInt()).isEqualTo(2);
        assertThat(write("PUT", path, admin, change).body()).isEqualTo(saved.body());
        assertThat(write("PUT", path, admin, differentProposal).body().get("code").asString()).isEqualTo("REQUEST_ID_REUSED");
        change.put("mutationId", UUID.randomUUID());
        assertThat(write("PUT", path, admin, change).body().get("code").asString()).isEqualTo("PREVIEW_STALE");

        var deletion = Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 1, "confirmed", true);
        assertThat(write("POST", path + "/delete", admin, deletion).body().get("code").asString()).isEqualTo("ROLE_IN_USE");
        assertThat(assign(admin, staff, first, null, 2).status()).isEqualTo(200);
        assertThat(assign(admin, staff, second, null, 3).status()).isEqualTo(200);
        assertThat(write("POST", path + "/delete", admin, deletion).status()).isEqualTo(204);
        assertThat(write("POST", path + "/delete", admin, deletion).status()).isEqualTo(204);
        assertThat(jdbc.queryForList("SELECT name FROM staff_role_version WHERE role_id=?::uuid ORDER BY revision", String.class, roleId))
                .containsExactly(role.get("name").asString(), proposed.get("name").toString());
        assertThat(jdbc.queryForList("""
                SELECT action || ':' || target_revision FROM audit_event WHERE target_type='STAFF_ROLE' AND target_id=? ORDER BY id
                """, String.class, roleId)).containsExactly("STAFF_ROLE_CREATE:0", "STAFF_ROLE_IMPACT_READ:0",
                        "STAFF_ROLE_IMPACT_READ:0", "STAFF_ROLE_CHANGE:1", "STAFF_ROLE_DELETE:1");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM staff_role_version WHERE role_id=?::uuid", roleId))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    void venueRoutesValidateScopeInputAndMutationReceipts() {
        String admin = venueAdmin();
        String venue = restaurant();
        UUID activity = jdbc.queryForObject("INSERT INTO activity_venue(name) VALUES (?) RETURNING id", UUID.class, "Fictional " + UUID.randomUUID());
        String accountAdminId = permanent(true);
        String accountAdmin = login(accountAdminId, PASSWORD);
        assertThat(read("/roles", accountAdmin).status()).isEqualTo(403);
        assertThat(read("/dining/restaurants", accountAdmin).body().get("items").size()).isZero();
        assertThat(read("/activity/venues", admin).body().get("items").toString()).contains(activity.toString());
        assertThat(read("/dining/restaurants", admin).body().get("items").toString()).contains(venue);
        assertThat(read("/roles", admin).body().get("permissionCatalog").get("RESTAURANT").size()).isEqualTo(5);
        String staff = create(admin, identity());
        String restricted = login(staff, temp(staff));
        assertThat(read("/auth/session", restricted).body().has("roleLabel")).isFalse();
        try {
            var route = StaffApiRoutes.find("GET", "/dining/restaurants");
            assertThat(access.execute(route, route.path(), restricted, Map.of(), UUID.randomUUID(),
                    () -> { throw new AssertionError("Restricted session reached the operation"); }).status()).isEqualTo(403);
            assertThatThrownBy(() -> access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, UUID.fromString(venue)),
                    "dining.menus.manage")).isInstanceOf(AccessDeniedException.class);
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(read("/roles", restricted).body().get("code").asString()).isEqualTo("PASSWORD_CHANGE_REQUIRED");
        String assignments = "/accounts/" + staff + "/assignments";
        assertThat(read(assignments, accountAdmin).status()).isEqualTo(403);
        var creation = new LinkedHashMap<String, Object>(Map.of("mutationId", UUID.randomUUID(), "venueType", "RESTAURANT",
                "name", "Role " + UUID.randomUUID(), "permissions", List.of("dining.menus.manage")));
        assertThat(request("POST", "/roles", admin, null, creation).body().get("code").asString()).isEqualTo("CSRF_INVALID");
        assertThat(write("POST", "/roles", accountAdmin, creation).status()).isEqualTo(403);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND target_type='STAFF_ROLE' AND target_id IS NULL
                  AND action='STAFF_ROLE_CREATE' AND outcome='DENIED' AND reason_code='ACCESS_DENIED'
                """, Integer.class, accountAdminId)).isEqualTo(1);

        var created = write("POST", "/roles", admin, creation);
        assertThat(created.status()).isEqualTo(201);
        assertThat(write("POST", "/roles", admin, creation).body()).isEqualTo(created.body());
        creation.put("mutationId", UUID.randomUUID());
        creation.put("name", creation.get("name").toString().toUpperCase(java.util.Locale.ROOT));
        assertThat(write("POST", "/roles", admin, creation).body().get("code").asString()).isEqualTo("ROLE_NAME_TAKEN");
        for (var invalid : List.of(List.of(), List.of("activity.sessions.manage"), List.of("unknown"),
                List.of("dining.menus.manage", "dining.menus.manage"))) {
            creation.put("permissions", invalid);
            assertThat(write("POST", "/roles", admin, creation).body().get("fields").get(0).asString()).isEqualTo("permissions");
        }
        creation.put("permissions", List.of("dining.menus.manage"));
        for (String invalid : List.of("   ", "x".repeat(61), "AB")) {
            creation.put("name", invalid);
            assertThat(write("POST", "/roles", admin, creation).body().get("fields").get(0).asString()).isEqualTo("name");
        }
        String role = created.body().get("id").asString();
        var assignment = new LinkedHashMap<String, Object>(Map.of("mutationId", UUID.randomUUID(), "roleId", role, "expectedAssignmentRevision", 0));
        assertThat(write("PUT", assignments + "/ACTIVITY_VENUE/" + activity, admin, assignment).body().get("fields").get(0).asString())
                .isEqualTo("roleId");
        assertThat(assign(admin, staff, UUID.randomUUID().toString(), role, 0).body().get("code").asString()).isEqualTo("VENUE_NOT_FOUND");
        var result = write("PUT", assignments + "/RESTAURANT/" + venue, admin, assignment);
        assertThat(result.status()).isEqualTo(200);
        assertThat(write("PUT", assignments + "/RESTAURANT/" + venue, admin, assignment).body()).isEqualTo(result.body());
        assignment.put("roleId", null);
        assertThat(write("PUT", assignments + "/RESTAURANT/" + venue, admin, assignment).body().get("code").asString()).isEqualTo("REQUEST_ID_REUSED");
        assertThat(assign(admin, staff, venue, null, 0).body().get("code").asString()).isEqualTo("REVISION_CONFLICT");
        jdbc.update("UPDATE staff_account SET state='ARCHIVED' WHERE staff_id=?", staff);
        assertThat(assign(admin, staff, venue, null, 1).body().get("code").asString()).isEqualTo("ACCOUNT_NOT_ASSIGNABLE");
    }

    @Test
    void assignmentAndSharedRoleChangesInvalidateAnEarlierReactivationReview() {
        String admin = venueAdmin();
        String staff = permanent(false);
        String venue = restaurant();
        var role = role(admin, "dining.menus.manage");
        String status = "/accounts/" + staff + "/status";
        var disable = mutation(admin, staff);
        disable.put("state", "DISABLED");
        disable.put("reason", REASON);
        assertThat(write("POST", status, admin, disable).status()).isEqualTo(200);

        var restore = mutation(admin, staff);
        restore.put("state", "ACTIVE");
        restore.put("accessReviewed", true);
        assertThat(assign(admin, staff, venue, role.get("id").asString(), 0).status()).isEqualTo(200);
        assertThat(write("POST", status, admin, restore).body().get("code").asString()).isEqualTo("REVISION_CONFLICT");
        String name = "Renamed " + UUID.randomUUID();
        restore.put("expectedRevision", mutation(admin, staff).get("expectedRevision"));
        assertThat(write("PUT", "/roles/" + role.get("id").asString(), admin,
                previewedChange(admin, role, name, "dining.menus.manage")).status()).isEqualTo(200);
        assertThat(write("POST", status, admin, restore).body().get("code").asString()).isEqualTo("REVISION_CONFLICT");

        var reviewed = read("/accounts/" + staff, admin).body();
        assertThat(reviewed.get("assignments").get(0).get("roleName").asString()).isEqualTo(name);
        restore.put("expectedRevision", reviewed.get("revision").asLong());
        assertThat(write("POST", status, admin, restore).status()).isEqualTo(200);
        assertThat(read("/accounts/" + staff, admin).body().get("assignments")).isEqualTo(reviewed.get("assignments"));
    }

    @Test
    void auditFailureRollsBackTheRoleChangeAndItsReceipt() {
        String admin = venueAdmin();
        var role = role(admin, "dining.menus.manage");
        String id = role.get("id").asString();
        String path = "/roles/" + id;
        var change = previewedChange(admin, role, "Changed " + UUID.randomUUID(), "dining.sessions.manage");
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT f08_audit_failure CHECK(action <> 'STAFF_ROLE_CHANGE' OR target_id <> '" + id + "')");
        try {
            assertThat(write("PUT", path, admin, change).status()).isEqualTo(503);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_role_version WHERE role_id=?::uuid", Integer.class, id)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT revision FROM staff_role WHERE id=?::uuid", Long.class, id)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT f08_audit_failure");
        }
        assertThat(write("PUT", path, admin, change).status()).isEqualTo(200);
    }

    @Test
    void concurrentDeleteAndAssignCannotBothCommit() throws Exception {
        String admin = venueAdmin();
        String secondAdmin = venueAdmin();
        String staff = permanent(false);
        String venue = restaurant();
        String role = role(admin, "dining.menus.manage").get("id").asString();
        var deletion = Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 0, "confirmed", true);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var assign = pool.submit(() -> assign(admin, staff, venue, role, 0).status());
            var delete = pool.submit(() -> write("POST", "/roles/" + role + "/delete", secondAdmin, deletion).status());
            if (assign.get() == 200) {
                assertThat(delete.get()).isEqualTo(409);
            } else {
                assertThat(assign.get()).isEqualTo(404);
                assertThat(delete.get()).isEqualTo(204);
            }
        }
    }

    @Test
    void bulkSaveReplacesAllVenueRolesInOneTransactionOrChangesNothing() {
        String admin = venueAdmin();
        String first = restaurant();
        String second = restaurant();
        String pool = jdbc.queryForObject("INSERT INTO activity_venue(name) VALUES (?) RETURNING id", UUID.class,
                "Fictional " + UUID.randomUUID()).toString();
        String staff = create(admin, identity());
        String host = role(admin, "dining.reservations.access").get("id").asString();
        String manager = role(admin, "dining.sessions.manage").get("id").asString();
        var activityRole = write("POST", "/roles", admin, Map.of("mutationId", UUID.randomUUID(), "venueType", "ACTIVITY_VENUE",
                "name", "Role " + UUID.randomUUID(), "permissions", List.of("activity.sessions.manage")));
        String coordinator = activityRole.body().get("id").asString();

        var added = bulk(admin, staff, 0, List.of(entry("RESTAURANT", first, host)));
        assertThat(added.status()).as(added.body().toString()).isEqualTo(200);
        assertThat(added.body().get("assignmentRevision").asLong()).isEqualTo(1);
        int events = assignmentEvents(staff);
        long accountRevision = accountRevision(staff);

        // One save adds, changes, and removes roles at several venues, with one revision step and one audit event.
        var mixed = bulk(admin, staff, 1, List.of(entry("RESTAURANT", first, manager), entry("RESTAURANT", second, host),
                entry("ACTIVITY_VENUE", pool, coordinator)));
        assertThat(mixed.status()).as(mixed.body().toString()).isEqualTo(200);
        assertThat(mixed.body().get("assignmentRevision").asLong()).isEqualTo(2);
        assertThat(mixed.body().get("items").size()).isEqualTo(3);
        assertThat(assignmentEvents(staff)).isEqualTo(events + 1);
        assertThat(accountRevision(staff)).isEqualTo(accountRevision + 1);
        var removed = bulk(admin, staff, 2, List.of(entry("RESTAURANT", first, manager), entry("ACTIVITY_VENUE", pool, coordinator)));
        assertThat(removed.body().get("items").size()).isEqualTo(2);
        assertThat(removed.body().get("assignmentRevision").asLong()).isEqualTo(3);

        // A save with no change keeps both revisions.
        long before = accountRevision(staff);
        var same = bulk(admin, staff, 3, List.of(entry("ACTIVITY_VENUE", pool, coordinator), entry("RESTAURANT", first, manager)));
        assertThat(same.body().get("assignmentRevision").asLong()).isEqualTo(3);
        assertThat(accountRevision(staff)).isEqualTo(before);

        // One bad item changes nothing.
        var snapshot = read("/accounts/" + staff + "/assignments", admin).body();
        assertThat(bulk(admin, staff, 3, List.of(entry("RESTAURANT", first, host), entry("RESTAURANT", UUID.randomUUID().toString(), host)))
                .body().get("code").asString()).isEqualTo("VENUE_NOT_FOUND");
        assertThat(bulk(admin, staff, 3, List.of(entry("RESTAURANT", first, host), entry("RESTAURANT", second, UUID.randomUUID().toString())))
                .body().get("code").asString()).isEqualTo("ROLE_NOT_FOUND");
        for (var invalid : List.of(List.of(entry("ACTIVITY_VENUE", pool, host)),
                List.of(entry("RESTAURANT", first, host), entry("RESTAURANT", first, manager)),
                List.of(Map.of("venueType", "RESTAURANT", "venueId", first)),
                java.util.Collections.nCopies(201, entry("RESTAURANT", first, host)))) {
            var rejected = bulk(admin, staff, 3, invalid);
            assertThat(rejected.status()).isEqualTo(400);
            assertThat(rejected.body().get("fields").get(0).asString()).isEqualTo("assignments");
        }
        assertThat(bulk(admin, staff, 2, List.of()).body().get("code").asString()).isEqualTo("REVISION_CONFLICT");
        assertThat(read("/accounts/" + staff + "/assignments", admin).body()).isEqualTo(snapshot);

        // A retry returns the committed result. A reused identifier with other input is rejected.
        var body = new LinkedHashMap<String, Object>(Map.of("mutationId", UUID.randomUUID(), "expectedAssignmentRevision", 3,
                "assignments", List.of()));
        var cleared = write("PUT", "/accounts/" + staff + "/assignments", admin, body);
        assertThat(cleared.body().get("items").size()).isZero();
        assertThat(write("PUT", "/accounts/" + staff + "/assignments", admin, body).body()).isEqualTo(cleared.body());
        body.put("assignments", List.of(entry("RESTAURANT", first, host)));
        assertThat(write("PUT", "/accounts/" + staff + "/assignments", admin, body).body().get("code").asString())
                .isEqualTo("REQUEST_ID_REUSED");

        // Permission and account state.
        String accountAdminId = permanent(true);
        String accountAdmin = login(accountAdminId, PASSWORD);
        assertThat(bulk(accountAdmin, staff, 4, List.of()).status()).isEqualTo(403);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND action='STAFF_ASSIGNMENT_CHANGE' AND outcome='DENIED'
                """, Integer.class, accountAdminId)).isEqualTo(1);
        jdbc.update("UPDATE staff_account SET state='ARCHIVED' WHERE staff_id=?", staff);
        assertThat(bulk(admin, staff, 4, List.of()).body().get("code").asString()).isEqualTo("ACCOUNT_NOT_ASSIGNABLE");
    }

    private static Map<String, Object> entry(String type, String venue, String role) {
        return Map.of("venueType", type, "venueId", venue, "roleId", role);
    }

    private Response bulk(String admin, String staff, long revision, List<?> items) {
        return write("PUT", "/accounts/" + staff + "/assignments", admin,
                Map.of("mutationId", UUID.randomUUID(), "expectedAssignmentRevision", revision, "assignments", items));
    }

    private int assignmentEvents(String staff) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM audit_event WHERE action='STAFF_ASSIGNMENT_CHANGE' AND outcome='SUCCESS' AND target_id=?
                """, Integer.class, staff);
    }

    private long accountRevision(String staff) {
        return jdbc.queryForObject("SELECT revision FROM staff_account WHERE staff_id=?", Long.class, staff);
    }

    @Test
    void diningRestaurantChangesEnforceAdminPermissionNameAndDefaults() {
        String staff = permanent(false);
        String ordinary = login(staff, PASSWORD);
        String admin = diningAdmin();
        String name = "Fictional " + UUID.randomUUID();
        var request = restaurantRequest(" " + name + " ", 250);
        assertThat(write("POST", "/dining/restaurants", ordinary, request).status()).isEqualTo(403);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND action='DINING_RESTAURANT_CREATE'
                    AND outcome='DENIED' AND reason_code='ACCESS_DENIED'
                """, Integer.class, staff)).isEqualTo(1);
        assertThat(request("POST", "/dining/restaurants", admin, null, request).body().path("code").asString())
                .isEqualTo("CSRF_INVALID");
        var created = write("POST", "/dining/restaurants", admin, request);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().path("name").asString()).isEqualTo(name);
        assertThat(write("POST", "/dining/restaurants", admin, request).body()).isEqualTo(created.body());

        var taken = write("POST", "/dining/restaurants", admin, restaurantRequest(name.toUpperCase(java.util.Locale.ROOT), 100));
        assertThat(taken.status()).isEqualTo(409);
        assertThat(taken.body().path("code").asString()).isEqualTo("RESTAURANT_NAME_TAKEN");
        var invalid = restaurantRequest(name, 1001);
        assertThat(write("POST", "/dining/restaurants", admin, invalid).body().path("fields").get(0).asString())
                .isEqualTo("defaultSeats");
        invalid.put("defaultSeats", 1000);
        invalid.put("priceType", "PAID");
        assertThat(write("POST", "/dining/restaurants", admin, invalid).body().path("fields").get(0).asString())
                .isEqualTo("priceType");

        var change = restaurantRequest(name, 175);
        change.put("expectedRevision", 0);
        String id = created.body().path("id").asString();
        var saved = write("PUT", "/dining/restaurants/" + id, admin, change);
        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.body().path("defaultSeats").asInt()).isEqualTo(175);
        assertThat(saved.body().path("revision").asLong()).isEqualTo(1);
        change.put("mutationId", UUID.randomUUID());
        assertThat(write("PUT", "/dining/restaurants/" + id, admin, change).body().path("code").asString())
                .isEqualTo("REVISION_CONFLICT");
        assertThat(jdbc.queryForList("SELECT (snapshot->>'default_seats')::int FROM dining_restaurant_version "
                + "WHERE restaurant_id=?::uuid ORDER BY revision", Integer.class, id)).containsExactly(250, 175);
    }

    @Test
    void diningSessionWritesKeepScopeTimeHistoryAndReceipts() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String unassigned = restaurant();
        String restaurant = restaurant();
        var role = role(admin, "dining.sessions.manage");
        assertThat(assign(admin, staff, restaurant, role.path("id").asString(), 0).status()).isEqualTo(200);
        var visible = read("/dining/restaurants", manager).body().path("items");
        assertThat(visible.size()).isEqualTo(1);
        assertThat(visible.get(0).path("id").asString()).isEqualTo(restaurant);

        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            var session = diningSessionRequest(voyage, day, "12:00", "13:00");
            String sessions = "/dining/restaurants/" + restaurant + "/sessions";
            assertThat(write("POST", sessions, admin, session).status()).isEqualTo(403);
            assertThat(write("POST", "/dining/restaurants/" + unassigned + "/sessions", manager, session).status()).isEqualTo(403);
            var created = write("POST", sessions, manager, session);
            assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
            assertThat(created.body().path("startsAt").asString()).isEqualTo(day + "T04:00:00Z");
            assertThat(created.body().path("localStart").asString()).isEqualTo("12:00");
            assertThat(created.body().path("effectiveBookingOpensLocal").asString()).isEqualTo(day.minusDays(2) + "T00:00");
            assertThat(created.body().path("effectiveBookingClosesLocal").asString()).isEqualTo(day + "T11:30");
            assertThat(write("POST", sessions, manager, session).body()).isEqualTo(created.body());
            session.put("seats", 70);
            assertThat(write("POST", sessions, manager, session).body().path("code").asString()).isEqualTo("REQUEST_ID_REUSED");

            var changeRestaurant = restaurantRequest("Fictional renamed " + UUID.randomUUID(), 400);
            changeRestaurant.put("expectedRevision", 0);
            changeRestaurant.put("defaultAdmissionType", "WALK_IN_ONLY");
            assertThat(write("PUT", "/dining/restaurants/" + restaurant, admin, changeRestaurant).status()).isEqualTo(200);
            assertThat(request("GET", sessions, manager, null, Map.of("voyageId", voyage)).body().path("items").get(0))
                    .isEqualTo(created.body());

            var edit = diningSessionRequest(voyage, day, "12:00", "13:00");
            edit.remove("voyageId");
            edit.put("seats", 200);
            edit.put("expectedRevision", 0);
            edit.put("bookingClosesLocal", day + "T11:55");
            String id = created.body().path("id").asString();
            String path = "/dining/sessions/" + id;
            var edited = write("PUT", path, manager, edit);
            assertThat(edited.status()).isEqualTo(200);
            assertThat(edited.body().path("effectiveBookingClosesLocal").asString()).isEqualTo(day + "T11:55");

            var delete = Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 1, "confirmed", true);
            assertThat(write("POST", path + "/delete", manager, delete).status()).isEqualTo(204);
            assertThat(write("POST", path + "/delete", manager, delete).status()).isEqualTo(204);
            assertThat(jdbc.queryForList("SELECT deleted FROM dining_session_version WHERE session_id=?::uuid ORDER BY revision",
                    Boolean.class, id)).containsExactly(false, false, true);
            assertThat(jdbc.queryForList("""
                    SELECT action FROM audit_event WHERE target_id=? AND outcome='SUCCESS' ORDER BY target_revision
                    """, String.class, id)).containsExactly("DINING_SESSION_CREATE", "DINING_SESSION_CHANGE", "DINING_SESSION_DELETE");
        });
    }

    @Test
    void diningScheduleRejectsOverlapsAndInvalidFieldsAndRollsBackWhenAuditFails() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String restaurant = restaurant();
        String secondRestaurant = restaurant();
        String role = role(admin, "dining.sessions.manage").path("id").asString();
        assertThat(assign(admin, staff, restaurant, role, 0).status()).isEqualTo(200);
        assertThat(assign(admin, staff, secondRestaurant, role, 1).status()).isEqualTo(200);
        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            String sessions = "/dining/restaurants/" + restaurant + "/sessions";
            String otherSessions = "/dining/restaurants/" + secondRestaurant + "/sessions";
            try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var start = new java.util.concurrent.CountDownLatch(1);
                var create = (java.util.concurrent.Callable<Response>) () -> {
                    start.await();
                    return write("POST", sessions, manager, diningSessionRequest(voyage, day, "12:00", "13:00"));
                };
                var first = executor.submit(create);
                var second = executor.submit(create);
                start.countDown();
                var outcomes = List.of(first.get(30, java.util.concurrent.TimeUnit.SECONDS), second.get(30, java.util.concurrent.TimeUnit.SECONDS));
                assertThat(outcomes).extracting(Response::status).containsExactlyInAnyOrder(201, 409);
                assertThat(outcomes.stream().filter(result -> result.status() == 409).findFirst().orElseThrow().body().path("code").asString())
                        .isEqualTo("SESSION_OVERLAP");
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
            assertThat(write("POST", sessions, manager, diningSessionRequest(voyage, day, "13:00", "14:00")).status()).isEqualTo(201);
            assertThat(write("POST", otherSessions, manager, diningSessionRequest(voyage, day, "12:30", "13:30")).status()).isEqualTo(201);

            assertDiningField(sessions, manager, diningSessionRequest(voyage, day, "12:00", "11:00"), "localEnd");
            assertDiningField(sessions, manager, diningSessionRequest(voyage, day.plusDays(7), "15:00", "16:00"), "sessionDate");
            var invalid = diningSessionRequest(voyage, day, "15:00", "16:00");
            invalid.put("seats", 0);
            assertDiningField(sessions, manager, invalid, "seats");
            invalid.put("seats", 1);
            invalid.put("bookingClosesLocal", day + "T15:01");
            assertDiningField(sessions, manager, invalid, "bookingClosesLocal");
            invalid.put("bookingClosesLocal", null);
            invalid.put("bookingOpensLocal", day.minusDays(3) + "T00:00");
            assertDiningField(sessions, manager, invalid, "bookingOpensLocal");
            assertThat(write("POST", sessions, manager, diningSessionRequest(voyage, day.minusDays(4), "15:00", "16:00"))
                    .body().path("code").asString()).isEqualTo("SESSION_STARTED");

            var pending = diningSessionRequest(voyage, day, "15:00", "16:00");
            jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT r01_test_audit_failure CHECK(action <> 'DINING_SESSION_CREATE') NOT VALID");
            try {
                assertThat(write("POST", sessions, manager, pending).status()).isEqualTo(503);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_session WHERE restaurant_id=?::uuid", Integer.class, restaurant))
                        .isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_mutation_receipt WHERE client_request_id=?",
                        Integer.class, pending.get("mutationId"))).isZero();
            } finally {
                jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT r01_test_audit_failure");
            }
            assertThat(write("POST", sessions, manager, pending).status()).isEqualTo(201);
            jdbc.update("UPDATE voyage_voyage SET status='COMPLETED' WHERE id=?", voyage);
            assertThat(write("POST", sessions, manager, diningSessionRequest(voyage, day, "17:00", "18:00")).body().path("code").asString())
                    .isEqualTo("VOYAGE_NOT_SCHEDULABLE");
            assertThat(request("GET", sessions, manager, null, Map.of("voyageId", voyage)).body().path("items").get(0).path("editable").asBoolean())
                    .isFalse();
        });
    }

    @Test
    void diningBatchPreviewsAndCreatesInRequestOrderAndReplaysTheFullResult() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String restaurant = restaurant();
        assertThat(assign(admin, staff, restaurant, role(admin, "dining.sessions.manage").path("id").asString(), 0).status())
                .isEqualTo(200);
        String sessions = "/dining/restaurants/" + restaurant + "/sessions";
        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            var first = diningBatchItem(day, "12:00", "13:00");
            first.put("bookingOpensLocal", day.minusDays(1) + "T10:00");
            first.put("bookingClosesLocal", day + "T11:30");
            var repeat = diningBatchItem(day.plusDays(1), "12:00", "13:00");
            repeat.put("bookingOpensLocal", day + "T10:00");
            repeat.put("bookingClosesLocal", day.plusDays(1) + "T11:30");
            var items = List.of(first, diningBatchItem(day, "12:30", "13:30"), repeat,
                    diningBatchItem(day.plusDays(2), "12:00", "13:00"), diningBatchItem(day.minusDays(4), "12:00", "13:00"));
            var previewInput = Map.of("voyageId", voyage, "items", items);
            assertThat(request("POST", sessions + "/batch-preview", manager, null, previewInput).status()).isEqualTo(403);
            var preview = write("POST", sessions + "/batch-preview", manager, previewInput);
            assertThat(preview.status()).isEqualTo(200);
            var reviewed = preview.body().path("items");
            assertThat(reviewed).extracting(item -> item.path("outcome").asString())
                    .containsExactly("ADD", "SKIPPED", "ADD", "ADD", "SKIPPED");
            assertThat(reviewed.get(1).path("conflict").path("localStart").asString()).isEqualTo("12:00");
            assertThat(reviewed.get(4).path("reason").asString()).isEqualTo("SESSION_STARTED");
            assertThat(readDiningCount(restaurant)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND action='DINING_SESSION_CREATE'",
                    Integer.class, staff)).isZero();

            var late = write("POST", sessions, manager, diningSessionRequest(voyage, day.plusDays(2), "11:30", "12:30"));
            assertThat(late.status()).isEqualTo(201);
            UUID mutation = UUID.randomUUID();
            var input = Map.of("voyageId", voyage, "items", items, "mutationId", mutation);
            var saved = write("POST", sessions + "/batch", manager, input);
            assertThat(saved.status()).as(saved.body().toString()).isEqualTo(200);
            var results = saved.body().path("items");
            assertThat(results).extracting(item -> item.path("index").intValue()).containsExactly(0, 1, 2, 3, 4);
            assertThat(results).extracting(item -> item.path("outcome").asString())
                    .containsExactly("ADDED", "SKIPPED", "ADDED", "SKIPPED", "SKIPPED");
            assertThat(results.get(1)).isEqualTo(reviewed.get(1));
            assertThat(results.get(3).path("reason").asString()).isEqualTo("SESSION_OVERLAP");
            assertThat(results.get(3).path("conflict").path("localStart").asString()).isEqualTo("11:30");
            assertThat(results.get(4)).isEqualTo(reviewed.get(4));
            assertThat(results.get(2).path("session").path("bookingOpensLocal").asString()).isEqualTo(day + "T10:00");
            assertThat(results.get(2).path("session").path("bookingClosesLocal").asString())
                    .isEqualTo(day.plusDays(1) + "T11:30");
            for (int index : List.of(0, 2)) {
                var session = results.get(index).path("session");
                String id = session.path("id").asString();
                assertThat(session.path("revision").intValue()).isEqualTo(1);
                assertThat(jdbc.queryForList("SELECT revision FROM dining_session_version WHERE session_id=?::uuid",
                        Integer.class, id)).containsExactly(1);
                assertThat(jdbc.queryForList("SELECT target_revision FROM audit_event WHERE target_id=? AND action='DINING_SESSION_CREATE'",
                        Integer.class, id)).containsExactly(1);
            }
            assertThat(write("POST", sessions + "/batch", manager, input).body()).isEqualTo(saved.body());
            assertThat(write("POST", sessions + "/batch", manager, Map.of("voyageId", voyage, "items", List.of(first),
                    "mutationId", mutation)).body().path("code").asString()).isEqualTo("REQUEST_ID_REUSED");
            assertThat(readDiningCount(restaurant)).isEqualTo(3);
        });
    }

    @Test
    void diningBatchRejectsInvalidRequestsAndSkipsInvalidShipLocalTimes() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String restaurant = restaurant();
        assertThat(assign(admin, staff, restaurant, role(admin, "dining.sessions.manage").path("id").asString(), 0).status())
                .isEqualTo(200);
        String batch = "/dining/restaurants/" + restaurant + "/sessions/batch";
        String timezone = "America/New_York";
        withDiningVoyage(timezone, (voyage, day) -> {
            var item = diningBatchItem(day, "12:00", "13:00");
            var invalid = diningBatchItem(day, "14:00", "13:00");
            UUID mutation = UUID.randomUUID();
            var input = Map.of("voyageId", voyage, "items", List.of(item, invalid), "mutationId", mutation);
            assertDiningField(batch, manager, input, "items[1].localEnd");
            assertDiningField(batch, manager, Map.of("voyageId", voyage, "items", List.of(item, item), "mutationId", mutation),
                    "items[1]");
            assertThat(readDiningCount(restaurant)).isZero();
            assertThat(write("POST", batch + "-preview", admin, Map.of("voyageId", voyage, "items", List.of(item))).status())
                    .isEqualTo(403);
            assertThat(write("POST", batch, admin, input).status()).isEqualTo(403);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND action='DINING_SESSION_CREATE'
                    AND outcome='DENIED' AND target_id IS NULL
                    """, Integer.class, read("/auth/session", admin).body().path("staffId").asString())).isEqualTo(1);

            var rules = ZoneId.of(timezone).getRules();
            var transition = rules.nextTransition(day.plusDays(1).atStartOfDay(ZoneId.of(timezone)).toInstant());
            if (transition.isOverlap()) {
                transition = rules.nextTransition(transition.getInstant());
            }
            LocalDate gapDay = transition.getDateTimeBefore().toLocalDate();
            String gapTime = transition.getDateTimeBefore().toLocalTime().toString();
            jdbc.update("UPDATE voyage_voyage SET end_date=? WHERE id=?", gapDay, voyage);
            var gap = diningBatchItem(gapDay, gapTime, "04:00");
            var badBooking = diningBatchItem(gapDay, "12:00", "13:00");
            badBooking.put("bookingOpensLocal", gapDay + "T" + gapTime);
            var items = List.of(gap, badBooking);
            var skip = Map.of("voyageId", voyage, "items", items, "mutationId", mutation);
            var skipped = write("POST", batch, manager, skip);
            assertThat(skipped.status()).isEqualTo(200);
            assertThat(skipped.body().path("items")).extracting(result -> result.path("reason").asString())
                    .containsExactly("INVALID_TIME", "INVALID_BOOKING_TIME");
            assertThat(write("POST", batch, manager, skip).body()).isEqualTo(skipped.body());
            assertThat(readDiningCount(restaurant)).isZero();

            jdbc.update("UPDATE voyage_voyage SET status='COMPLETED' WHERE id=?", voyage);
            var completed = write("POST", batch, manager, Map.of("voyageId", voyage, "items", items,
                    "mutationId", UUID.randomUUID()));
            assertThat(completed.status()).isEqualTo(409);
            assertThat(completed.body().path("code").asString()).isEqualTo("VOYAGE_NOT_SCHEDULABLE");
        });
    }

    @Test
    void diningBatchAcceptsTheFullItemLimitAndRollsBackUnexpectedDatabaseFailures() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String restaurant = restaurant();
        assertThat(assign(admin, staff, restaurant, role(admin, "dining.sessions.manage").path("id").asString(), 0).status())
                .isEqualTo(200);
        String batch = "/dining/restaurants/" + restaurant + "/sessions/batch";
        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            var past = java.util.stream.IntStream.range(0, 201)
                    .mapToObj(minute -> diningBatchItem(day.minusDays(4), LocalTime.MIDNIGHT.plusMinutes(minute).toString(), "05:00"))
                    .toList();
            UUID mutation = UUID.randomUUID();
            var full = write("POST", batch, manager, Map.of("voyageId", voyage, "items", past.subList(0, 200), "mutationId", mutation));
            assertThat(full.status()).isEqualTo(200);
            assertThat(full.body().path("items").size()).isEqualTo(200);
            assertThat(full.body().path("items")).allSatisfy(result ->
                    assertThat(result.path("reason").asString()).isEqualTo("SESSION_STARTED"));
            assertDiningField(batch, manager, Map.of("voyageId", voyage, "items", past, "mutationId", UUID.randomUUID()), "items");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_mutation_receipt WHERE client_request_id=?",
                    Integer.class, mutation)).isEqualTo(1);

            var second = diningBatchItem(day, "13:00", "14:00");
            second.put("seats", 777);
            UUID failedMutation = UUID.randomUUID();
            var input = Map.of("voyageId", voyage, "items", List.of(diningBatchItem(day, "12:00", "13:00"), second),
                    "mutationId", failedMutation);
            jdbc.execute("""
                    ALTER TABLE dining_session_version ADD CONSTRAINT r011_test_version_failure
                    CHECK ((snapshot->>'seats')::int <> 777) NOT VALID
                    """);
            try {
                assertThat(write("POST", batch, manager, input).status()).isEqualTo(503);
                assertThat(readDiningCount(restaurant)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_mutation_receipt WHERE client_request_id=?",
                        Integer.class, failedMutation)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_session_version WHERE snapshot->>'restaurant_id'=?",
                        Integer.class, restaurant)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND action='DINING_SESSION_CREATE'",
                        Integer.class, staff)).isZero();
            } finally {
                jdbc.execute("ALTER TABLE dining_session_version DROP CONSTRAINT r011_test_version_failure");
            }
            assertThat(write("POST", batch, manager, input).status()).isEqualTo(200);
            assertThat(readDiningCount(restaurant)).isEqualTo(2);
        });
    }

    private int readDiningCount(String restaurant) {
        return jdbc.queryForObject("SELECT count(*) FROM dining_session WHERE restaurant_id=?::uuid", Integer.class, restaurant);
    }

    private static Map<String, Object> diningBatchItem(LocalDate day, String start, String end) {
        return new LinkedHashMap<>(Map.of("sessionDate", day.toString(), "mealPeriod", "LUNCH", "localStart", start,
                "localEnd", end, "seats", 150, "admissionType", "RESERVATION_ONLY"));
    }

    private String diningAdmin() {
        String admin = venueAdmin();
        String actor = read("/auth/session", admin).body().path("staffId").asString();
        jdbc.update("""
                INSERT INTO staff_admin_permission(staff_account_id,permission)
                SELECT id,'dining.restaurants.manage' FROM staff_account WHERE staff_id=?
                """, actor);
        return admin;
    }

    private static Map<String, Object> restaurantRequest(String name, int seats) {
        return new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID(), "name", name, "defaultSeats", seats,
                "priceType", "COMPLIMENTARY", "defaultAdmissionType", "RESERVATION_ONLY"));
    }

    private static Map<String, Object> diningSessionRequest(UUID voyage, LocalDate day, String start, String end) {
        return new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID(), "voyageId", voyage, "sessionDate", day.toString(),
                "mealPeriod", "LUNCH", "localStart", start, "localEnd", end, "seats", 150, "admissionType", "RESERVATION_ONLY"));
    }

    private void assertDiningField(String sessions, String manager, Map<String, ?> input, String field) {
        var rejected = write("POST", sessions, manager, input);
        assertThat(rejected.status()).isEqualTo(400);
        assertThat(rejected.body().path("fields").get(0).asString()).isEqualTo(field);
    }

    private void withDiningVoyage(String timezone, java.util.function.BiConsumer<UUID, LocalDate> test) {
        var addedShips = jdbc.queryForList("INSERT INTO voyage_ship(name) VALUES ('Dining test ship') "
                + "ON CONFLICT (singleton) DO NOTHING RETURNING id", UUID.class);
        UUID ship = jdbc.queryForObject("SELECT id FROM voyage_ship", UUID.class);
        LocalDate day = jdbc.queryForObject("SELECT (now() AT TIME ZONE ?)::date + 2", LocalDate.class, timezone);
        UUID voyage = jdbc.queryForObject("""
                INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone)
                VALUES (?,'Dining test voyage',?,?,'ACTIVE',?) RETURNING id
                """, UUID.class, ship, day.minusDays(4), day.plusDays(2), timezone);
        try {
            test.accept(voyage, day);
        } finally {
            jdbc.update("DELETE FROM dining_session WHERE voyage_id=?", voyage);
            jdbc.update("DELETE FROM voyage_voyage WHERE id=?", voyage);
            if (!addedShips.isEmpty()) {
                jdbc.update("DELETE FROM voyage_ship WHERE id=?", ship);
            }
        }
    }

    private String venueAdmin() {
        String staffId = permanent(true);
        for (String permission : List.of("staff.roles.manage", "staff.assignments.manage")) {
            jdbc.update("""
                    INSERT INTO staff_admin_permission(staff_account_id,permission) SELECT id,? FROM staff_account WHERE staff_id=?
                    """, permission, staffId);
        }
        return login(staffId, PASSWORD);
    }

    private String restaurant() {
        return jdbc.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "Fictional " + UUID.randomUUID()).toString();
    }

    private JsonNode role(String admin, String permission) {
        var response = write("POST", "/roles", admin, Map.of("mutationId", UUID.randomUUID(), "venueType", "RESTAURANT",
                "name", "Role " + UUID.randomUUID(), "permissions", List.of(permission)));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response.body();
    }

    private Response assign(String admin, String staff, String venue, String role, long revision) {
        var body = new LinkedHashMap<String, Object>();
        body.put("roleId", role);
        body.put("mutationId", UUID.randomUUID());
        body.put("expectedAssignmentRevision", revision);
        return write("PUT", "/accounts/" + staff + "/assignments/RESTAURANT/" + venue, admin, body);
    }

    private Map<String, Object> previewedChange(String admin, JsonNode role, String name, String permission) {
        var proposed = new LinkedHashMap<String, Object>(Map.of("name", name, "permissions", List.of(permission)));
        var preview = write("POST", "/roles/" + role.get("id").asString() + "/preview", admin, proposed);
        assertThat(preview.status()).as(preview.body().toString()).isEqualTo(200);
        proposed.put("mutationId", UUID.randomUUID());
        proposed.put("confirmed", true);
        proposed.put("expectedRevision", preview.body().get("revision").asLong());
        proposed.put("impactToken", preview.body().get("impactToken").asString());
        return proposed;
    }

}
