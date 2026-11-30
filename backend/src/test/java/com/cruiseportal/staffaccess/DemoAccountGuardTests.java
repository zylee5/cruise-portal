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
        void aPublishedAccountCannotUploadMenuFiles() {
            String target = guarded(this);
            String other = permanent(false);
            for (String staffId : List.of(target, other)) {
                UUID id = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id=?", UUID.class, staffId);
                SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new StaffActor(id, staffId), null, List.of()));
                // The dining request rolls back after a refusal. The audit record is written in its own transaction and stays.
                new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(status -> {
                    assertThat(access.refuseDemoGuardedUpload("menu-files", UUID.randomUUID())).as(staffId).isEqualTo(staffId.equals(target));
                    status.setRollbackOnly();
                });
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='DEMO_ACCOUNT_GUARD' AND target_type='DINING_MENU' AND actor_staff_id=?",
                    Integer.class, target)).isEqualTo(1);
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
