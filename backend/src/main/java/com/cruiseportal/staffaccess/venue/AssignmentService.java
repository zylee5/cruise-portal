package com.cruiseportal.staffaccess.venue;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.StaffSavepoint;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import com.cruiseportal.staffaccess.venue.VenueAccessRepository.AccountRow;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Staff venue-role assignments, single and bulk all-or-nothing saves (F-08). */
@Service
class AssignmentService {
    private static final String ASSIGNMENT_PERMISSION = StaffAccess.ASSIGNMENT_PERMISSION;
    private static final String ASSIGNMENT_CHANGE = "STAFF_ASSIGNMENT_CHANGE";

    record AssignmentEntryInput(String venueType, UUID venueId, UUID roleId) {}

    record ReplaceCommand(String staffId, UUID mutationId, Long expectedAssignmentRevision,
            List<AssignmentEntryInput> assignments, UUID requestId) {}

    record SingleCommand(String staffId, String venueType, UUID venueId, UUID mutationId,
            Long expectedAssignmentRevision, Optional<UUID> roleId, UUID requestId) {}

    record AssignmentItem(String venueType, UUID venueId, UUID roleId, String roleName) {}

    record AssignmentList(List<AssignmentItem> items, long assignmentRevision) {}

    private record Desired(VenueType venueType, UUID venueId, UUID roleId) {}

    private final VenueAccessRepository repository;
    private final StaffAuthorization authorization;
    private final StaffIdentityProtection protection;
    private final StaffSavepoint savepoint;
    private final AuditTrail audit;

    AssignmentService(VenueAccessRepository repository, StaffAuthorization authorization,
            StaffIdentityProtection protection, StaffSavepoint savepoint, AuditTrail audit) {
        this.repository = repository;
        this.authorization = authorization;
        this.protection = protection;
        this.savepoint = savepoint;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    AssignmentList list(String staffId) {
        StaffActor actor = authorization.currentActor();
        if (!authorization.hasAdministrativePermission(actor, ASSIGNMENT_PERMISSION)) {
            throw StaffProblem.of(403, "ACCESS_DENIED");
        }
        AccountRow account = repository.findAccountByStaffId(staffId)
                .orElseThrow(() -> StaffProblem.of(404, "ACCOUNT_NOT_FOUND"));
        return assignmentList(account.id(), account.assignmentRevision());
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    AssignmentList replaceAll(ReplaceCommand command) {
        StaffActor actor = authorization.currentActor();
        if (authorization.refuseGuardedAccountChange(command.staffId(), actor, command.requestId())) {
            throw StaffProblem.of(403, "DEMO_ACCOUNT_PROTECTED");
        }
        if (!authorization.hasAdministrativePermission(actor, ASSIGNMENT_PERMISSION)) {
            auditAssignment(actor, command.staffId(), command.requestId(), true);
            throw StaffProblem.of(403, "ACCESS_DENIED");
        }
        return savepoint.run(() -> {
            UUID mutationId = requireMutationId(command.mutationId());
            String path = "/accounts/" + command.staffId() + "/assignments";
            byte[] digest = replaceDigest(path, command);
            var existing = repository.findReceipt(actor.accountId(), mutationId);
            if (existing.isPresent()) {
                return replayAssignments(existing.get(), digest);
            }
            List<Desired> desired = validateDesired(command.assignments());
            long expectedRevision = requireRevision(command.expectedAssignmentRevision());
            AssignmentList result = executeReplace(command.staffId(), desired, expectedRevision);
            auditAssignment(actor, command.staffId(), command.requestId(), false);
            repository.insertReceipt(actor.accountId(), mutationId, "PUT " + path, digest, 200, result);
            return result;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    AssignmentList changeSingle(SingleCommand command) {
        StaffActor actor = authorization.currentActor();
        if (authorization.refuseGuardedAccountChange(command.staffId(), actor, command.requestId())) {
            throw StaffProblem.of(403, "DEMO_ACCOUNT_PROTECTED");
        }
        if (!authorization.hasAdministrativePermission(actor, ASSIGNMENT_PERMISSION)) {
            auditAssignment(actor, command.staffId(), command.requestId(), true);
            throw StaffProblem.of(403, "ACCESS_DENIED");
        }
        return savepoint.run(() -> {
            UUID mutationId = requireMutationId(command.mutationId());
            String path = "/accounts/" + command.staffId() + "/assignments/" + command.venueType() + "/" + command.venueId();
            byte[] digest = singleDigest(path, command);
            var existing = repository.findReceipt(actor.accountId(), mutationId);
            if (existing.isPresent()) {
                return replayAssignments(existing.get(), digest);
            }
            VenueType type = parseVenueType(command.venueType(), "venueType");
            if (command.roleId() == null) {
                throw StaffProblem.invalidField("roleId");
            }
            UUID desiredRole = command.roleId().orElse(null);
            long expectedRevision = requireRevision(command.expectedAssignmentRevision());
            AssignmentList result = executeSingle(command.staffId(), new VenueRef(type, command.venueId()),
                    desiredRole, expectedRevision);
            auditAssignment(actor, command.staffId(), command.requestId(), false);
            repository.insertReceipt(actor.accountId(), mutationId, "PUT " + path, digest, 200, result);
            return result;
        });
    }

    private AssignmentList executeSingle(String staffId, VenueRef venue, UUID desiredRole, long expectedRevision) {
        // The shared advisory lock keeps these reads stable until the role and account rows are locked.
        AccountRow initial = repository.findAccountByStaffId(staffId)
                .orElseThrow(() -> StaffProblem.of(404, "ACCOUNT_NOT_FOUND"));
        UUID oldRole = repository.findCurrentAssignmentRole(initial.id(), venue.type(), venue.venueId()).orElse(null);
        var lockedRoles = repository.lockRolesInOrder(oldRole, desiredRole);
        AccountRow account = repository.lockAccountByStaffId(staffId)
                .orElseThrow(() -> StaffProblem.of(404, "ACCOUNT_NOT_FOUND"));
        StaffProblem.require(!"ARCHIVED".equals(account.state()), 409, "ACCOUNT_NOT_ASSIGNABLE");
        StaffProblem.require(account.assignmentRevision() == expectedRevision, 409, "REVISION_CONFLICT");
        if (desiredRole != null) {
            VenueType roleType = lockedRoles.get(desiredRole);
            StaffProblem.require(roleType != null, 404, "ROLE_NOT_FOUND");
            if (roleType != venue.type()) {
                throw StaffProblem.invalidField("roleId");
            }
        }
        StaffProblem.require(repository.lockVenueExists(venue.type(), venue.venueId()), 404, "VENUE_NOT_FOUND");
        if (Objects.equals(oldRole, desiredRole)) {
            return assignmentList(account.id(), expectedRevision);
        }
        if (oldRole != null) {
            repository.deleteAssignment(account.id(), venue.type(), venue.venueId());
        }
        if (desiredRole != null) {
            repository.insertAssignment(account.id(), desiredRole, venue.type(), venue.venueId());
        }
        repository.incrementAssignmentRevisions(account.id());
        return assignmentList(account.id(), expectedRevision + 1);
    }

    private AssignmentList executeReplace(String staffId, List<Desired> desired, long expectedRevision) {
        // Lock the account, then roles and venues in UUID order.
        AccountRow account = repository.lockAccountByStaffId(staffId)
                .orElseThrow(() -> StaffProblem.of(404, "ACCOUNT_NOT_FOUND"));
        StaffProblem.require(!"ARCHIVED".equals(account.state()), 409, "ACCOUNT_NOT_ASSIGNABLE");
        StaffProblem.require(account.assignmentRevision() == expectedRevision, 409, "REVISION_CONFLICT");
        var current = repository.findCurrentAssignmentMap(account.id());
        var roleIds = new TreeSet<UUID>(current.values());
        desired.forEach(entry -> roleIds.add(entry.roleId()));
        var roleTypes = repository.lockRolesInOrder(roleIds);
        for (Desired entry : desired) {
            StaffProblem.require(roleTypes.containsKey(entry.roleId()), 404, "ROLE_NOT_FOUND");
            if (roleTypes.get(entry.roleId()) != entry.venueType()) {
                throw StaffProblem.invalidField("assignments");
            }
        }
        for (VenueType type : VenueType.values()) {
            var ids = desired.stream().filter(entry -> entry.venueType() == type).map(Desired::venueId).sorted().toList();
            if (!ids.isEmpty()) {
                StaffProblem.require(repository.countLockedVenues(type, ids) == ids.size(), 404, "VENUE_NOT_FOUND");
            }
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
                repository.deleteAssignment(account.id(), VenueType.valueOf(key[0]), UUID.fromString(key[1]));
            }
        }
        for (var entry : wanted.entrySet()) {
            Desired next = entry.getValue();
            if (!next.roleId().equals(current.get(entry.getKey()))) {
                repository.insertAssignment(account.id(), next.roleId(), next.venueType(), next.venueId());
            }
        }
        repository.incrementAssignmentRevisions(account.id());
        return assignmentList(account.id(), expectedRevision + 1);
    }

    private AssignmentList assignmentList(UUID accountId, long revision) {
        var items = repository.findStaffAssignments(accountId).stream()
                .map(row -> new AssignmentItem(row.venueType(), row.venueId(), row.roleId(), row.roleName()))
                .toList();
        return new AssignmentList(items, revision);
    }

    private AssignmentList replayAssignments(VenueAccessRepository.ReceiptRow receipt, byte[] digest) {
        StaffProblem.require(receipt.venueResultJson() != null
                && MessageDigest.isEqual(digest, receipt.payloadDigest()), 409, "REQUEST_ID_REUSED");
        return repository.deserializeReceipt(receipt.venueResultJson(), AssignmentList.class);
    }

    private void auditAssignment(StaffActor actor, String staffId, UUID requestId, boolean denied) {
        audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), ASSIGNMENT_CHANGE,
                "STAFF_ACCOUNT", staffId, denied ? "DENIED" : "SUCCESS", requestId,
                denied ? "ACCESS_DENIED" : null, null));
    }

    private static List<Desired> validateDesired(List<AssignmentEntryInput> input) {
        if (input == null || input.size() > 200) {
            throw StaffProblem.invalidField("assignments");
        }
        var desired = new ArrayList<Desired>();
        var venues = new HashSet<String>();
        for (AssignmentEntryInput item : input) {
            if (item == null || item.venueType() == null || item.venueId() == null || item.roleId() == null) {
                throw StaffProblem.invalidField("assignments");
            }
            VenueType type = parseVenueType(item.venueType(), "assignments");
            if (!venues.add(type + ":" + item.venueId())) {
                throw StaffProblem.invalidField("assignments");
            }
            desired.add(new Desired(type, item.venueId(), item.roleId()));
        }
        return desired;
    }

    private static VenueType parseVenueType(String value, String field) {
        if (value == null) {
            throw StaffProblem.invalidField(field);
        }
        try {
            return VenueType.valueOf(value);
        } catch (IllegalArgumentException invalid) {
            throw StaffProblem.invalidField(field);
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

    byte[] replaceDigest(String path, ReplaceCommand command) {
        var canonical = new TreeMap<String, Object>();
        canonical.put("mutationId", command.mutationId().toString());
        if (command.expectedAssignmentRevision() != null) {
            canonical.put("expectedAssignmentRevision", command.expectedAssignmentRevision());
        }
        if (command.assignments() != null) {
            var entries = new ArrayList<Object>();
            for (var item : command.assignments()) {
                if (item == null) {
                    entries.add(null);
                    continue;
                }
                var map = new TreeMap<String, Object>();
                if (item.venueType() != null) {
                    map.put("venueType", item.venueType());
                }
                if (item.venueId() != null) {
                    map.put("venueId", item.venueId().toString());
                }
                if (item.roleId() != null) {
                    map.put("roleId", item.roleId().toString());
                }
                entries.add(map);
            }
            canonical.put("assignments", entries);
        }
        return protection.digest("venue-mutation-v1", List.of("PUT", path, canonical));
    }

    byte[] singleDigest(String path, SingleCommand command) {
        var canonical = new TreeMap<String, Object>();
        canonical.put("mutationId", command.mutationId().toString());
        if (command.expectedAssignmentRevision() != null) {
            canonical.put("expectedAssignmentRevision", command.expectedAssignmentRevision());
        }
        if (command.roleId() != null) {
            canonical.put("roleId", command.roleId().map(UUID::toString).orElse(null));
        }
        return protection.digest("venue-mutation-v1", List.of("PUT", path, canonical));
    }
}
