package com.cruiseportal.staffaccess.authorization;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.demo.DemoAccountGuard;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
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

    public record PasswordPrincipal(StaffActor actor, boolean temporary) {}

    public record PermanentSession(String staffId, boolean passwordChangeRequired,
            List<String> administrativePermissions, String roleLabel, String fullName) {}

    public record TemporarySession(String staffId, boolean passwordChangeRequired) {}

    private final StaffAccessRepository repository;
    private final StaffIdentityProtection protection;
    private final AuditTrail audit;
    private final DemoAccountGuard guard;
    private final TransactionTemplate separateAudit;

    StaffAuthorization(StaffAccessRepository repository, StaffIdentityProtection protection, AuditTrail audit,
            DemoAccountGuard guard, PlatformTransactionManager manager) {
        this.repository = repository;
        this.protection = protection;
        this.audit = audit;
        this.guard = guard;
        // The upload refusal throws in the dining request, which rolls back its transaction. The audit record must survive.
        this.separateAudit = new TransactionTemplate(manager);
        this.separateAudit.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public String displayName(UUID accountId) {
        if (accountId == null) {
            return null;
        }
        return repository.findCurrentIdentity(accountId)
                .map(row -> protection.decrypt(row.accountId(), row.versionId(), row.nonce(), row.ciphertext()).fullName())
                .orElse(null);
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

    public PasswordPrincipal currentPasswordPrincipal() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            throw new IllegalStateException("Authentication required");
        }
        if (auth.getPrincipal() instanceof TemporaryPrincipal temp) {
            var current = temporaryActor(temp.accountId().toString());
            if (current == null) {
                throw new BadCredentialsException("Authentication required");
            }
            return new PasswordPrincipal(current, true);
        }
        if (auth.getPrincipal() instanceof StaffActor actor) {
            var current = activeActor(actor.accountId().toString());
            if (current == null) {
                throw new BadCredentialsException("Authentication required");
            }
            return new PasswordPrincipal(current, false);
        }
        throw new IllegalStateException("Authentication required");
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

    public List<String> administrativePermissions(UUID accountId) {
        return repository.adminPermissions(accountId);
    }

    public PermanentSession permanentSession(UUID accountId, String staffId) {
        var permissions = repository.adminPermissions(accountId);
        var names = repository.distinctRoleNames(accountId);
        String roleLabel = switch (names.size()) {
            case 0 -> permissions.isEmpty() ? "No venue role" : "Administrator";
            case 1 -> names.getFirst();
            default -> "Multiple venue roles";
        };
        return new PermanentSession(staffId, false, permissions, roleLabel, displayName(accountId));
    }

    /** F-10 contract, Decision 13: refuses any write against a published demo account and records the refusal. */
    public boolean refuseGuardedAccountChange(String staffId, StaffActor actor, UUID requestId) {
        if (!guard.enabled() || staffId == null || !repository.isDemoGuardedByStaffId(staffId)) {
            return false;
        }
        auditGuardRefusal("STAFF_ACCOUNT", staffId, actor, requestId);
        return true;
    }

    /** F-10 contract, Decision 13: refuses changing or deleting a role held by a published demo account. */
    public boolean refuseGuardedRoleChange(UUID roleId, StaffActor actor, UUID requestId) {
        if (!guard.enabled() || roleId == null || !repository.isRoleDemoGuarded(roleId)) {
            return false;
        }
        auditGuardRefusal("STAFF_ROLE", roleId.toString(), actor, requestId);
        return true;
    }

    private void auditGuardRefusal(String targetType, String target, StaffActor actor, UUID request) {
        audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), "DEMO_ACCOUNT_GUARD",
                targetType, target, "DENIED", request, "DEMO_ACCOUNT_PROTECTED"));
    }
}
