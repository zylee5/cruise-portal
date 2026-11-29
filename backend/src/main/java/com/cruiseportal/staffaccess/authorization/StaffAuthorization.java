package com.cruiseportal.staffaccess.authorization;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.StaffAccountManagement;
import com.cruiseportal.staffaccess.VenuePermissions;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.demo.DemoAccountGuard;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Current-state staff actor resolution, administrative/venue authorization, and demo-guard checks (F-05, F-08, F-10).
 * Implements the module's public {@link StaffAccess} API. Public within the staffaccess module only.
 */
@Service
public class StaffAuthorization implements StaffAccess {
    public record TemporaryPrincipal(UUID accountId, String staffId) {}

    public record PermanentSession(String staffId, boolean passwordChangeRequired,
            List<String> administrativePermissions, String roleLabel, String fullName) {}

    public record TemporarySession(String staffId, boolean passwordChangeRequired) {}

    private static final Pattern GUARDED_ACCOUNT = Pattern.compile("^/accounts/(STAFF-[0-9]{6,19})(/.*)?$");
    private static final Pattern GUARDED_ROLE = Pattern.compile("^/roles/([0-9a-fA-F-]{36})(/delete)?$");

    private final StaffAccessRepository repository;
    private final StaffAccountManagement accounts;
    private final AuditTrail audit;
    private final DemoAccountGuard guard;
    private final TransactionTemplate separateAudit;

    StaffAuthorization(StaffAccessRepository repository, StaffAccountManagement accounts, AuditTrail audit,
            DemoAccountGuard guard, PlatformTransactionManager manager) {
        this.repository = repository;
        this.accounts = accounts;
        this.audit = audit;
        this.guard = guard;
        // The upload refusal throws in the dining request, which rolls back its transaction. The audit record must survive.
        this.separateAudit = new TransactionTemplate(manager);
        this.separateAudit.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public String displayName(UUID accountId) {
        return accountId == null ? null : accounts.fullName(accountId);
    }

    @Override
    public String staffId(UUID accountId) {
        return repository.findStaffId(accountId);
    }

    @Override
    public StaffActor currentActor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof StaffActor actor)) {
            throw new IllegalStateException("Authentication required");
        }
        var current = activeActor(actor.accountId().toString());
        if (current == null) {
            throw new BadCredentialsException("Authentication required");
        }
        return current;
    }

    @Override
    public boolean hasAdministrativePermission(String permission) {
        return hasAdministrativePermission(currentActor(), permission);
    }

    @Override
    public List<UUID> venuesWithPermission(VenueType type, String permission) {
        if (!VenuePermissions.CATALOG.getOrDefault(type, List.of()).contains(permission)) {
            throw new IllegalArgumentException("Invalid venue permission");
        }
        return repository.venuesWithPermission(currentActor().accountId(), type, permission);
    }

    @Override
    public StaffActor requireAdministrativePermission(String permission) {
        var actor = currentActor();
        if (actor == null || !hasAdministrativePermission(actor, permission)) {
            throw new AccessDeniedException("Access denied");
        }
        return actor;
    }

    @Override
    public StaffActor requireVenuePermission(VenueRef venue, String permission) {
        List<String> catalog = venue == null || venue.type() == null ? null : VenuePermissions.CATALOG.get(venue.type());
        if (catalog == null || venue.venueId() == null || permission == null || !catalog.contains(permission)) {
            throw new IllegalArgumentException("Invalid venue permission");
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        // Only a validated permanent staff session installs a StaffActor principal.
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof StaffActor staff)) {
            throw new AccessDeniedException("Access denied");
        }
        if (!repository.hasVenuePermission(staff.accountId(), venue.type(), venue.venueId(), permission)) {
            throw new AccessDeniedException("Access denied");
        }
        return staff;
    }

    /** F-10 contract, Decision 13: refuses a menu file upload by a published demo account, and records the refusal. */
    @Override
    public boolean refuseDemoGuardedUpload(String targetId, UUID requestId) {
        if (!guard.enabled()) {
            return false;
        }
        StaffActor actor = currentActor();
        if (!repository.isDemoGuardedByAccountId(actor.accountId())) {
            return false;
        }
        separateAudit.executeWithoutResult(status -> audit.append(new AuditEventDetails(Instant.now(), actor.accountId(),
                actor.staffId(), "DEMO_ACCOUNT_GUARD", "DINING_MENU", targetId, "DENIED", requestId, "DEMO_ACCOUNT_PROTECTED")));
        return true;
    }

    public StaffActor activeActor(String accountId) {
        return repository.findActiveActor(accountId).orElse(null);
    }

    public StaffActor temporaryActor(String accountId) {
        return repository.findTemporaryActor(accountId).orElse(null);
    }

    public boolean hasAdministrativePermission(StaffActor actor, String permission) {
        return repository.hasAdminPermission(actor.accountId(), permission);
    }

    public PermanentSession permanentSession(UUID accountId, String staffId) {
        var permissions = accounts.permissions(accountId);
        var names = repository.distinctRoleNames(accountId);
        String roleLabel = switch (names.size()) {
            case 0 -> permissions.isEmpty() ? "No venue role" : "Administrator";
            case 1 -> names.getFirst();
            default -> "Multiple venue roles";
        };
        return new PermanentSession(staffId, false, permissions, roleLabel, accounts.fullName(accountId));
    }

    /**
     * F-10 contract, Decision 13. With the guard on, refuses any change to a published demo account, and any change
     * or deletion of a role that a published account holds. Reads and previews stay available.
     */
    public boolean refuseGuardedChange(String method, String path, StaffActor actor, UUID request) {
        if (!guard.enabled() || method.equals("GET")) {
            return false;
        }
        var account = GUARDED_ACCOUNT.matcher(path);
        if (account.matches() && repository.isDemoGuardedByStaffId(account.group(1))) {
            auditGuardRefusal("STAFF_ACCOUNT", account.group(1), actor, request);
            return true;
        }
        var role = GUARDED_ROLE.matcher(path);
        boolean roleChange = role.matches() && (method.equals("PUT") || (method.equals("POST") && role.group(2) != null));
        if (roleChange && repository.isRoleDemoGuarded(UUID.fromString(role.group(1)))) {
            auditGuardRefusal("STAFF_ROLE", role.group(1), actor, request);
            return true;
        }
        return false;
    }

    private void auditGuardRefusal(String targetType, String target, StaffActor actor, UUID request) {
        audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), "DEMO_ACCOUNT_GUARD",
                targetType, target, "DENIED", request, "DEMO_ACCOUNT_PROTECTED"));
    }
}
