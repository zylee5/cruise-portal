package com.cruiseportal.staffaccess.venue;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.StaffSavepoint;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import com.cruiseportal.staffaccess.authorization.VenuePermissions;
import com.cruiseportal.staffaccess.venue.VenueAccessRepository.RoleAssignmentRow;
import com.cruiseportal.staffaccess.venue.VenueAccessRepository.RoleRow;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Shared configurable venue roles and impact previews (F-08). */
@Service
class VenueRoleService {
    private static final String ROLE_PERMISSION = "staff.roles.manage";
    private static final String ASSIGNMENT_PERMISSION = StaffAccess.ASSIGNMENT_PERMISSION;

    record CreateCommand(UUID mutationId, String venueType, String name, List<String> permissions, UUID requestId) {}

    record PreviewCommand(UUID roleId, String name, List<String> permissions, UUID requestId) {}

    record ChangeCommand(UUID roleId, UUID mutationId, Long expectedRevision, Boolean confirmed,
            String name, List<String> permissions, String impactToken, UUID requestId) {}

    record DeleteCommand(UUID roleId, UUID mutationId, Long expectedRevision, Boolean confirmed, UUID requestId) {}

    record Role(UUID id, VenueType venueType, String name, long revision, List<String> permissions,
            long assignedStaffCount, long assignedVenueCount) {}

    record RoleList(List<Role> items, Map<VenueType, List<String>> permissionCatalog) {}

    record VenueTarget(VenueType venueType, UUID venueId) {}

    record AffectedStaff(String staffId, String name, List<VenueTarget> venues) {}

    record AssignedStaff(String staffId, String name, String accountState, List<VenueTarget> venues) {}

    record RoleImpact(List<AffectedStaff> affected, List<String> addedPermissions, List<String> removedPermissions,
            long revision, String impactToken) {}

    private record Proposal(String name, List<String> permissions) {}

    private final VenueAccessRepository repository;
    private final StaffAuthorization authorization;
    private final StaffIdentityProtection protection;
    private final StaffSavepoint savepoint;
    private final AuditTrail audit;

    VenueRoleService(VenueAccessRepository repository, StaffAuthorization authorization,
            StaffIdentityProtection protection, StaffSavepoint savepoint, AuditTrail audit) {
        this.repository = repository;
        this.authorization = authorization;
        this.protection = protection;
        this.savepoint = savepoint;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    RoleList list() {
        StaffActor actor = authorization.currentActor();
        List<String> administrative = authorization.administrativePermissions(actor.accountId());
        if (!administrative.contains(ROLE_PERMISSION) && !administrative.contains(ASSIGNMENT_PERMISSION)) {
            throw StaffProblem.of(403, "ACCESS_DENIED");
        }
        return new RoleList(repository.listRoles().stream().map(VenueRoleService::toRole).toList(),
                VenuePermissions.CATALOG);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    Role create(CreateCommand command) {
        StaffActor actor = requireRoleManage("STAFF_ROLE_CREATE", null, command.requestId());
        return savepoint.run(() -> {
            UUID mutationId = requireMutationId(command.mutationId());
            byte[] digest = createDigest(command);
            var existing = repository.findReceipt(actor.accountId(), mutationId);
            if (existing.isPresent()) {
                return replayRole(existing.get(), digest);
            }
            VenueType type = parseVenueType(command.venueType());
            Proposal proposal = validateProposal(command.name(), command.permissions(), type);
            requireUniqueName(type, proposal.name(), null);
            UUID id = repository.insertRole(type, proposal.name());
            repository.saveRoleVersion(id, type, 0, proposal.name(), proposal.permissions(), actor.accountId());
            Role created = toRole(repository.findRole(id).orElseThrow());
            event("STAFF_ROLE_CREATE", actor, created.id().toString(), created.revision(), command.requestId(), false);
            repository.insertReceipt(actor.accountId(), mutationId, "POST /roles", digest, 201, created);
            return created;
        });
    }

    /**
     * The staff who hold the role at one or more venues (F-08 Decision 13). The list shows staff names,
     * so each read is audited like the impact preview.
     */
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    List<AssignedStaff> assignedStaff(UUID roleId, UUID requestId) {
        StaffActor actor = requireRoleManage("STAFF_ROLE_ASSIGNMENTS_READ", roleId.toString(), requestId);
        RoleRow role = repository.findRole(roleId).orElseThrow(() -> StaffProblem.of(404, "ROLE_NOT_FOUND"));
        var byStaff = new LinkedHashMap<UUID, AssignedStaff>();
        for (var row : repository.listRoleAssignedStaff(roleId)) {
            var staff = byStaff.computeIfAbsent(row.accountId(), accountId -> new AssignedStaff(
                    row.staffId(), authorization.displayName(accountId), row.state(), new ArrayList<>()));
            staff.venues().add(new VenueTarget(row.venueType(), row.venueId()));
        }
        event("STAFF_ROLE_ASSIGNMENTS_READ", actor, roleId.toString(), role.revision(), requestId, false);
        return byStaff.values().stream()
                .sorted(Comparator.comparing((AssignedStaff staff) -> nameKey(staff.name())).thenComparing(AssignedStaff::staffId))
                .toList();
    }

    private static String nameKey(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    RoleImpact preview(PreviewCommand command) {
        StaffActor actor = requireRoleManage("STAFF_ROLE_IMPACT_READ", command.roleId().toString(), command.requestId());
        Role role = toRole(repository.lockRole(command.roleId())
                .orElseThrow(() -> StaffProblem.of(404, "ROLE_NOT_FOUND")));
        Proposal proposal = validateProposal(command.name(), command.permissions(), role.venueType());
        requireUniqueName(role.venueType(), proposal.name(), command.roleId());
        var assigned = repository.listRoleAssignments(command.roleId());
        var byStaff = new LinkedHashMap<UUID, AffectedStaff>();
        for (var assignment : assigned) {
            var staff = byStaff.computeIfAbsent(assignment.accountId(), accountId -> new AffectedStaff(
                    assignment.staffId(), authorization.displayName(accountId), new ArrayList<>()));
            staff.venues().add(new VenueTarget(assignment.venueType(), assignment.venueId()));
        }
        event("STAFF_ROLE_IMPACT_READ", actor, command.roleId().toString(), role.revision(), command.requestId(), false);
        return new RoleImpact(
                List.copyOf(byStaff.values()),
                proposal.permissions().stream().filter(p -> !role.permissions().contains(p)).toList(),
                role.permissions().stream().filter(p -> !proposal.permissions().contains(p)).toList(),
                role.revision(),
                impactToken(role, proposal, assigned));
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    Role change(ChangeCommand command) {
        StaffActor actor = authorization.currentActor();
        requireRoleManage(actor, "STAFF_ROLE_CHANGE", command.roleId().toString(), command.requestId());
        if (authorization.refuseGuardedRoleChange(command.roleId(), actor, command.requestId())) {
            throw StaffProblem.of(403, "DEMO_ACCOUNT_PROTECTED");
        }
        return savepoint.run(() -> {
            UUID mutationId = requireMutationId(command.mutationId());
            String path = "/roles/" + command.roleId();
            byte[] digest = changeDigest(path, command);
            var existing = repository.findReceipt(actor.accountId(), mutationId);
            if (existing.isPresent()) {
                return replayRole(existing.get(), digest);
            }
            StaffProblem.require(Boolean.TRUE.equals(command.confirmed()), 400, "INVALID_REQUEST");
            long expectedRevision = requireRevision(command.expectedRevision());
            StaffProblem.requireField(command.impactToken() != null, "impactToken");
            Role role = toRole(repository.lockRole(command.roleId())
                    .orElseThrow(() -> StaffProblem.of(404, "ROLE_NOT_FOUND")));
            StaffProblem.require(expectedRevision == role.revision(), 409, "PREVIEW_STALE");
            Proposal proposal = validateProposal(command.name(), command.permissions(), role.venueType());
            var assigned = repository.listRoleAssignments(command.roleId());
            StaffProblem.require(impactToken(role, proposal, assigned).equals(command.impactToken()),
                    409, "PREVIEW_STALE");
            requireUniqueName(role.venueType(), proposal.name(), command.roleId());
            repository.updateRoleNameAndRevision(command.roleId(), proposal.name());
            repository.deleteRolePermissions(command.roleId());
            repository.saveRoleVersion(command.roleId(), role.venueType(), expectedRevision + 1,
                    proposal.name(), proposal.permissions(), actor.accountId());
            if (!role.name().equals(proposal.name()) || !role.permissions().equals(proposal.permissions())) {
                repository.bumpAffectedAccountRevisions(command.roleId());
            }
            Role saved = toRole(repository.findRole(command.roleId()).orElseThrow());
            event("STAFF_ROLE_CHANGE", actor, saved.id().toString(), saved.revision(), command.requestId(), false);
            repository.insertReceipt(actor.accountId(), mutationId, "PUT " + path, digest, 200, saved);
            return saved;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    void delete(DeleteCommand command) {
        StaffActor actor = authorization.currentActor();
        requireRoleManage(actor, "STAFF_ROLE_DELETE", command.roleId().toString(), command.requestId());
        if (authorization.refuseGuardedRoleChange(command.roleId(), actor, command.requestId())) {
            throw StaffProblem.of(403, "DEMO_ACCOUNT_PROTECTED");
        }
        savepoint.run(() -> {
            UUID mutationId = requireMutationId(command.mutationId());
            String path = "/roles/" + command.roleId() + "/delete";
            byte[] digest = deleteDigest(path, command);
            var existing = repository.findReceipt(actor.accountId(), mutationId);
            if (existing.isPresent()) {
                var receipt = existing.get();
                StaffProblem.require(receipt.venueResultJson() != null
                        && MessageDigest.isEqual(digest, receipt.payloadDigest()), 409, "REQUEST_ID_REUSED");
                return null;
            }
            StaffProblem.require(Boolean.TRUE.equals(command.confirmed()), 400, "INVALID_REQUEST");
            long expectedRevision = requireRevision(command.expectedRevision());
            Role role = toRole(repository.lockRole(command.roleId())
                    .orElseThrow(() -> StaffProblem.of(404, "ROLE_NOT_FOUND")));
            StaffProblem.require(role.revision() == expectedRevision, 409, "REVISION_CONFLICT");
            StaffProblem.require(role.assignedStaffCount() == 0, 409, "ROLE_IN_USE");
            repository.deleteRole(command.roleId());
            event("STAFF_ROLE_DELETE", actor, role.id().toString(), role.revision(), command.requestId(), false);
            repository.insertReceipt(actor.accountId(), mutationId, "POST " + path, digest, 204, null);
            return null;
        });
    }

    private StaffActor requireRoleManage(String action, String targetId, UUID requestId) {
        return requireRoleManage(authorization.currentActor(), action, targetId, requestId);
    }

    private StaffActor requireRoleManage(StaffActor actor, String action, String targetId, UUID requestId) {
        if (!authorization.hasAdministrativePermission(actor, ROLE_PERMISSION)) {
            event(action, actor, targetId, null, requestId, true);
            throw StaffProblem.of(403, "ACCESS_DENIED");
        }
        return actor;
    }

    private void event(String action, StaffActor actor, String targetId, Long revision, UUID requestId, boolean denied) {
        audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), action,
                "STAFF_ROLE", targetId, denied ? "DENIED" : "SUCCESS", requestId,
                denied ? "ACCESS_DENIED" : null, revision));
    }

    private void requireUniqueName(VenueType type, String name, UUID excludedId) {
        StaffProblem.require(!repository.roleNameTaken(type, name, excludedId), 409, "ROLE_NAME_TAKEN");
    }

    private Role replayRole(VenueAccessRepository.ReceiptRow receipt, byte[] digest) {
        StaffProblem.require(receipt.venueResultJson() != null
                && MessageDigest.isEqual(digest, receipt.payloadDigest()), 409, "REQUEST_ID_REUSED");
        return repository.deserializeReceipt(receipt.venueResultJson(), Role.class);
    }

    private String impactToken(Role role, Proposal proposal, List<RoleAssignmentRow> assignments) {
        var ids = assignments.stream()
                .map(a -> List.of(a.id(), a.accountId(), a.venueType().name(), a.venueId()))
                .toList();
        return HexFormat.of().formatHex(protection.digest("role-impact-v1",
                List.of(role.id(), role.revision(), ids, proposal.name(), proposal.permissions())));
    }

    private static Role toRole(RoleRow row) {
        return new Role(row.id(), row.venueType(), row.name(), row.revision(), row.permissions(),
                row.assignedStaffCount(), row.assignedVenueCount());
    }

    private static Proposal validateProposal(String suppliedName, List<String> suppliedPermissions, VenueType type) {
        if (suppliedName == null) {
            throw StaffProblem.invalidField("name");
        }
        String name = suppliedName.strip();
        if (name.isEmpty() || name.codePointCount(0, name.length()) > 60
                || suppliedName.codePoints().anyMatch(cp -> Character.isISOControl(cp)
                        || Character.getType(cp) == Character.SURROGATE)) {
            throw StaffProblem.invalidField("name");
        }
        var accepted = VenuePermissions.CATALOG.get(type);
        var selected = new LinkedHashSet<String>();
        if (suppliedPermissions == null || suppliedPermissions.isEmpty()) {
            throw StaffProblem.invalidField("permissions");
        }
        for (String value : suppliedPermissions) {
            if (value == null || !accepted.contains(value) || !selected.add(value)) {
                throw StaffProblem.invalidField("permissions");
            }
        }
        return new Proposal(name, selected.stream().sorted().toList());
    }

    private static VenueType parseVenueType(String value) {
        if (value == null) {
            throw StaffProblem.invalidField("venueType");
        }
        try {
            return VenueType.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            throw StaffProblem.invalidField("venueType");
        }
    }

    private static UUID requireMutationId(UUID mutationId) {
        if (mutationId == null) {
            throw StaffProblem.invalidField("mutationId");
        }
        return mutationId;
    }

    private static long requireRevision(Long revision) {
        StaffProblem.require(revision != null && revision >= 0, 400, "INVALID_REQUEST");
        return revision;
    }

    byte[] createDigest(CreateCommand command) {
        var canonical = new TreeMap<String, Object>();
        canonical.put("mutationId", command.mutationId().toString());
        if (command.venueType() != null) {
            canonical.put("venueType", command.venueType());
        }
        if (command.name() != null) {
            canonical.put("name", command.name());
        }
        if (command.permissions() != null) {
            canonical.put("permissions", command.permissions());
        }
        return protection.digest("venue-mutation-v1", List.of("POST", "/roles", canonical));
    }

    byte[] changeDigest(String path, ChangeCommand command) {
        var canonical = new TreeMap<String, Object>();
        canonical.put("mutationId", command.mutationId().toString());
        if (command.expectedRevision() != null) {
            canonical.put("expectedRevision", command.expectedRevision());
        }
        if (command.confirmed() != null) {
            canonical.put("confirmed", command.confirmed());
        }
        if (command.name() != null) {
            canonical.put("name", command.name());
        }
        if (command.permissions() != null) {
            canonical.put("permissions", command.permissions());
        }
        if (command.impactToken() != null) {
            canonical.put("impactToken", command.impactToken());
        }
        return protection.digest("venue-mutation-v1", List.of("PUT", path, canonical));
    }

    byte[] deleteDigest(String path, DeleteCommand command) {
        var canonical = new TreeMap<String, Object>();
        canonical.put("mutationId", command.mutationId().toString());
        if (command.expectedRevision() != null) {
            canonical.put("expectedRevision", command.expectedRevision());
        }
        if (command.confirmed() != null) {
            canonical.put("confirmed", command.confirmed());
        }
        return protection.digest("venue-mutation-v1", List.of("POST", path, canonical));
    }
}
