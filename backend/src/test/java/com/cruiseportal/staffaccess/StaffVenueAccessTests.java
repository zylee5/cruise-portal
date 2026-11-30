package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@SpringBootTest
class StaffVenueAccessTests extends StaffManagementTestSupport {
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
            inPermanentSession(session, () -> {
                assertThat(access.requireVenuePermission(first, "dining.attendance.scan").staffId()).isEqualTo(staff);
                assertThat(access.requireVenuePermission(second, "dining.menus.manage").staffId()).isEqualTo(staff);
                assertThatThrownBy(() -> access.requireVenuePermission(second, "dining.attendance.scan")).isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, UUID.fromString(unassigned)),
                        "dining.attendance.scan")).isInstanceOf(AccessDeniedException.class);
                assertThatThrownBy(() -> access.requireVenuePermission(first, "activity.sessions.manage")).isInstanceOf(IllegalArgumentException.class);
            });
            var change = previewedChange(admin, scan, "Updated " + UUID.randomUUID(), "dining.sessions.manage");
            assertThat(write("PUT", "/roles/" + scan.get("id").asString(), admin, change).status()).isEqualTo(200);
            inPermanentSession(session, () -> {
                assertThatThrownBy(() -> access.requireVenuePermission(first, "dining.attendance.scan")).isInstanceOf(AccessDeniedException.class);
                assertThat(access.requireVenuePermission(first, "dining.sessions.manage").staffId()).isEqualTo(staff);
            });
            jdbc.update("UPDATE staff_account SET state='DISABLED' WHERE staff_id=?", staff);
            assertThatThrownBy(() -> access.requireVenuePermission(first, "dining.sessions.manage")).isInstanceOf(AccessDeniedException.class);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void inPermanentSession(String sessionCookie, Runnable checks) {
        sessions.inGlobalLock(() -> {
            var locked = sessions.lockSession(sessionCookie);
            var actor = access.activeActor(locked.getAttribute("staffAccountId"));
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(actor, null, List.of()));
            checks.run();
            return null;
        });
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
    void roleAssignedStaffListsEachHolderOnceWithStateVenuesAndAudit() {
        String admin = venueAdmin();
        String twoVenues = permanent(false);
        String oneVenue = permanent(false);
        String disabled = permanent(false);
        String first = restaurant();
        String second = restaurant();
        var role = role(admin, "dining.attendance.scan");
        String roleId = role.get("id").asString();
        assertThat(assign(admin, twoVenues, first, roleId, 0).status()).isEqualTo(200);
        assertThat(assign(admin, twoVenues, second, roleId, 1).status()).isEqualTo(200);
        assertThat(assign(admin, oneVenue, first, roleId, 0).status()).isEqualTo(200);
        assertThat(assign(admin, disabled, second, roleId, 0).status()).isEqualTo(200);
        jdbc.update("UPDATE staff_account SET state='DISABLED' WHERE staff_id=?", disabled);

        var response = read("/roles/" + roleId + "/assignments", admin);
        assertThat(response.status()).isEqualTo(200);
        var items = response.body().get("items");
        assertThat(items.size()).isEqualTo(3);
        var byStaff = new LinkedHashMap<String, tools.jackson.databind.JsonNode>();
        var names = new java.util.ArrayList<String>();
        for (var item : items) {
            byStaff.put(item.get("staffId").asString(), item);
            names.add(item.get("name").asString());
            assertThat(item.get("name").asString()).startsWith("Fictional ");
        }
        assertThat(byStaff).containsOnlyKeys(twoVenues, oneVenue, disabled);
        assertThat(names).isSortedAccordingTo(java.util.Comparator.comparing((String name) -> name.toLowerCase(java.util.Locale.ROOT)));
        var both = byStaff.get(twoVenues).get("venues");
        assertThat(both.size()).isEqualTo(2);
        assertThat(List.of(both.get(0).get("venueId").asString(), both.get(1).get("venueId").asString()))
                .containsExactlyInAnyOrder(first, second);
        assertThat(both.get(0).get("venueType").asString()).isEqualTo("RESTAURANT");
        assertThat(byStaff.get(twoVenues).get("accountState").asString()).isEqualTo("ACTIVE");
        assertThat(byStaff.get(disabled).get("accountState").asString()).isEqualTo("DISABLED");

        var unassigned = role(admin, "dining.menus.manage");
        assertThat(read("/roles/" + unassigned.get("id").asString() + "/assignments", admin).body().get("items").size()).isZero();
        var missing = read("/roles/" + UUID.randomUUID() + "/assignments", admin);
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.body().get("code").asString()).isEqualTo("ROLE_NOT_FOUND");

        // Only staff.roles.manage reads the list. Account and assignment management do not.
        String assignmentAdminId = permanent(true);
        jdbc.update("""
                INSERT INTO staff_admin_permission(staff_account_id,permission) SELECT id,'staff.assignments.manage' FROM staff_account WHERE staff_id=?
                """, assignmentAdminId);
        var denied = read("/roles/" + roleId + "/assignments", login(assignmentAdminId, PASSWORD));
        assertThat(denied.status()).isEqualTo(403);
        assertThat(denied.body().get("code").asString()).isEqualTo("ACCESS_DENIED");

        assertThat(jdbc.queryForList("""
                SELECT outcome || ':' || coalesce(target_revision::text, '-') || ':' || coalesce(reason_code, '-')
                FROM audit_event WHERE action='STAFF_ROLE_ASSIGNMENTS_READ' AND target_type='STAFF_ROLE' AND target_id=? ORDER BY id
                """, String.class, roleId)).containsExactly("SUCCESS:0:-", "DENIED:-:ACCESS_DENIED");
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
            assertThat(read("/dining/restaurants", restricted).status()).isEqualTo(403);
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
}
