package com.cruiseportal.staffaccess;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.api.StaffVenueDirectory;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static com.cruiseportal.staffaccess.StaffAccessService.error;
import static com.cruiseportal.staffaccess.StaffAccountManagement.canonical;

@Service
class StaffVenueManagement {
    private static final String ROLE_PERMISSION = "staff.roles.manage";
    private static final String ASSIGNMENT_PERMISSION = StaffVenueDirectory.ASSIGNMENT_PERMISSION;
    private static final String ASSIGNMENT_CHANGE = "STAFF_ASSIGNMENT_CHANGE";
    private static final String ROLE_SELECT = """
            SELECT r.id,r.venue_type,r.name,r.revision,
              ARRAY(SELECT permission FROM staff_role_permission WHERE role_id=r.id ORDER BY permission),
              (SELECT count(DISTINCT staff_account_id) FROM staff_venue_assignment WHERE role_id=r.id),
              (SELECT count(DISTINCT coalesce(restaurant_id,activity_venue_id)) FROM staff_venue_assignment WHERE role_id=r.id)
            FROM staff_role r
            """;

    private record Role(UUID id, VenueType venueType, String name, long revision, List<String> permissions,
                        long assignedStaffCount, long assignedVenueCount) {}
    private record Proposal(String name, List<String> permissions) {}
    private record RoleAssignment(UUID id, UUID accountId, String staffId, VenueType venueType, UUID venueId) {}
    private record Venue(VenueType venueType, UUID venueId) {}
    private record Affected(String staffId, String name, List<Venue> venues) {}
    private record Account(UUID id, String state, long assignmentRevision) {}

    private final JdbcTemplate jdbc;
    private final AuditTrail audit;
    private final StaffAccountManagement accounts;
    private final StaffIdentityProtection protection;
    private final ObjectMapper mapper;

    StaffVenueManagement(JdbcTemplate jdbc, AuditTrail audit, StaffAccountManagement accounts,
            StaffIdentityProtection protection, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.accounts = accounts;
        this.protection = protection;
        this.mapper = mapper;
    }

    StaffAccessService.Result roles(String method, String path, StaffActor actor, String json, UUID request) {
        List<String> administrative = accounts.permissions(actor.accountId());
        if (method.equals("GET")) {
            if (!administrative.contains(ROLE_PERMISSION) && !administrative.contains(ASSIGNMENT_PERMISSION)) {
                return error(403, "ACCESS_DENIED", request);
            }
            return result(200, Map.of("items", roles("ORDER BY r.venue_type,lower(r.name),r.id"),
                    "permissionCatalog", VenuePermissions.CATALOG));
        }
        String[] parts = path.split("/");
        UUID id = parts.length > 2 ? UUID.fromString(parts[2]) : null;
        String action = id == null ? "STAFF_ROLE_CREATE" : switch (method.equals("PUT") ? "change" : parts[3]) {
            case "preview" -> "STAFF_ROLE_IMPACT_READ";
            case "delete" -> "STAFF_ROLE_DELETE";
            default -> "STAFF_ROLE_CHANGE";
        };
        if (!administrative.contains(ROLE_PERMISSION)) {
            event(action, actor, id == null ? null : id.toString(), null, request, true);
            return error(403, "ACCESS_DENIED", request);
        }
        JsonNode body = mapper.readTree(json);
        try {
            if (action.equals("STAFF_ROLE_IMPACT_READ")) {
                return preview(id, body, actor, request);
            }
            var mutation = mutation(method, path, body, actor);
            if (mutation.replay() != null) {
                return mutation.replay();
            }
            Role role = switch (action) {
                case "STAFF_ROLE_CREATE" -> create(body, actor);
                case "STAFF_ROLE_DELETE" -> delete(id, body);
                default -> change(id, body, actor);
            };
            event(action, actor, role.id().toString(), role.revision(), request, false);
            var response = switch (action) {
                case "STAFF_ROLE_CREATE" -> result(201, role);
                case "STAFF_ROLE_DELETE" -> result(204, null);
                default -> result(200, role);
            };
            save(mutation, actor, response);
            return response;
        } catch (Rejected rejected) {
            return error(rejected.status, rejected.code, request);
        } catch (InvalidField invalid) {
            return StaffAccessService.invalidRequest(request, invalid.getMessage());
        }
    }

    private Role create(JsonNode body, StaffActor actor) {
        VenueType type = venueType(text(body, "venueType"));
        Proposal proposal = proposal(body, type);
        uniqueName(type, proposal.name(), null);
        UUID id = jdbc.queryForObject("INSERT INTO staff_role(venue_type,name) VALUES (?,?) RETURNING id",
                UUID.class, type.name(), proposal.name());
        saveVersion(id, type, 0, proposal, actor);
        return role(id, false);
    }

    private StaffAccessService.Result preview(UUID id, JsonNode body, StaffActor actor, UUID request) {
        Role role = role(id, true);
        Proposal proposal = proposal(body, role.venueType());
        uniqueName(role.venueType(), proposal.name(), id);
        var assigned = roleAssignments(id);
        var byStaff = new LinkedHashMap<UUID, Affected>();
        for (var assignment : assigned) {
            var staff = byStaff.computeIfAbsent(assignment.accountId(), account -> new Affected(assignment.staffId(),
                    accounts.fullName(account), new ArrayList<>()));
            staff.venues().add(new Venue(assignment.venueType(), assignment.venueId()));
        }
        event("STAFF_ROLE_IMPACT_READ", actor, id.toString(), role.revision(), request, false);
        return result(200, Map.of("affected", byStaff.values(),
                "addedPermissions", proposal.permissions().stream().filter(p -> !role.permissions().contains(p)).toList(),
                "removedPermissions", role.permissions().stream().filter(p -> !proposal.permissions().contains(p)).toList(),
                "revision", role.revision(), "impactToken", impactToken(role, proposal, assigned)));
    }

    private Role change(UUID id, JsonNode body, StaffActor actor) {
        confirmed(body);
        long revision = revision(body, "expectedRevision");
        String token = text(body, "impactToken");
        Role role = role(id, true);
        require(revision == role.revision(), 409, "PREVIEW_STALE");
        Proposal proposal = proposal(body, role.venueType());
        var assigned = roleAssignments(id);
        require(impactToken(role, proposal, assigned).equals(token), 409, "PREVIEW_STALE");
        uniqueName(role.venueType(), proposal.name(), id);
        jdbc.update("UPDATE staff_role SET name=?,revision=revision+1,updated_at=clock_timestamp() WHERE id=?", proposal.name(), id);
        jdbc.update("DELETE FROM staff_role_permission WHERE role_id=?", id);
        saveVersion(id, role.venueType(), revision + 1, proposal, actor);
        if (!role.name().equals(proposal.name()) || !role.permissions().equals(proposal.permissions())) {
            // Invalidate account revisions used to confirm a reactivation access review.
            var affected = jdbc.queryForList("""
                    SELECT s.id FROM staff_account s
                    WHERE EXISTS (SELECT 1 FROM staff_venue_assignment a WHERE a.staff_account_id=s.id AND a.role_id=?)
                    ORDER BY s.id FOR UPDATE
                    """, UUID.class, id);
            for (UUID account : affected) {
                jdbc.update("UPDATE staff_account SET revision=revision+1 WHERE id=?", account);
            }
        }
        return role(id, false);
    }

    private Role delete(UUID id, JsonNode body) {
        confirmed(body);
        long revision = revision(body, "expectedRevision");
        Role role = role(id, true);
        require(role.revision() == revision, 409, "REVISION_CONFLICT");
        require(role.assignedStaffCount() == 0, 409, "ROLE_IN_USE");
        jdbc.update("DELETE FROM staff_role WHERE id=?", id);
        return role;
    }

    private void saveVersion(UUID id, VenueType type, long revision, Proposal proposal, StaffActor actor) {
        for (String permission : proposal.permissions()) {
            jdbc.update("INSERT INTO staff_role_permission(role_id,venue_type,permission) VALUES (?,?,?)", id, type.name(), permission);
        }
        jdbc.update("INSERT INTO staff_role_version(role_id,revision,name,permissions,changed_by) VALUES (?,?,?,?,?)",
                id, revision, proposal.name(), proposal.permissions().toArray(String[]::new), actor.accountId());
    }

    private void uniqueName(VenueType type, String name, UUID excluded) {
        require(!jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM staff_role WHERE venue_type=? AND lower(name)=lower(?)
                    AND id IS DISTINCT FROM ?::uuid)
                """, Boolean.class, type.name(), name, excluded), 409, "ROLE_NAME_TAKEN");
    }

    private List<Role> roles(String suffix, Object... parameters) {
        return jdbc.query(ROLE_SELECT + suffix, (rs, n) -> new Role(rs.getObject(1, UUID.class),
                VenueType.valueOf(rs.getString(2)), rs.getString(3), rs.getLong(4),
                List.of((String[]) rs.getArray(5).getArray()), rs.getLong(6), rs.getLong(7)), parameters);
    }

    private Role role(UUID id, boolean lock) {
        var rows = roles(lock ? "WHERE r.id=? FOR UPDATE" : "WHERE r.id=?", id);
        require(!rows.isEmpty(), 404, "ROLE_NOT_FOUND");
        return rows.getFirst();
    }

    private List<RoleAssignment> roleAssignments(UUID roleId) {
        return jdbc.query("""
                SELECT a.id,s.id,s.staff_id,a.venue_type,coalesce(a.restaurant_id,a.activity_venue_id)
                FROM staff_venue_assignment a JOIN staff_account s ON s.id=a.staff_account_id
                WHERE a.role_id=? ORDER BY s.id,a.id
                """, (rs, n) -> new RoleAssignment(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), VenueType.valueOf(rs.getString(4)), rs.getObject(5, UUID.class)), roleId);
    }

    private String impactToken(Role role, Proposal proposal, List<RoleAssignment> assignments) {
        var ids = assignments.stream().map(a -> List.of(a.id(), a.accountId(), a.venueType().name(), a.venueId())).toList();
        return HexFormat.of().formatHex(protection.digest("role-impact-v1",
                List.of(role.id(), role.revision(), ids, proposal.name(), proposal.permissions())));
    }

    StaffAccessService.Result assignments(String method, String path, StaffActor actor, String json, UUID request) {
        String[] parts = path.split("/");
        String staffId = parts[2];
        boolean write = method.equals("PUT");
        if (!accounts.permissions(actor.accountId()).contains(ASSIGNMENT_PERMISSION)) {
            if (write) {
                event(ASSIGNMENT_CHANGE, actor, staffId, null, request, true);
            }
            return error(403, "ACCESS_DENIED", request);
        }
        try {
            if (!write) {
                Account account = account(staffId, false);
                return result(200, assignmentList(account.id(), account.assignmentRevision()));
            }
            JsonNode body = mapper.readTree(json);
            var mutation = mutation(method, path, body, actor);
            if (mutation.replay() != null) {
                return mutation.replay();
            }
            Map<String, Object> changed;
            if (parts.length == 4) {
                // Decision 11: the complete set of venue roles in one all-or-nothing save.
                changed = replaceAssignments(staffId, desiredAssignments(body), revision(body, "expectedAssignmentRevision"));
            } else {
                VenueRef venue = new VenueRef(venueType(parts[4]), UUID.fromString(parts[5]));
                if (!body.has("roleId")) {
                    throw new InvalidField("roleId");
                }
                UUID desiredRole = body.get("roleId").isNull() ? null : uuid(body, "roleId");
                changed = changeAssignment(staffId, venue, desiredRole, revision(body, "expectedAssignmentRevision"));
            }
            var response = result(200, changed);
            event(ASSIGNMENT_CHANGE, actor, staffId, null, request, false);
            save(mutation, actor, response);
            return response;
        } catch (Rejected rejected) {
            return error(rejected.status, rejected.code, request);
        } catch (InvalidField invalid) {
            return StaffAccessService.invalidRequest(request, invalid.getMessage());
        }
    }

    private Map<String, Object> changeAssignment(String staffId, VenueRef venue, UUID desiredRole, long expectedRevision) {
        // The shared advisory lock keeps these reads stable until the role and account rows are locked.
        Account initial = account(staffId, false);
        boolean restaurant = venue.type() == VenueType.RESTAURANT;
        String column = restaurant ? "restaurant_id" : "activity_venue_id";
        var previous = jdbc.queryForList("SELECT role_id FROM staff_venue_assignment WHERE staff_account_id=? AND "
                + column + "=?", UUID.class, initial.id(), venue.venueId());
        UUID oldRole = previous.isEmpty() ? null : previous.getFirst();
        var locked = jdbc.query("""
                SELECT id,venue_type FROM staff_role WHERE id IN (?,?) ORDER BY id FOR UPDATE
                """, (rs, n) -> Map.entry(rs.getObject(1, UUID.class), VenueType.valueOf(rs.getString(2))), oldRole, desiredRole);
        Account account = account(staffId, true);
        require(!account.state().equals("ARCHIVED"), 409, "ACCOUNT_NOT_ASSIGNABLE");
        require(account.assignmentRevision() == expectedRevision, 409, "REVISION_CONFLICT");
        if (desiredRole != null) {
            var roleType = locked.stream().filter(entry -> entry.getKey().equals(desiredRole)).map(Map.Entry::getValue).findFirst();
            require(roleType.isPresent(), 404, "ROLE_NOT_FOUND");
            if (roleType.orElseThrow() != venue.type()) {
                throw new InvalidField("roleId");
            }
        }
        String table = restaurant ? "restaurant" : "activity_venue";
        require(!jdbc.queryForList("SELECT id FROM " + table + " WHERE id=? FOR KEY SHARE", UUID.class, venue.venueId()).isEmpty(),
                404, "VENUE_NOT_FOUND");
        if (java.util.Objects.equals(oldRole, desiredRole)) {
            return assignmentList(account.id(), expectedRevision);
        }
        if (oldRole != null) {
            jdbc.update("DELETE FROM staff_venue_assignment WHERE staff_account_id=? AND " + column + "=?", account.id(), venue.venueId());
        }
        if (desiredRole != null) {
            jdbc.update("INSERT INTO staff_venue_assignment(staff_account_id,role_id," + column + ") VALUES (?,?,?)",
                    account.id(), desiredRole, venue.venueId());
        }
        jdbc.update("UPDATE staff_account SET assignment_revision=assignment_revision+1,revision=revision+1 WHERE id=?", account.id());
        return assignmentList(account.id(), expectedRevision + 1);
    }

    private record Desired(VenueType venueType, UUID venueId, UUID roleId) {}

    private static List<Desired> desiredAssignments(JsonNode body) {
        JsonNode items = body.path("assignments");
        if (!items.isArray() || items.size() > 200) {
            throw new InvalidField("assignments");
        }
        var desired = new ArrayList<Desired>();
        var venues = new HashSet<String>();
        try {
            for (JsonNode item : items) {
                if (!item.isObject()) {
                    throw new InvalidField("assignments");
                }
                var entry = new Desired(venueType(text(item, "venueType")), uuid(item, "venueId"), uuid(item, "roleId"));
                if (!venues.add(entry.venueType() + ":" + entry.venueId())) {
                    throw new InvalidField("assignments");
                }
                desired.add(entry);
            }
        } catch (InvalidField invalid) {
            throw new InvalidField("assignments");
        }
        return desired;
    }

    private Map<String, Object> replaceAssignments(String staffId, List<Desired> desired, long expectedRevision) {
        // The shared advisory lock serializes staff writes. Lock the account, then roles and venues in UUID order.
        Account account = account(staffId, true);
        require(!account.state().equals("ARCHIVED"), 409, "ACCOUNT_NOT_ASSIGNABLE");
        require(account.assignmentRevision() == expectedRevision, 409, "REVISION_CONFLICT");
        var current = new LinkedHashMap<String, UUID>();
        jdbc.query("SELECT venue_type,coalesce(restaurant_id,activity_venue_id),role_id FROM staff_venue_assignment"
                + " WHERE staff_account_id=?", rs -> {
                    current.put(rs.getString(1) + ":" + rs.getObject(2, UUID.class), rs.getObject(3, UUID.class));
                }, account.id());
        var roleIds = new TreeSet<UUID>(current.values());
        desired.forEach(entry -> roleIds.add(entry.roleId()));
        var roleTypes = new HashMap<UUID, VenueType>();
        if (!roleIds.isEmpty()) {
            jdbc.query("SELECT id,venue_type FROM staff_role WHERE id = ANY(?) ORDER BY id FOR UPDATE", rs -> {
                roleTypes.put(rs.getObject(1, UUID.class), VenueType.valueOf(rs.getString(2)));
            }, (Object) roleIds.toArray(UUID[]::new));
        }
        for (Desired entry : desired) {
            require(roleTypes.containsKey(entry.roleId()), 404, "ROLE_NOT_FOUND");
            if (roleTypes.get(entry.roleId()) != entry.venueType()) {
                throw new InvalidField("assignments");
            }
        }
        for (VenueType type : VenueType.values()) {
            var ids = desired.stream().filter(entry -> entry.venueType() == type).map(Desired::venueId).sorted().toList();
            if (ids.isEmpty()) {
                continue;
            }
            String table = type == VenueType.RESTAURANT ? "restaurant" : "activity_venue";
            var found = jdbc.queryForList("SELECT id FROM " + table + " WHERE id = ANY(?) ORDER BY id FOR KEY SHARE",
                    UUID.class, (Object) ids.toArray(UUID[]::new));
            require(found.size() == ids.size(), 404, "VENUE_NOT_FOUND");
        }
        var wanted = new LinkedHashMap<String, Desired>();
        desired.forEach(entry -> wanted.put(entry.venueType() + ":" + entry.venueId(), entry));
        boolean unchanged = current.size() == wanted.size() && wanted.entrySet().stream()
                .allMatch(entry -> entry.getValue().roleId().equals(current.get(entry.getKey())));
        if (unchanged) {
            return assignmentList(account.id(), expectedRevision);
        }
        for (var entry : current.entrySet()) {
            Desired next = wanted.get(entry.getKey());
            if (next == null || !next.roleId().equals(entry.getValue())) {
                String[] key = entry.getKey().split(":");
                String column = VenueType.valueOf(key[0]) == VenueType.RESTAURANT ? "restaurant_id" : "activity_venue_id";
                jdbc.update("DELETE FROM staff_venue_assignment WHERE staff_account_id=? AND " + column + "=?",
                        account.id(), UUID.fromString(key[1]));
            }
        }
        for (var entry : wanted.entrySet()) {
            Desired next = entry.getValue();
            if (!next.roleId().equals(current.get(entry.getKey()))) {
                String column = next.venueType() == VenueType.RESTAURANT ? "restaurant_id" : "activity_venue_id";
                jdbc.update("INSERT INTO staff_venue_assignment(staff_account_id,role_id," + column + ") VALUES (?,?,?)",
                        account.id(), next.roleId(), next.venueId());
            }
        }
        jdbc.update("UPDATE staff_account SET assignment_revision=assignment_revision+1,revision=revision+1 WHERE id=?", account.id());
        return assignmentList(account.id(), expectedRevision + 1);
    }

    private Account account(String staffId, boolean lock) {
        var rows = jdbc.query("SELECT id,state,assignment_revision FROM staff_account WHERE staff_id=?" + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> new Account(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)), staffId);
        require(!rows.isEmpty(), 404, "ACCOUNT_NOT_FOUND");
        return rows.getFirst();
    }

    private Map<String, Object> assignmentList(UUID account, long revision) {
        return Map.of("items", accounts.assignments(account), "assignmentRevision", revision);
    }

    private record Mutation(UUID id, byte[] digest, String operation, StaffAccessService.Result replay) {}

    private Mutation mutation(String method, String path, JsonNode body, StaffActor actor) {
        UUID id = uuid(body, "mutationId");
        byte[] digest = protection.digest("venue-mutation-v1", List.of(method, path, canonical(body)));
        var replay = jdbc.query("""
                SELECT payload_digest,result_status,venue_result FROM staff_mutation_receipt
                WHERE actor_account_id=? AND client_request_id=?
                """, (rs, n) -> {
                    String stored = rs.getString("venue_result");
                    require(stored != null && MessageDigest.isEqual(digest, rs.getBytes("payload_digest")), 409, "REQUEST_ID_REUSED");
                    var snapshot = mapper.readTree(stored);
                    return result(rs.getInt("result_status"), snapshot.isNull() ? null : snapshot);
                }, actor.accountId(), id);
        return new Mutation(id, digest, method + " " + path, replay.isEmpty() ? null : replay.getFirst());
    }

    private void save(Mutation mutation, StaffActor actor, StaffAccessService.Result response) {
        jdbc.update("""
                INSERT INTO staff_mutation_receipt(actor_account_id,client_request_id,operation,payload_digest,result_status,venue_result)
                VALUES (?,?,?,?,?,?::jsonb)
                """, actor.accountId(), mutation.id(), mutation.operation(), mutation.digest(), response.status(),
                mapper.writeValueAsString(response.body()));
    }

    private void event(String action, StaffActor actor, String target, Long revision, UUID request, boolean denied) {
        audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), action,
                action.equals(ASSIGNMENT_CHANGE) ? "STAFF_ACCOUNT" : "STAFF_ROLE", target,
                denied ? "DENIED" : "SUCCESS", request, denied ? "ACCESS_DENIED" : null, revision));
    }

    private static Proposal proposal(JsonNode body, VenueType type) {
        String suppliedName = text(body, "name");
        String name = suppliedName.strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 60
                || suppliedName.codePoints().anyMatch(cp -> Character.isISOControl(cp) || Character.getType(cp) == Character.SURROGATE)) {
            throw new InvalidField("name");
        }
        JsonNode supplied = body.path("permissions");
        var accepted = VenuePermissions.CATALOG.get(type);
        var selected = new LinkedHashSet<String>();
        if (!supplied.isArray() || supplied.isEmpty()) {
            throw new InvalidField("permissions");
        }
        for (JsonNode value : supplied) {
            if (!value.isString() || !accepted.contains(value.asString()) || !selected.add(value.asString())) {
                throw new InvalidField("permissions");
            }
        }
        return new Proposal(name, selected.stream().sorted().toList());
    }

    private static VenueType venueType(String value) {
        try {
            return VenueType.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            throw new InvalidField("venueType");
        }
    }

    private static String text(JsonNode body, String field) {
        if (!body.path(field).isString()) {
            throw new InvalidField(field);
        }
        return body.get(field).asString();
    }

    private static UUID uuid(JsonNode body, String field) {
        String value = text(body, field);
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException invalid) {
            throw new InvalidField(field);
        }
        throw new InvalidField(field);
    }

    private static void confirmed(JsonNode body) {
        require(body.path("confirmed").isBoolean() && body.get("confirmed").asBoolean(), 400, "INVALID_REQUEST");
    }

    private static long revision(JsonNode body, String field) {
        JsonNode value = body.path(field);
        require(value.isIntegralNumber() && value.canConvertToLong() && value.asLong() >= 0, 400, "INVALID_REQUEST");
        return value.asLong();
    }

    private static final class InvalidField extends RuntimeException {
        InvalidField(String field) {
            super(field);
        }
    }

    private static final class Rejected extends RuntimeException {
        private final int status;
        private final String code;

        Rejected(int status, String code) {
            this.status = status;
            this.code = code;
        }
    }

    private static void require(boolean valid, int status, String code) {
        if (!valid) {
            throw new Rejected(status, code);
        }
    }

    private static StaffAccessService.Result result(int status, Object body) {
        return new StaffAccessService.Result(status, body, null, null);
    }
}
