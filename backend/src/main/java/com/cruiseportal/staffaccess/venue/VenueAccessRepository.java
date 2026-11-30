package com.cruiseportal.staffaccess.venue;

import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

/** JDBC queries for venue roles, role versions, staff venue assignments, and venue mutation receipts (F-08). */
@Repository
class VenueAccessRepository {
    private static final String ROLE_SELECT = """
            SELECT r.id, r.venue_type, r.name, r.revision,
              ARRAY(SELECT permission FROM staff_role_permission WHERE role_id = r.id ORDER BY permission),
              (SELECT count(DISTINCT staff_account_id) FROM staff_venue_assignment WHERE role_id = r.id),
              (SELECT count(DISTINCT coalesce(restaurant_id, activity_venue_id)) FROM staff_venue_assignment WHERE role_id = r.id)
            FROM staff_role r
            """;

    record RoleRow(UUID id, VenueType venueType, String name, long revision, List<String> permissions,
            long assignedStaffCount, long assignedVenueCount) {}

    record RoleAssignmentRow(UUID id, UUID accountId, String staffId, VenueType venueType, UUID venueId) {}

    record AssignedStaffRow(UUID accountId, String staffId, String state, VenueType venueType, UUID venueId) {}

    record StaffAssignmentRow(String venueType, UUID venueId, UUID roleId, String roleName) {}

    record AccountRow(UUID id, String state, long assignmentRevision) {}

    record ReceiptRow(byte[] payloadDigest, int resultStatus, String venueResultJson) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    VenueAccessRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    List<RoleRow> listRoles() {
        return queryRoles("ORDER BY r.venue_type, lower(r.name), r.id");
    }

    Optional<RoleRow> findRole(UUID id) {
        return queryRoles("WHERE r.id = ?", id).stream().findFirst();
    }

    Optional<RoleRow> lockRole(UUID id) {
        return queryRoles("WHERE r.id = ? FOR UPDATE", id).stream().findFirst();
    }

    boolean roleNameTaken(VenueType type, String name, UUID excludedId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM staff_role
                    WHERE venue_type = ? AND lower(name) = lower(?) AND id IS DISTINCT FROM ?::uuid)
                """, Boolean.class, type.name(), name, excludedId));
    }

    UUID insertRole(VenueType type, String name) {
        return jdbc.queryForObject("INSERT INTO staff_role(venue_type, name) VALUES (?, ?) RETURNING id",
                UUID.class, type.name(), name);
    }

    void updateRoleNameAndRevision(UUID id, String name) {
        jdbc.update("UPDATE staff_role SET name = ?, revision = revision + 1, updated_at = clock_timestamp() WHERE id = ?",
                name, id);
    }

    void deleteRolePermissions(UUID id) {
        jdbc.update("DELETE FROM staff_role_permission WHERE role_id = ?", id);
    }

    void saveRoleVersion(UUID id, VenueType type, long revision, String name, List<String> permissions, UUID changedBy) {
        for (String permission : permissions) {
            jdbc.update("INSERT INTO staff_role_permission(role_id, venue_type, permission) VALUES (?, ?, ?)",
                    id, type.name(), permission);
        }
        jdbc.update("INSERT INTO staff_role_version(role_id, revision, name, permissions, changed_by) VALUES (?, ?, ?, ?, ?)",
                id, revision, name, permissions.toArray(String[]::new), changedBy);
    }

    void bumpAffectedAccountRevisions(UUID roleId) {
        // Lock affected accounts in deterministic UUID order to invalidate reactivation access reviews.
        var affected = jdbc.queryForList("""
                SELECT s.id FROM staff_account s
                WHERE EXISTS (SELECT 1 FROM staff_venue_assignment a WHERE a.staff_account_id = s.id AND a.role_id = ?)
                ORDER BY s.id FOR UPDATE
                """, UUID.class, roleId);
        for (UUID accountId : affected) {
            jdbc.update("UPDATE staff_account SET revision = revision + 1 WHERE id = ?", accountId);
        }
    }

    void deleteRole(UUID id) {
        jdbc.update("DELETE FROM staff_role WHERE id = ?", id);
    }

    /** The staff who hold the role, with the account state, in Staff ID and venue order (F-08.1). */
    List<AssignedStaffRow> listRoleAssignedStaff(UUID roleId) {
        return jdbc.query("""
                SELECT s.id, s.staff_id, s.state, a.venue_type, coalesce(a.restaurant_id, a.activity_venue_id)
                FROM staff_venue_assignment a JOIN staff_account s ON s.id = a.staff_account_id
                WHERE a.role_id = ? ORDER BY s.staff_id, a.venue_type, coalesce(a.restaurant_id, a.activity_venue_id)
                """, (rs, n) -> new AssignedStaffRow(
                rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                VenueType.valueOf(rs.getString(4)), rs.getObject(5, UUID.class)), roleId);
    }

    List<RoleAssignmentRow> listRoleAssignments(UUID roleId) {
        return jdbc.query("""
                SELECT a.id, s.id, s.staff_id, a.venue_type, coalesce(a.restaurant_id, a.activity_venue_id)
                FROM staff_venue_assignment a JOIN staff_account s ON s.id = a.staff_account_id
                WHERE a.role_id = ? ORDER BY s.id, a.id
                """, (rs, n) -> new RoleAssignmentRow(
                rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), VenueType.valueOf(rs.getString(4)), rs.getObject(5, UUID.class)), roleId);
    }

    Optional<AccountRow> findAccountByStaffId(String staffId) {
        return jdbc.query("SELECT id, state, assignment_revision FROM staff_account WHERE staff_id = ?",
                (rs, n) -> new AccountRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)), staffId)
                .stream().findFirst();
    }

    Optional<AccountRow> lockAccountByStaffId(String staffId) {
        return jdbc.query("SELECT id, state, assignment_revision FROM staff_account WHERE staff_id = ? FOR UPDATE",
                (rs, n) -> new AccountRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)), staffId)
                .stream().findFirst();
    }

    List<StaffAssignmentRow> findStaffAssignments(UUID accountId) {
        return jdbc.query("""
                SELECT a.venue_type, coalesce(a.restaurant_id, a.activity_venue_id), r.id, r.name
                FROM staff_venue_assignment a JOIN staff_role r ON r.id = a.role_id
                WHERE a.staff_account_id = ?
                ORDER BY a.venue_type, coalesce(a.restaurant_id, a.activity_venue_id)
                """, (rs, n) -> new StaffAssignmentRow(rs.getString(1), rs.getObject(2, UUID.class),
                rs.getObject(3, UUID.class), rs.getString(4)), accountId);
    }

    Optional<UUID> findCurrentAssignmentRole(UUID accountId, VenueType venueType, UUID venueId) {
        String column = venueColumn(venueType);
        return jdbc.queryForList("SELECT role_id FROM staff_venue_assignment WHERE staff_account_id = ? AND "
                + column + " = ?", UUID.class, accountId, venueId).stream().findFirst();
    }

    Map<String, UUID> findCurrentAssignmentMap(UUID accountId) {
        var current = new LinkedHashMap<String, UUID>();
        jdbc.query("SELECT venue_type, coalesce(restaurant_id, activity_venue_id), role_id "
                + "FROM staff_venue_assignment WHERE staff_account_id = ?", rs -> {
            current.put(rs.getString(1) + ":" + rs.getObject(2, UUID.class), rs.getObject(3, UUID.class));
        }, accountId);
        return current;
    }

    Map<UUID, VenueType> lockRolesInOrder(UUID firstRoleId, UUID secondRoleId) {
        var locked = new HashMap<UUID, VenueType>();
        jdbc.query("SELECT id, venue_type FROM staff_role WHERE id IN (?, ?) ORDER BY id FOR UPDATE", rs -> {
            locked.put(rs.getObject(1, UUID.class), VenueType.valueOf(rs.getString(2)));
        }, firstRoleId, secondRoleId);
        return locked;
    }

    Map<UUID, VenueType> lockRolesInOrder(Collection<UUID> roleIds) {
        var locked = new HashMap<UUID, VenueType>();
        if (roleIds.isEmpty()) {
            return locked;
        }
        jdbc.query("SELECT id, venue_type FROM staff_role WHERE id = ANY(?) ORDER BY id FOR UPDATE", rs -> {
            locked.put(rs.getObject(1, UUID.class), VenueType.valueOf(rs.getString(2)));
        }, (Object) roleIds.toArray(UUID[]::new));
        return locked;
    }

    boolean lockVenueExists(VenueType type, UUID venueId) {
        String table = venueTable(type);
        return !jdbc.queryForList("SELECT id FROM " + table + " WHERE id = ? FOR KEY SHARE", UUID.class, venueId)
                .isEmpty();
    }

    int countLockedVenues(VenueType type, List<UUID> sortedIds) {
        if (sortedIds.isEmpty()) {
            return 0;
        }
        String table = venueTable(type);
        return jdbc.queryForList("SELECT id FROM " + table + " WHERE id = ANY(?) ORDER BY id FOR KEY SHARE",
                UUID.class, (Object) sortedIds.toArray(UUID[]::new)).size();
    }

    void deleteAssignment(UUID accountId, VenueType venueType, UUID venueId) {
        jdbc.update("DELETE FROM staff_venue_assignment WHERE staff_account_id = ? AND " + venueColumn(venueType) + " = ?",
                accountId, venueId);
    }

    void insertAssignment(UUID accountId, UUID roleId, VenueType venueType, UUID venueId) {
        jdbc.update("INSERT INTO staff_venue_assignment(staff_account_id, role_id, " + venueColumn(venueType) + ") VALUES (?, ?, ?)",
                accountId, roleId, venueId);
    }

    void incrementAssignmentRevisions(UUID accountId) {
        jdbc.update("UPDATE staff_account SET assignment_revision = assignment_revision + 1, revision = revision + 1 WHERE id = ?",
                accountId);
    }

    Optional<ReceiptRow> findReceipt(UUID actorAccountId, UUID mutationId) {
        return jdbc.query("""
                SELECT payload_digest, result_status, venue_result FROM staff_mutation_receipt
                WHERE actor_account_id = ? AND client_request_id = ?
                """, (rs, n) -> new ReceiptRow(
                rs.getBytes("payload_digest"), rs.getInt("result_status"), rs.getString("venue_result")),
                actorAccountId, mutationId).stream().findFirst();
    }

    void insertReceipt(UUID actorAccountId, UUID mutationId, String operation, byte[] digest, int status, Object result) {
        jdbc.update("""
                INSERT INTO staff_mutation_receipt(actor_account_id, client_request_id, operation, payload_digest,
                    result_status, venue_result)
                VALUES (?, ?, ?, ?, ?, ?::jsonb)
                """, actorAccountId, mutationId, operation, digest, status, mapper.writeValueAsString(result));
    }

    <T> T deserializeReceipt(String json, Class<T> type) {
        var node = mapper.readTree(json);
        return node.isNull() ? null : mapper.treeToValue(node, type);
    }

    private List<RoleRow> queryRoles(String suffix, Object... parameters) {
        return jdbc.query(ROLE_SELECT + suffix, (rs, n) -> new RoleRow(
                rs.getObject(1, UUID.class),
                VenueType.valueOf(rs.getString(2)),
                rs.getString(3),
                rs.getLong(4),
                List.of((String[]) rs.getArray(5).getArray()),
                rs.getLong(6),
                rs.getLong(7)), parameters);
    }

    private static String venueColumn(VenueType type) {
        return type == VenueType.RESTAURANT ? "restaurant_id" : "activity_venue_id";
    }

    private static String venueTable(VenueType type) {
        return type == VenueType.RESTAURANT ? "restaurant" : "activity_venue";
    }
}
