package com.cruiseportal.staffaccess.password;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.StaffSavepoint;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import com.cruiseportal.staffaccess.portal.StaffSessions;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Mandatory temporary-password replacement, account activation, and session revocation (F-06). */
@Service
class PasswordService {
    record Command(String temporaryPassword, String newPassword, String confirmPassword, UUID requestId) {}

    private final StaffCredentialRepository repository;
    private final StaffAuthorization authorization;
    private final StaffIdentityProtection protection;
    private final Argon2PasswordEncoder encoder;
    private final StaffSessions sessions;
    private final StaffSavepoint savepoint;
    private final AuditTrail audit;

    PasswordService(StaffCredentialRepository repository, StaffAuthorization authorization,
            StaffIdentityProtection protection, Argon2PasswordEncoder encoder, StaffSessions sessions,
            StaffSavepoint savepoint, AuditTrail audit) {
        this.repository = repository;
        this.authorization = authorization;
        this.protection = protection;
        this.encoder = encoder;
        this.sessions = sessions;
        this.savepoint = savepoint;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    void changePassword(Command command) {
        var principal = authorization.currentPasswordPrincipal();
        if (!principal.temporary()) {
            throw StaffProblem.of(409, "INVALID_STATE_TRANSITION");
        }
        if (command.temporaryPassword() == null) {
            throw StaffProblem.invalidField("temporaryPassword");
        }
        if (command.newPassword() == null) {
            throw StaffProblem.invalidField("newPassword");
        }
        if (command.confirmPassword() == null) {
            throw StaffProblem.invalidField("confirmPassword");
        }
        if (command.temporaryPassword().getBytes(StandardCharsets.UTF_8).length > 256) {
            throw StaffProblem.invalidField("temporaryPassword");
        }
        if (!command.newPassword().equals(command.confirmPassword())) {
            throw StaffProblem.invalidField("confirmPassword");
        }
        try {
            protection.password(command.newPassword());
        } catch (IllegalArgumentException invalid) {
            throw StaffProblem.invalidField("newPassword");
        }
        savepoint.run(() -> {
            var actor = principal.actor();
            String currentHash = repository.findPasswordHash(actor.accountId());
            if (!encoder.matches(command.temporaryPassword(), currentHash)) {
                throw StaffProblem.of(401, "INVALID_CREDENTIALS");
            }
            if (encoder.matches(command.newPassword(), currentHash)) {
                throw StaffProblem.invalidField("newPassword");
            }
            repository.updatePermanentPassword(actor.accountId(), encoder.encode(command.newPassword()));
            repository.activateAccount(actor.accountId());
            sessions.revokeAll(actor.accountId());
            audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(),
                    "STAFF_PASSWORD_CHANGE", "STAFF_ACCOUNT", actor.staffId(), "SUCCESS",
                    command.requestId(), null));
            return null;
        });
    }
}
