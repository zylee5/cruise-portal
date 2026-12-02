package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.ProtectedIdentity;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class StaffAccountManagementTests extends StaffManagementTestSupport {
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
    void administratorsCannotResetTheirOwnOrPeerAdminAccountButCanResetOrdinaryCrew() {
        String first = permanent(true);
        String second = permanent(true);
        String crew = permanent(false);
        String firstSession = login(first, PASSWORD);
        String secondSession = login(second, PASSWORD);
        String crewSession = login(crew, PASSWORD);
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
        // SEC-06: peer administrator recovery via web API is also denied; ordinary crew recovery succeeds.
        assertThat(write("POST", "/accounts/" + first + "/recovery", secondSession, mutation(secondSession, first)).status()).isEqualTo(403);
        assertThat(read("/auth/session", firstSession).status()).isEqualTo(200);
        recover(secondSession, crew);
        assertThat(read("/auth/session", crewSession).status()).isEqualTo(401);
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
    void webApiBlocksStatusChangesAndRecoveryOnAdministrativeAccountsAndShowsOperatorStatusChanges() {
        String adminStaff = permanent(true);
        String admin = login(adminStaff, PASSWORD);
        String peerAdmin = permanent(true);
        String auditOnlyAdmin = permanent(false);
        jdbc.update("""
                INSERT INTO staff_admin_permission(staff_account_id, permission)
                SELECT id, 'audit.read' FROM staff_account WHERE staff_id = ?
                """, auditOnlyAdmin);

        for (String target : List.of(peerAdmin, auditOnlyAdmin)) {
            var disable = mutation(admin, target);
            disable.put("state", "DISABLED");
            disable.put("reason", REASON);
            var statusDenied = write("POST", "/accounts/" + target + "/status", admin, disable);
            assertThat(statusDenied.status()).as(target).isEqualTo(403);
            assertThat(statusDenied.body().path("code").asString()).isEqualTo("ACCESS_DENIED");

            var recoveryDenied = write("POST", "/accounts/" + target + "/recovery", admin, mutation(admin, target));
            assertThat(recoveryDenied.status()).as(target).isEqualTo(403);
            assertThat(recoveryDenied.body().path("code").asString()).isEqualTo("ACCESS_DENIED");

            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE staff_id = ?", String.class, target))
                    .isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action='STAFF_ACCOUNT_STATUS_CHANGE' AND target_id=? AND outcome='DENIED'",
                    Integer.class, target)).isEqualTo(1);
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action='STAFF_RECOVERY_ISSUE' AND target_id=? AND outcome='DENIED'",
                    Integer.class, target)).isEqualTo(1);
        }

        // Operator-initiated status change (changed_by IS NULL) remains visible on account detail with changedBy = null.
        UUID peerId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id = ?", UUID.class, peerAdmin);
        jdbc.update("UPDATE staff_account SET state = 'DISABLED' WHERE id = ?", peerId);
        jdbc.update("""
                INSERT INTO staff_status_change(staff_account_id, from_state, to_state, reason, changed_by)
                VALUES (?, 'ACTIVE', 'DISABLED', 'Operator hold', NULL)
                """, peerId);
        // Web API reactivation of an administrative account is also blocked.
        var reactivate = mutation(admin, peerAdmin);
        reactivate.put("state", "ACTIVE");
        reactivate.put("accessReviewed", true);
        assertThat(write("POST", "/accounts/" + peerAdmin + "/status", admin, reactivate).status()).isEqualTo(403);

        var detail = read("/accounts/" + peerAdmin, admin);
        assertThat(detail.status()).isEqualTo(200);
        assertThat(detail.body().path("lastStatusChange").path("toState").asString()).isEqualTo("DISABLED");
        assertThat(detail.body().path("lastStatusChange").path("reason").asString()).isEqualTo("Operator hold");
        assertThat(detail.body().path("lastStatusChange").path("changedBy").isNull()).isTrue();
    }
    @Test
    void warningBoundariesCaseFoldingAndCiphertextAuthentication() {
        var document = identity();
        LocalDate reference = LocalDate.of(2026, 11, 4);
        for (String date : List.of("2020-01-01", "2027-02-03", "2027-02-04")) {
            document.put("expirationDate", date);
            assertThat(StaffIdentityProtection.warnings(toProtected(document), reference)).containsExactly("PASSPORT_EXPIRING");
        }
        document.put("expirationDate", "2027-02-05");
        assertThat(StaffIdentityProtection.warnings(toProtected(document), reference)).isEmpty();
        document.put("expirationDate", "2027-02-28");
        assertThat(StaffIdentityProtection.warnings(toProtected(document), LocalDate.of(2026, 11, 30))).isNotEmpty();
        assertThat(protection.normalize("  STRAßE   Éva  ", false)).isEqualTo("strasse éva");
        assertThat(protection.normalize("00-AB 12", true)).isEqualTo("00ab12");
        UUID owner = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        ProtectedIdentity protectedDoc = toProtected(document);
        var encrypted = protection.encrypt(owner, version, protectedDoc);
        assertThat(protection.decrypt(owner, version, encrypted.nonce(), encrypted.ciphertext())).isEqualTo(protectedDoc);
        assertThatThrownBy(() -> protection.decrypt(UUID.randomUUID(), version, encrypted.nonce(), encrypted.ciphertext())).isInstanceOf(IllegalStateException.class);
        encrypted.ciphertext()[0] ^= 1;
        assertThatThrownBy(() -> protection.decrypt(owner, version, encrypted.nonce(), encrypted.ciphertext())).isInstanceOf(IllegalStateException.class);
    }

    private static ProtectedIdentity toProtected(Map<String, Object> document) {
        return new ProtectedIdentity((String) document.get("fullName"), (String) document.get("dateOfBirth"),
                (String) document.get("documentType"), (String) document.get("issuingCountry"),
                (String) document.get("documentNumber"), (String) document.get("expirationDate"), null);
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

    @Test
    void temporaryPasswordChangeShortCircuitsReuseAuditsFailuresAndRevokesOnFifthFailure() throws Exception {
        String admin = login(permanent(true), PASSWORD);
        String id = create(admin, identity());
        String temporary = temp(id);
        String restricted = login(id, temporary);

        // Set last_access_time in the past to verify reuse rejection does NOT renew activity.
        long past = jdbc.queryForObject("SELECT clock_timestamp()", java.sql.Timestamp.class).toInstant().toEpochMilli() - 60_000;
        jdbc.update("""
                UPDATE spring_session_attributes SET attribute_bytes = convert_to(?, 'UTF8')
                WHERE attribute_name = 'lastForegroundActionAt'
                  AND session_primary_id = (SELECT primary_id FROM spring_session WHERE session_id = ?)
                """, "{\"long\":" + past + "}", restricted);
        jdbc.update("UPDATE spring_session SET last_access_time=?, expiry_time=? WHERE session_id=?",
                past, past + 1_800_000, restricted);

        // Reuse short-circuits with 400 INVALID_REQUEST on newPassword without renewing activity or recording a failure audit.
        var reuse = write("POST", "/auth/password", restricted,
                Map.of("temporaryPassword", temporary, "newPassword", temporary, "confirmPassword", temporary));
        assertThat(reuse.status()).isEqualTo(400);
        assertThat(reuse.body().get("fields").get(0).asString()).isEqualTo("newPassword");
        assertThat(jdbc.queryForObject("SELECT last_access_time FROM spring_session WHERE session_id=?", Long.class, restricted))
                .isEqualTo(past);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE action='STAFF_PASSWORD_CHANGE' AND target_id=?",
                Integer.class, id)).isZero();

        // 4 wrong temporaryPassword attempts return 401, keep session alive, and record FAILURE audit events.
        for (int attempt = 1; attempt <= 4; attempt++) {
            var wrong = write("POST", "/auth/password", restricted,
                    Map.of("temporaryPassword", "Wrong temporary password " + attempt,
                            "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD));
            assertThat(wrong.status()).isEqualTo(401);
            assertThat(wrong.body().get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
            assertThat(read("/auth/session", restricted).status()).isEqualTo(200);
        }
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE action='STAFF_PASSWORD_CHANGE' AND target_id=? AND outcome='FAILURE' AND reason_code='INVALID_CREDENTIALS'",
                Integer.class, id)).isEqualTo(4);

        // 5th consecutive wrong temporaryPassword revokes the temporary session and clears the cookie.
        var fifth = write("POST", "/auth/password", restricted,
                Map.of("temporaryPassword", "Wrong temporary password 5",
                        "newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD));
        assertThat(fifth.status()).isEqualTo(401);
        assertThat(fifth.body().get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(fifth.cookie()).isEmpty();
        assertThat(read("/auth/session", restricted).status()).isEqualTo(401);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM audit_event WHERE action='STAFF_PASSWORD_CHANGE' AND target_id=? AND outcome='FAILURE' AND reason_code='INVALID_CREDENTIALS'",
                Integer.class, id)).isEqualTo(5);
    }
}
