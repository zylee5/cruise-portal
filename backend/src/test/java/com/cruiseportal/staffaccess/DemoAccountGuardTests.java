package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.demo.DemoAccountGuard;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

/** F-10.8: the cloud demo guard for the published accounts (F-10 contract, Decision 13). */
class DemoAccountGuardTests {
    @Test
    void theGuardIsOffByDefaultAndOnOnlyInTheDemoProfile() {
        assertThat(new DemoAccountGuard("off", false).enabled()).isFalse();
        assertThat(new DemoAccountGuard("off", true).enabled()).isFalse();
        assertThat(new DemoAccountGuard("on", true).enabled()).isTrue();
        assertThatThrownBy(() -> new DemoAccountGuard("on", false)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("only in the demo profile");
        for (String value : new String[] {"ON", "true", "", "yes"}) {
            assertThatThrownBy(() -> new DemoAccountGuard(value, true)).as(value).isInstanceOf(IllegalStateException.class);
        }
    }

    /** Marks a new permanent account as a published demo account. */
    static String guarded(StaffManagementTestSupport support) {
        String staffId = support.permanent(false);
        support.jdbc.update("UPDATE staff_account SET demo_guarded=true WHERE staff_id=?", staffId);
        return staffId;
    }

    static Map<String, Object> disableBody(StaffManagementTestSupport support, String admin, String target) {
        var body = support.mutation(admin, target);
        body.put("state", "DISABLED");
        body.put("reason", StaffManagementTestSupport.REASON);
        return body;
    }

    @Nested
    @SpringBootTest(properties = "staff.demo-account-guard=on")
    @ActiveProfiles("demo")
    @DirtiesContext
    class GuardOn extends StaffManagementTestSupport {
        @AfterEach
        void clearSecurityContext() {
            SecurityContextHolder.clearContext();
        }

        private void assertProtected(Response response) {
            assertThat(response.status()).as(String.valueOf(response.body())).isEqualTo(403);
            assertThat(response.body().get("code").asString()).isEqualTo("DEMO_ACCOUNT_PROTECTED");
        }

        @Test
        void publishedAccountsRefuseProtectedChangesAndTheAuditLogRecordsEachRefusal() {
            String admin = venueAdmin();
            String target = guarded(this);
            String restaurant = restaurant();
            var role = role(admin, "dining.reservations.access");
            assertProtected(write("POST", "/accounts/" + target + "/status", admin, disableBody(this, admin, target)));
            assertProtected(write("POST", "/accounts/" + target + "/recovery", admin, mutation(admin, target)));
            assertProtected(write("PUT", "/accounts/" + target + "/identity", admin, Map.of("mutationId", UUID.randomUUID().toString())));
            assertProtected(assign(admin, target, restaurant, role.get("id").asString(), 0));
            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE staff_id=?", String.class, target)).isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_venue_assignment v JOIN staff_account a ON a.id=v.staff_account_id WHERE a.staff_id=?",
                    Integer.class, target)).isZero();
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM audit_event WHERE action='DEMO_ACCOUNT_GUARD' AND target_type='STAFF_ACCOUNT' AND target_id=?
                    AND outcome='DENIED' AND reason_code='DEMO_ACCOUNT_PROTECTED'
                    """, Integer.class, target)).isEqualTo(4);
            // Reads stay available, and the published account can still sign in.
            assertThat(read("/accounts/" + target, admin).status()).isEqualTo(200);
            login(target, PASSWORD);
            // A practice account has no guard.
            String practice = permanent(false);
            disable(admin, practice);
            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE staff_id=?", String.class, practice)).isEqualTo("DISABLED");
        }

        @Test
        void aRoleThatAPublishedAccountHoldsCannotChangeButAPracticeRoleCan() {
            String admin = venueAdmin();
            String target = guarded(this);
            String restaurant = restaurant();
            var held = role(admin, "dining.reservations.access");
            jdbc.update("""
                    INSERT INTO staff_venue_assignment(staff_account_id,role_id,restaurant_id)
                    SELECT id,?::uuid,?::uuid FROM staff_account WHERE staff_id=?
                    """, held.get("id").asString(), restaurant, target);
            var change = previewedChange(admin, held, "Renamed " + UUID.randomUUID(), "dining.attendance.scan");
            assertProtected(write("PUT", "/roles/" + held.get("id").asString(), admin, change));
            assertProtected(write("POST", "/roles/" + held.get("id").asString() + "/delete", admin,
                    new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID(), "expectedRevision", held.get("revision").asLong()))));
            assertThat(jdbc.queryForList("SELECT permission FROM staff_role_permission WHERE role_id=?::uuid", String.class, held.get("id").asString()))
                    .containsExactly("dining.reservations.access");
            var practice = role(admin, "dining.reservations.access");
            var practiceChange = previewedChange(admin, practice, "Renamed " + UUID.randomUUID(), "dining.attendance.scan");
            assertThat(write("PUT", "/roles/" + practice.get("id").asString(), admin, practiceChange).status()).isEqualTo(200);
        }

        @Test
        void unauthorizedCallersReceiveAccessDeniedBeforeDemoGuardProbing() {
            String admin = venueAdmin();
            String target = guarded(this);
            String ordinaryStaff = permanent(false);
            String ordinary = login(ordinaryStaff, PASSWORD);
            String restaurant = restaurant();
            var held = role(admin, "dining.reservations.access");
            jdbc.update("""
                    INSERT INTO staff_venue_assignment(staff_account_id,role_id,restaurant_id)
                    SELECT id,?::uuid,?::uuid FROM staff_account WHERE staff_id=?
                    """, held.get("id").asString(), restaurant, target);

            var responses = List.of(
                    write("PUT", "/accounts/" + target + "/identity", ordinary, Map.of("mutationId", UUID.randomUUID().toString())),
                    write("POST", "/accounts/" + target + "/status", ordinary, disableBody(this, admin, target)),
                    write("POST", "/accounts/" + target + "/recovery", ordinary, mutation(admin, target)),
                    write("PUT", "/accounts/" + target + "/assignments", ordinary, Map.of("mutationId", UUID.randomUUID().toString(),
                            "expectedAssignmentRevision", 0, "assignments", List.of())),
                    write("PUT", "/accounts/" + target + "/assignments/RESTAURANT/" + restaurant, ordinary,
                            Map.of("mutationId", UUID.randomUUID().toString(), "expectedAssignmentRevision", 0, "roleId", held.get("id").asString())),
                    write("PUT", "/roles/" + held.get("id").asString(), ordinary, Map.of("mutationId", UUID.randomUUID().toString())),
                    write("POST", "/roles/" + held.get("id").asString() + "/delete", ordinary,
                            Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", 0)));
            for (var response : responses) {
                assertThat(response.status()).as(String.valueOf(response.body())).isEqualTo(403);
                assertThat(response.body().path("code").asString()).isEqualTo("ACCESS_DENIED");
            }
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action='DEMO_ACCOUNT_GUARD' AND actor_staff_id=?",
                    Integer.class, ordinaryStaff)).isZero();
        }

        @Test
        void allAccountsRefuseMenuFileUploadsWhenGuardIsOnAndPermissionChecksRunFirst() throws Exception {
            String admin = venueAdmin();
            String target = guarded(this);
            String practice = permanent(false);
            String noPerm = permanent(false);
            String restaurant = restaurant();
            String roleId = role(admin, "dining.menus.manage").get("id").asString();
            assertThat(assign(admin, practice, restaurant, roleId, 0).status()).isEqualTo(200);
            jdbc.update("""
                    INSERT INTO staff_venue_assignment(staff_account_id,role_id,restaurant_id)
                    SELECT id,?::uuid,?::uuid FROM staff_account WHERE staff_id=?
                    """, roleId, restaurant, target);

            // Both demo_guarded=true and demo_guarded=false accounts holding dining.menus.manage get 403 DEMO_ACCOUNT_PROTECTED.
            for (String staffId : List.of(target, practice)) {
                String cookie = login(staffId, PASSWORD);
                String csrf = read("/auth/csrf", cookie).body().path("token").asString();
                var res = uploadMenuFile("/dining/restaurants/" + restaurant + "/menu-files", cookie, csrf);
                assertThat(res.getStatus()).as(staffId).isEqualTo(403);
                var body = mapper.readTree(res.getContentAsByteArray());
                assertThat(body.path("code").asString()).isEqualTo("DEMO_ACCOUNT_PROTECTED");
                assertThat(body.path("message").asString())
                        .isEqualTo("File uploads are blocked in the public demo. The seeded menus stay available.");
                assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM audit_event WHERE action='DEMO_ACCOUNT_GUARD' AND target_type='DINING_MENU' AND actor_staff_id=?",
                        Integer.class, staffId)).isEqualTo(1);
            }

            // A staff account without dining.menus.manage receives 403 ACCESS_DENIED and records no DEMO_ACCOUNT_GUARD audit row.
            String noPermCookie = login(noPerm, PASSWORD);
            String noPermCsrf = read("/auth/csrf", noPermCookie).body().path("token").asString();
            var denied = uploadMenuFile("/dining/restaurants/" + restaurant + "/menu-files", noPermCookie, noPermCsrf);
            assertThat(denied.getStatus()).isEqualTo(403);
            assertThat(mapper.readTree(denied.getContentAsByteArray()).path("code").asString()).isEqualTo("ACCESS_DENIED");
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM audit_event WHERE action='DEMO_ACCOUNT_GUARD' AND actor_staff_id=?",
                    Integer.class, noPerm)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_file WHERE restaurant_id=?::uuid",
                    Integer.class, restaurant)).isZero();
        }

        private org.springframework.mock.web.MockHttpServletResponse uploadMenuFile(String path, String cookie, String csrf)
                throws Exception {
            var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(webContext)
                    .addFilters(chain).build();
            return mvc.perform(servletContext -> {
                var request = new org.springframework.mock.web.MockHttpServletRequest(servletContext, "POST",
                        "/api/v1/staff" + path);
                request.setSecure(true);
                request.setCookies(new jakarta.servlet.http.Cookie("STAFF_SESSION", cookie));
                request.addHeader("X-CSRF-TOKEN", csrf);
                request.setContentType("multipart/form-data; boundary=menu-boundary");
                request.setContent(("--menu-boundary\r\nContent-Disposition: form-data; name=\"mutationId\"\r\n\r\n"
                        + UUID.randomUUID()
                        + "\r\n--menu-boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"menu.png\"\r\n"
                        + "Content-Type: image/png\r\n\r\nPNG\r\n--menu-boundary--\r\n")
                        .getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                return request;
            }).andReturn().getResponse();
        }
    }

    @Nested
    @SpringBootTest
    class GuardOff extends StaffManagementTestSupport {
        @AfterEach
        void clearSecurityContext() {
            SecurityContextHolder.clearContext();
        }

        @Test
        void withTheGuardOffAMarkedAccountBehavesNormally() {
            String admin = venueAdmin();
            String target = guarded(this);
            disable(admin, target);
            assertThat(jdbc.queryForObject("SELECT state FROM staff_account WHERE staff_id=?", String.class, target)).isEqualTo("DISABLED");
            UUID id = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, target);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new StaffActor(id, target), null, List.of()));
            assertThat(access.refuseDemoGuardedUpload("menu-files", UUID.randomUUID())).isFalse();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='DEMO_ACCOUNT_GUARD' AND target_id=?", Integer.class, target)).isZero();
        }
    }
}
