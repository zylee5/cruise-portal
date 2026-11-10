package com.cruiseportal.fixtures;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@Transactional
class StaffFixtureLoaderTests {
    @Autowired private JdbcTemplate jdbc;

    @Test
    void freshDemoRoleIncludesBothPermissionsAndRepeatedCompletionAddsNoHistory() {
        UUID account = account();
        load(account);
        UUID role = role(account);
        assertThat(permissions(role)).containsExactly("dining.reservations.access", "dining.sessions.manage");
        assertThat(jdbc.queryForList("SELECT revision FROM staff_role_version WHERE role_id=?", Long.class, role)).containsExactly(0L);
        assertThat(jdbc.queryForObject("SELECT assignment_revision FROM staff_account WHERE id=?", Long.class, account)).isEqualTo(1);
        load(account);
        assertThat(jdbc.queryForList("SELECT revision FROM staff_role_version WHERE role_id=?", Long.class, role)).containsExactly(0L);
        assertThat(jdbc.queryForObject("SELECT assignment_revision FROM staff_account WHERE id=?", Long.class, account)).isEqualTo(1);
    }

    @Test
    void existingRoleKeepsItsGrantsAndImmutableHistoryWhenReservationAccessIsAdded() {
        UUID account = account();
        UUID restaurant = jdbc.queryForObject("""
                INSERT INTO restaurant(name) VALUES ('Fictional Coral Dining')
                ON CONFLICT (lower(name)) DO UPDATE SET name=excluded.name RETURNING id
                """, UUID.class);
        UUID role = jdbc.queryForObject("INSERT INTO staff_role(venue_type,name) VALUES ('RESTAURANT',?) RETURNING id",
                UUID.class, "Existing demo " + UUID.randomUUID());
        for (String permission : List.of("dining.sessions.manage", "dining.menus.manage")) {
            jdbc.update("INSERT INTO staff_role_permission(role_id,venue_type,permission) VALUES (?,'RESTAURANT',?)", role, permission);
        }
        jdbc.update("""
                INSERT INTO staff_role_version(role_id,revision,name,permissions,changed_by)
                SELECT id,revision,name,ARRAY['dining.menus.manage','dining.sessions.manage'],? FROM staff_role WHERE id=?
                """, account, role);
        jdbc.update("INSERT INTO staff_venue_assignment(staff_account_id,role_id,restaurant_id) VALUES (?,?,?)", account, role, restaurant);
        String original = jdbc.queryForObject("SELECT row_to_json(v)::text FROM staff_role_version v WHERE role_id=?", String.class, role);
        load(account);
        assertThat(role(account)).isEqualTo(role);
        assertThat(permissions(role)).containsExactly("dining.menus.manage", "dining.reservations.access", "dining.sessions.manage");
        assertThat(jdbc.queryForList("SELECT revision FROM staff_role_version WHERE role_id=? ORDER BY revision", Long.class, role))
                .containsExactly(0L, 1L);
        assertThat(jdbc.queryForObject("SELECT row_to_json(v)::text FROM staff_role_version v WHERE role_id=? AND revision=0", String.class, role))
                .isEqualTo(original);
        assertThat(jdbc.queryForObject("SELECT permissions::text FROM staff_role_version WHERE role_id=? AND revision=1", String.class, role))
                .isEqualTo("{dining.menus.manage,dining.reservations.access,dining.sessions.manage}");
        load(account);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_role_version WHERE role_id=?", Integer.class, role)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT assignment_revision FROM staff_account WHERE id=?", Long.class, account)).isZero();
    }

    private UUID account() {
        return jdbc.queryForObject("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING id", UUID.class);
    }

    private UUID role(UUID account) {
        return jdbc.queryForObject("""
                SELECT role_id FROM staff_venue_assignment a JOIN restaurant r ON r.id=a.restaurant_id
                WHERE a.staff_account_id=? AND lower(r.name)='fictional coral dining'
                """, UUID.class, account);
    }

    private List<String> permissions(UUID role) {
        return jdbc.queryForList("SELECT permission FROM staff_role_permission WHERE role_id=? ORDER BY permission", String.class, role);
    }

    private void load(UUID account) {
        jdbc.execute((ConnectionCallback<Void>) db -> {
            StaffFixtureLoader.loadVenues(db, account);
            return null;
        });
    }
}
