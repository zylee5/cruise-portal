package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.databind.node.ObjectNode;

@SpringBootTest
class StaffAccountSearchTests extends StaffManagementTestSupport {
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
    private Response search(String cookie, Map<String, Object> body) {
        return write("POST", "/accounts/search", cookie, new LinkedHashMap<>(body));
    }

    private static String marker() {
        return "ZQ" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
    }

    private String named(String admin, String name) {
        var identity = identity();
        identity.put("fullName", name);
        return create(admin, identity);
    }

    private List<String> found(Response response) {
        assertThat(response.status()).as(String.valueOf(response.body())).isEqualTo(200);
        var ids = new java.util.ArrayList<String>();
        response.body().get("items").forEach(item -> ids.add(item.get("staffId").asString()));
        return ids;
    }

}
