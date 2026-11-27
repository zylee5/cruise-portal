package com.cruiseportal.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.cruiseportal.staffaccess.StaffFixtureSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** F-10.8: the published dataset (F-10 contract, Decision 10). Each test rolls back, so other tests keep their data. */
@SpringBootTest
class DemoSeederTests {
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @TempDir Path directory;

    private void seeded(Consumer<JdbcTemplate> checks) throws Exception {
        var key = directory.resolve("pin-lookup.key");
        Files.writeString(key, Base64.getEncoder().encodeToString(new byte[32]));
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.execute((ConnectionCallback<String>) db -> {
                try {
                    return DemoSeeder.seed(db, key.toString());
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
            checks.accept(jdbc);
            status.setRollbackOnly();
        });
    }

    @Test
    void publishedAccountsHaveFixedStaffIdsRolesAndPasswords() throws Exception {
        seeded(db -> {
            var encoder = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);
            for (int n = 0; n < 6; n++) {
                var person = DemoSeeder.STAFF.get(n);
                String staffId = String.format("STAFF-%06d", n + 1);
                String hash = db.queryForObject("""
                        SELECT c.password_hash FROM staff_account a JOIN staff_credential c ON c.staff_account_id=a.id
                        WHERE a.staff_id=? AND a.state='ACTIVE' AND c.kind='PERMANENT' AND a.current_identity_id IS NOT NULL
                        """, String.class, staffId);
                assertThat(encoder.matches(person.password(), hash)).as(staffId).isTrue();
                var admin = db.queryForList("SELECT permission FROM staff_admin_permission p JOIN staff_account a ON a.id=p.staff_account_id WHERE a.staff_id=? ORDER BY 1",
                        String.class, staffId);
                var venue = db.queryForList("""
                        SELECT r.name || ':' || string_agg(p.permission, ',' ORDER BY p.permission) FROM staff_venue_assignment v
                        JOIN staff_account a ON a.id=v.staff_account_id JOIN restaurant r ON r.id=v.restaurant_id
                        JOIN staff_role_permission p ON p.role_id=v.role_id WHERE a.staff_id=? GROUP BY r.name
                        """, String.class, staffId);
                switch (person.kind()) {
                    case ADMINISTRATOR -> {
                        assertThat(admin).containsExactly("audit.read", "dining.restaurants.manage", "staff.accounts.manage",
                                "staff.assignments.manage", "staff.roles.manage");
                        assertThat(venue).isEmpty();
                    }
                    case MANAGER -> assertThat(venue).containsExactly(person.restaurant()
                            + ":dining.menus.manage,dining.reservations.access,dining.sessions.manage");
                    case HOST -> assertThat(venue).containsExactly(person.restaurant() + ":dining.attendance.scan,dining.reservations.access");
                    default -> throw new AssertionError("Published accounts are the first six");
                }
                if (person.kind() != DemoSeeder.Kind.ADMINISTRATOR) {
                    assertThat(admin).isEmpty();
                }
            }
            assertThat(db.queryForObject("SELECT count(*) FROM staff_account", Integer.class)).isEqualTo(DemoSeeder.STAFF.size());
        });
    }

    @Test
    void publishedPasswordsMeetThePasswordRules() {
        for (var person : DemoSeeder.STAFF.subList(0, 6)) {
            assertThatCode(() -> StaffFixtureSupport.checkPassword(person.password())).as(person.name()).doesNotThrowAnyException();
        }
        assertThat(DemoSeeder.STAFF.subList(6, DemoSeeder.STAFF.size())).allSatisfy(person -> assertThat(person.password()).isNull());
    }

    @Test
    void aSecondRunReplacesEverythingWithTheSameIdsAndClearsAppendOnlyTables() throws Exception {
        var key = directory.resolve("pin-lookup.key");
        Files.writeString(key, Base64.getEncoder().encodeToString(new byte[32]));
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.execute((ConnectionCallback<String>) db -> {
                try {
                    DemoSeeder.seed(db, key.toString());
                    return null;
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
            checkPassengerCredentials();
            var counts = counts();
            var staffIds = jdbc.queryForList("SELECT staff_id || ':' || id FROM staff_account ORDER BY staff_id", String.class);
            jdbc.update("INSERT INTO audit_event(occurred_at,action,target_type,target_id,outcome,request_id) "
                    + "VALUES (clock_timestamp(),'STAFF_LOCAL_PASSWORD_RESET','STAFF_ACCOUNT','STAFF-000001','SUCCESS',?)", UUID.randomUUID());
            jdbc.execute((ConnectionCallback<String>) db -> {
                try {
                    DemoSeeder.seed(db, key.toString());
                    return null;
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
            checkPassengerCredentials();
            assertThat(counts()).isEqualTo(counts);
            assertThat(jdbc.queryForList("SELECT staff_id FROM staff_account ORDER BY staff_id", String.class))
                    .containsExactlyElementsOf(staffIds.stream().map(row -> row.substring(0, row.indexOf(':'))).toList());
            assertThat(jdbc.queryForList("SELECT staff_id || ':' || id FROM staff_account ORDER BY staff_id", String.class)).doesNotContainAnyElementsOf(staffIds);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='STAFF_LOCAL_PASSWORD_RESET'", Integer.class)).isZero();
            status.setRollbackOnly();
        });
    }

    private void checkPassengerCredentials() {
        var published = List.of(DemoSeeder.GROUP_ONE.reference(), DemoSeeder.GROUP_TWO.reference(), DemoSeeder.INELIGIBLE.reference());
        var mismatches = jdbc.queryForList("""
                SELECT g.booking_reference FROM passenger_passenger p JOIN passenger_booking_group g ON g.id=p.booking_group_id
                LEFT JOIN passenger_credential c ON c.passenger_id=p.id AND c.state='ACTIVE'
                LEFT JOIN passenger_cruise_card card ON card.passenger_id=p.id AND card.revoked_at IS NULL
                WHERE card.passenger_id IS NULL OR ((g.booking_reference IN (?,?,?)) <> (c.passenger_id IS NOT NULL))
                """, String.class, published.toArray());
        assertThat(mismatches).as("credential and card eligibility after reset").isEmpty();
    }

    private List<Integer> counts() {
        var counts = new ArrayList<Integer>();
        for (String table : List.of("staff_account", "staff_identity_version", "passenger_passenger", "passenger_credential", "passenger_cruise_card",
                "dining_session", "dining_reservation", "dining_reservation_attendee", "dining_reservation_history", "dining_entry", "dining_menu", "audit_event")) {
            counts.add(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class));
        }
        return counts;
    }

    @Test
    void passengersFollowTheDiningRulesAndTheIneligiblePassengerIsInactive() throws Exception {
        seeded(db -> {
            assertThat(db.queryForObject("""
                    SELECT count(*) FROM (SELECT a.passenger_id,s.session_date,s.meal_period FROM dining_reservation_attendee a
                    JOIN dining_session s ON s.id=a.session_id WHERE a.status IN ('ACTIVE','RELEASED')
                    GROUP BY 1,2,3 HAVING count(*)>1) duplicate
                    """, Integer.class)).as("one place for each meal period on each date").isZero();
            assertThat(db.queryForObject("""
                    SELECT count(*) FROM dining_reservation r JOIN passenger_passenger p ON p.id=r.manager_id
                    WHERE p.birth_date > (current_date - interval '18 years')
                    """, Integer.class)).as("only adults manage reservations").isZero();
            assertThat(db.queryForObject("SELECT participation_active FROM passenger_passenger WHERE given_name='Rajesh Kumar'", Boolean.class)).isFalse();
            for (String reference : List.of(DemoSeeder.GROUP_ONE.reference(), DemoSeeder.GROUP_TWO.reference())) {
                assertThat(db.queryForObject("""
                        SELECT count(*) FROM dining_reservation r JOIN dining_session s ON s.id=r.session_id
                        JOIN passenger_passenger p ON p.id=r.manager_id JOIN passenger_booking_group g ON g.id=p.booking_group_id
                        WHERE g.booking_reference=? AND r.status='ACTIVE' AND s.session_date=(clock_timestamp() AT TIME ZONE s.timezone)::date
                        """, Integer.class, reference)).as(reference + " has reservations today").isEqualTo(3);
            }
            assertThat(db.queryForList("SELECT DISTINCT admission FROM dining_entry", String.class))
                    .containsExactlyInAnyOrder("ON_TIME", "LATE", "WALK_IN", "EXCEPTION");
            assertThat(db.queryForObject("SELECT count(*) FROM dining_reservation WHERE status='CANCELLED'", Integer.class)).isEqualTo(1);
            assertThat(db.queryForObject("SELECT count(*) FROM dining_reservation_attendee WHERE status='RELEASED'", Integer.class)).isEqualTo(3);
        });
    }

    @Test
    void sittingsCoverTheServerRunningHours() {
        for (var time = LocalTime.of(8, 30); !time.isAfter(LocalTime.of(20, 0)); time = time.plusMinutes(5)) {
            var now = time;
            assertThat(DemoSeeder.SITTINGS).as(now.toString()).anySatisfy(sitting -> {
                assertThat(LocalTime.parse(sitting.start())).isBeforeOrEqualTo(now);
                assertThat(LocalTime.parse(sitting.end())).isAfterOrEqualTo(now);
            });
        }
    }

    @Test
    void visibleNamesContainNoDemoWording() throws Exception {
        seeded(db -> {
            var names = new ArrayList<String>();
            names.addAll(db.queryForList("SELECT name FROM voyage_ship UNION ALL SELECT name FROM voyage_voyage UNION ALL SELECT label FROM voyage_cabin", String.class));
            names.addAll(db.queryForList("SELECT name FROM restaurant UNION ALL SELECT name FROM activity_venue UNION ALL SELECT name FROM staff_role", String.class));
            names.addAll(db.queryForList("SELECT given_name || ' ' || surname || ' ' || booking_reference FROM passenger_passenger p JOIN passenger_booking_group g ON g.id=p.booking_group_id", String.class));
            names.addAll(db.queryForList("SELECT name || ' ' || content::text || ' ' || coalesce(note,'') FROM dining_menu", String.class));
            names.addAll(DemoSeeder.STAFF.stream().map(person -> person.name() + " " + person.document() + " " + person.password()).toList());
            assertThat(names).isNotEmpty().allSatisfy(name -> assertThat(name).doesNotContainIgnoringCase("demo")
                    .doesNotContainIgnoringCase("test").doesNotContainIgnoringCase("fictional").doesNotContainIgnoringCase("sample"));
        });
    }
}
