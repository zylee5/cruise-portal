package com.cruiseportal.staffaccess.authorization;

import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffActor;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC queries for staff identity resolution, administrative and venue permissions, and demo-guard checks. */
@Repository
class StaffAccessRepository {
    record CurrentIdentityRow(UUID accountId, UUID versionId, byte[] nonce, byte[] ciphertext) {}

    private final JdbcTemplate jdbc;

    StaffAccessRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<CurrentIdentityRow> findCurrentIdentity(UUID accountId) {
        return jdbc.query("""
                SELECT v.staff_account_id, v.id, v.nonce, v.ciphertext
                FROM staff_account a JOIN staff_identity_version v ON v.id = a.current_identity_id
                WHERE a.id = ?
                """, (rs, n) -> new CurrentIdentityRow(
                rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBytes(3), rs.getBytes(4)),
                accountId).stream().findFirst();
    }

    List<String> adminPermissions(UUID accountId) {
        return jdbc.queryForList(
                "SELECT permission FROM staff_admin_permission WHERE staff_account_id=? ORDER BY permission",
                String.class, accountId);
    }

    String findStaffId(UUID accountId) {
        return jdbc.queryForObject("SELECT staff_id FROM staff_account WHERE id=?", String.class, accountId);
    }

    Optional<StaffActor> findActiveActor(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return jdbc.query("SELECT id, staff_id FROM staff_account WHERE id=?::uuid AND state='ACTIVE'",
                (rs, n) -> new StaffActor(rs.getObject(1, UUID.class), rs.getString(2)), id)
                .stream().findFirst();
    }

    Optional<StaffActor> findTemporaryActor(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return jdbc.query("""
                SELECT a.id, a.staff_id FROM staff_account a
                JOIN staff_credential c ON c.staff_account_id = a.id
                WHERE a.id = ?::uuid AND a.state IN ('PENDING_ACTIVATION', 'ACTIVE')
                  AND c.kind = 'TEMPORARY' AND c.expires_at > clock_timestamp()
                """, (rs, n) -> new StaffActor(rs.getObject(1, UUID.class), rs.getString(2)), id)
                .stream().findFirst();
    }

    boolean hasAdminPermission(UUID accountId, String permission) {
        return jdbc.queryForObject("SELECT count(*) FROM staff_admin_permission WHERE staff_account_id=? AND permission=?",
                Integer.class, accountId, permission) > 0;
    }

    List<UUID> venuesWithPermission(UUID accountId, VenueType type, String permission) {
        return jdbc.query("""
                SELECT coalesce(a.restaurant_id, a.activity_venue_id)
                FROM staff_venue_assignment a
                JOIN staff_role_permission p ON p.role_id = a.role_id
                WHERE a.staff_account_id = ? AND a.venue_type = ? AND p.permission = ?
                ORDER BY 1
                """, (rs, n) -> rs.getObject(1, UUID.class), accountId, type.name(), permission);
    }

    boolean hasVenuePermission(UUID accountId, VenueType type, UUID venueId, String permission) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM staff_account s
                    JOIN staff_venue_assignment a ON a.staff_account_id = s.id
                    JOIN staff_role_permission p ON p.role_id = a.role_id
                    WHERE s.id = ? AND s.state = 'ACTIVE' AND a.venue_type = ?
                      AND coalesce(a.restaurant_id, a.activity_venue_id) = ? AND p.permission = ?)
                """, Boolean.class, accountId, type.name(), venueId, permission));
    }

    List<String> distinctRoleNames(UUID accountId) {
        return jdbc.queryForList("""
                SELECT DISTINCT r.name FROM staff_venue_assignment a JOIN staff_role r ON r.id = a.role_id
                WHERE a.staff_account_id = ? ORDER BY r.name LIMIT 2
                """, String.class, accountId);
    }

    boolean isDemoGuardedByStaffId(String staffId) {
        return Boolean.TRUE.equals(jdbc.query("SELECT demo_guarded FROM staff_account WHERE staff_id=?",
                rs -> rs.next() ? rs.getBoolean(1) : null, staffId));
    }

    boolean isDemoGuardedByAccountId(UUID accountId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT demo_guarded FROM staff_account WHERE id=?", Boolean.class, accountId));
    }

    boolean isRoleDemoGuarded(UUID roleId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM staff_venue_assignment v
                    JOIN staff_account a ON a.id = v.staff_account_id
                    WHERE v.role_id = ? AND a.demo_guarded)
                """, Boolean.class, roleId));
    }
}
