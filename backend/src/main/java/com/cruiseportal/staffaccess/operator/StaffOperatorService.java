package com.cruiseportal.staffaccess.operator;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.IdentityInput;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.ProtectedIdentity;
import com.cruiseportal.staffaccess.operator.StaffOperatorRepository.AccountRow;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Transactional operations for the production staff operator CLI (OPS-01).
 * Acquires the shared staff advisory lock before modifying staff accounts and audits through AuditTrail.
 */
@Service
class StaffOperatorService {
    static final String ACCOUNT_MANAGE_PERMISSION = "staff.accounts.manage";
    static final List<String> ALLOWED_PERMISSIONS = List.of(
            "audit.read",
            ACCOUNT_MANAGE_PERMISSION,
            "staff.roles.manage",
            "staff.assignments.manage",
            "dining.restaurants.manage");
    private static final Set<String> ALLOWED_SET = Set.copyOf(ALLOWED_PERMISSIONS);
    private static final Pattern STAFF_ID = Pattern.compile("^STAFF-[0-9]{6,19}$");
    private static final long TEMPORARY_PASSWORD_SECONDS = 86400L;

    record BootstrapResult(String staffId, List<String> permissions, String temporaryPassword,
            Instant expiresAt, List<String> warnings) {}

    record PermissionChangeResult(String staffId, List<String> changed, List<String> unchanged) {}

    record PasswordResetResult(String staffId, String state, String temporaryPassword, Instant expiresAt) {}

    record StatusChangeResult(String staffId, String fromState, String toState) {}

    static final class OperatorFailure extends RuntimeException {
        OperatorFailure(String message) {
            super(message);
        }
    }

    private final StaffOperatorRepository repository;
    private final StaffIdentityProtection protection;
    private final AuditTrail audit;
    private final TransactionTemplate transaction;
    private final Argon2PasswordEncoder encoder = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);

    StaffOperatorService(StaffOperatorRepository repository, StaffIdentityProtection protection,
            AuditTrail audit, PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.protection = protection;
        this.audit = audit;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    BootstrapResult bootstrapAdmin(IdentityInput input) {
        ProtectedIdentity identity = validateIdentity(input);
        return transaction.execute(status -> {
            repository.lockGlobalStaff();
            repository.lockStaffAccountsExclusive();
            verifyExistingIdentityKeys();
            if (repository.countActiveOrPendingAccountAdministrators() > 0) {
                throw new OperatorFailure(
                        "An active or pending account administrator already exists. Use reset-password or grant-admin instead.");
            }
            byte[] documentDigest = protection.documentDigest(identity);
            byte[] nameDigest = protection.nameDigest(identity);
            if (repository.existsDocumentDigest(documentDigest) || repository.existsNameBirthDigest(nameDigest)) {
                throw new OperatorFailure("A staff account with a matching identity already exists.");
            }
            String temporaryPassword = protection.generateTemporaryPassword();
            AccountRow account = repository.insertPendingAccount();
            UUID versionId = repository.nextVersionId();
            var encrypted = protection.encrypt(account.id(), versionId, identity);
            repository.insertIdentityVersion(versionId, account.id(), encrypted.ciphertext(), encrypted.nonce(),
                    documentDigest, nameDigest, account.id());
            Instant now = repository.now();
            Instant expiresAt = now.plusSeconds(TEMPORARY_PASSWORD_SECONDS);
            repository.insertTemporaryCredential(account.id(), encoder.encode(temporaryPassword), expiresAt);
            for (String permission : ALLOWED_PERMISSIONS) {
                repository.insertAdminPermission(account.id(), permission);
            }
            auditAction(now, "STAFF_OPERATOR_BOOTSTRAP", account.staffId());
            return new BootstrapResult(account.staffId(), ALLOWED_PERMISSIONS, temporaryPassword,
                    expiresAt, protection.warnings(identity));
        });
    }

    PermissionChangeResult grantAdmin(String staffId, List<String> rawPermissions) {
        String normalizedStaffId = requireStaffId(staffId);
        List<String> requested = requireValidPermissions(rawPermissions);
        return transaction.execute(status -> {
            repository.lockGlobalStaff();
            AccountRow account = lockMutableAccount(normalizedStaffId);
            Instant now = repository.now();
            var granted = new ArrayList<String>();
            var alreadyHeld = new ArrayList<String>();
            for (String permission : requested) {
                if (repository.insertAdminPermission(account.id(), permission)) {
                    repository.incrementRevision(account.id());
                    auditAction(now, "STAFF_OPERATOR_ADMIN_GRANT", account.staffId());
                    granted.add(permission);
                } else {
                    alreadyHeld.add(permission);
                }
            }
            return new PermissionChangeResult(account.staffId(), List.copyOf(granted), List.copyOf(alreadyHeld));
        });
    }

    PermissionChangeResult revokeAdmin(String staffId, List<String> rawPermissions) {
        String normalizedStaffId = requireStaffId(staffId);
        List<String> requested = requireValidPermissions(rawPermissions);
        return transaction.execute(status -> {
            repository.lockGlobalStaff();
            AccountRow account = lockMutableAccount(normalizedStaffId);
            if ("ACTIVE".equals(account.state())
                    && requested.contains(ACCOUNT_MANAGE_PERMISSION)
                    && repository.hasPermanentCredential(account.id())
                    && repository.hasAdminPermission(account.id(), ACCOUNT_MANAGE_PERMISSION)
                    && repository.countActiveAccountAdministrators() <= 1) {
                throw new OperatorFailure(
                        "Cannot remove staff.accounts.manage from the last active account administrator.");
            }
            Instant now = repository.now();
            var revoked = new ArrayList<String>();
            var notHeld = new ArrayList<String>();
            for (String permission : requested) {
                if (repository.deleteAdminPermission(account.id(), permission)) {
                    repository.incrementRevision(account.id());
                    auditAction(now, "STAFF_OPERATOR_ADMIN_REVOKE", account.staffId());
                    revoked.add(permission);
                } else {
                    notHeld.add(permission);
                }
            }
            return new PermissionChangeResult(account.staffId(), List.copyOf(revoked), List.copyOf(notHeld));
        });
    }

    PasswordResetResult resetPassword(String staffId) {
        String normalizedStaffId = requireStaffId(staffId);
        return transaction.execute(status -> {
            repository.lockGlobalStaff();
            AccountRow account = lockMutableAccount(normalizedStaffId);
            String temporaryPassword = protection.generateTemporaryPassword();
            Instant now = repository.now();
            Instant expiresAt = now.plusSeconds(TEMPORARY_PASSWORD_SECONDS);
            if (repository.replaceTemporaryCredential(account.id(), encoder.encode(temporaryPassword), expiresAt) != 1) {
                throw new OperatorFailure("Staff account credential is unavailable.");
            }
            repository.revokeAllSessions(account.id());
            repository.incrementRevision(account.id());
            auditAction(now, "STAFF_OPERATOR_PASSWORD_RESET", account.staffId());
            return new PasswordResetResult(account.staffId(), account.state(), temporaryPassword, expiresAt);
        });
    }

    StatusChangeResult disable(String staffId, String rawReason) {
        String normalizedStaffId = requireStaffId(staffId);
        String reason = requireValidReason(rawReason);
        return transaction.execute(status -> {
            repository.lockGlobalStaff();
            AccountRow account = lockMutableAccount(normalizedStaffId);
            if (!"ACTIVE".equals(account.state()) && !"PENDING_ACTIVATION".equals(account.state())) {
                throw new OperatorFailure("Staff account cannot be disabled from state " + account.state() + ": "
                        + account.staffId());
            }
            if ("ACTIVE".equals(account.state())
                    && repository.hasPermanentCredential(account.id())
                    && repository.hasAdminPermission(account.id(), ACCOUNT_MANAGE_PERMISSION)
                    && repository.countActiveAccountAdministrators() <= 1) {
                throw new OperatorFailure("Cannot disable the last active account administrator.");
            }
            Instant now = repository.now();
            repository.updateAccountState(account.id(), account.state(), "DISABLED", reason);
            repository.revokeAllSessions(account.id());
            repository.incrementRevision(account.id());
            auditAction(now, "STAFF_OPERATOR_DISABLE", account.staffId());
            return new StatusChangeResult(account.staffId(), account.state(), "DISABLED");
        });
    }

    StatusChangeResult reactivate(String staffId) {
        String normalizedStaffId = requireStaffId(staffId);
        return transaction.execute(status -> {
            repository.lockGlobalStaff();
            AccountRow account = lockMutableAccount(normalizedStaffId);
            if (!"DISABLED".equals(account.state())) {
                throw new OperatorFailure("Only DISABLED staff accounts can be reactivated (current state: "
                        + account.state() + "): " + account.staffId());
            }
            String restored = account.activatedAt() == null ? "PENDING_ACTIVATION" : "ACTIVE";
            Instant now = repository.now();
            repository.updateAccountState(account.id(), "DISABLED", restored, null);
            repository.revokeAllSessions(account.id());
            repository.incrementRevision(account.id());
            auditAction(now, "STAFF_OPERATOR_REACTIVATE", account.staffId());
            return new StatusChangeResult(account.staffId(), "DISABLED", restored);
        });
    }

    private static String requireValidReason(String rawReason) {
        if (rawReason == null) {
            throw new OperatorFailure("Disable reason is required (1 to 500 characters, no control characters).");
        }
        int length = rawReason.codePointCount(0, rawReason.length());
        if (length < 1 || length > 500 || rawReason.isBlank()
                || rawReason.codePoints().anyMatch(Character::isISOControl)) {
            throw new OperatorFailure("Disable reason must be 1 to 500 non-blank characters with no control characters.");
        }
        return rawReason;
    }

    private ProtectedIdentity validateIdentity(IdentityInput input) {
        try {
            return protection.validateIdentity(input);
        } catch (StaffProblem problem) {
            throw new OperatorFailure(problem.getMessage());
        }
    }

    private void verifyExistingIdentityKeys() {
        var sample = repository.findFirstIdentitySample();
        if (sample.isEmpty()) {
            return;
        }
        try {
            var row = sample.get();
            ProtectedIdentity decoded = protection.decrypt(row.accountId(), row.id(), row.nonce(), row.ciphertext());
            if (!MessageDigest.isEqual(protection.documentDigest(decoded), row.documentDigest())) {
                throw new OperatorFailure(
                        "Staff identity keys do not match the protected dataset. Restore its original keys.");
            }
        } catch (OperatorFailure failure) {
            throw failure;
        } catch (Exception invalid) {
            throw new OperatorFailure(
                    "Staff identity keys do not match the protected dataset. Restore its original keys.");
        }
    }

    private AccountRow lockMutableAccount(String staffId) {
        AccountRow account = repository.lockByStaffId(staffId)
                .orElseThrow(() -> new OperatorFailure("Staff account not found: " + staffId));
        if ("ARCHIVED".equals(account.state())) {
            throw new OperatorFailure("Archived staff accounts cannot be modified: " + staffId);
        }
        return account;
    }

    private static String requireStaffId(String raw) {
        if (raw == null || !STAFF_ID.matcher(raw.trim()).matches()) {
            throw new OperatorFailure("Invalid Staff ID. Expected format: STAFF-000001.");
        }
        return raw.trim();
    }

    private static List<String> requireValidPermissions(List<String> rawPermissions) {
        if (rawPermissions == null || rawPermissions.isEmpty()) {
            throw new OperatorFailure("Specify at least one administrative permission. Valid permissions: "
                    + String.join(", ", ALLOWED_PERMISSIONS));
        }
        var unique = new LinkedHashSet<String>();
        for (String raw : rawPermissions) {
            String value = raw == null ? "" : raw.trim();
            if (!ALLOWED_SET.contains(value)) {
                throw new OperatorFailure("Unknown administrative permission: " + value
                        + ". Valid permissions: " + String.join(", ", ALLOWED_PERMISSIONS));
            }
            unique.add(value);
        }
        return List.copyOf(unique);
    }

    private void auditAction(Instant now, String action, String staffId) {
        audit.append(new AuditEventDetails(
                now, null, null, action, "STAFF_ACCOUNT", staffId, "SUCCESS", UUID.randomUUID(), null));
    }
}
