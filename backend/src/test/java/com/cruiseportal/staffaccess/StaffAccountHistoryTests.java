package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import tools.jackson.databind.JsonNode;

@SpringBootTest
class StaffAccountHistoryTests extends StaffManagementTestSupport {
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

    private static Map<String, JsonNode> byField(JsonNode changes) {
        var result = new LinkedHashMap<String, JsonNode>();
        changes.forEach(change -> result.put(change.get("field").asString(), change));
        return result;
    }

}
