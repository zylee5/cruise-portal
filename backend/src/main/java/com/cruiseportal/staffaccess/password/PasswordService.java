package com.cruiseportal.staffaccess.password;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.StaffIdentityProtection;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.portal.StaffSessions;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mandatory temporary-password replacement, account activation, and session revocation (F-06).
 * Public within the staffaccess module until ARC-11 adds PasswordController.
 */
@Service
public class PasswordService {
    public record Command(StaffActor actor, boolean temporary, String temporaryPassword, String newPassword,
            String confirmPassword, UUID requestId) {}

    public sealed interface Outcome {
        record Changed() implements Outcome {}

        record InvalidField(String field) implements Outcome {}

        record InvalidCredentials() implements Outcome {}

        record InvalidStateTransition() implements Outcome {}
    }

    private final StaffCredentialRepository repository;
    private final StaffIdentityProtection protection;
    private final Argon2PasswordEncoder encoder;
    private final StaffSessions sessions;
    private final AuditTrail audit;

    PasswordService(StaffCredentialRepository repository, StaffIdentityProtection protection,
            Argon2PasswordEncoder encoder, StaffSessions sessions, AuditTrail audit) {
        this.repository = repository;
        this.protection = protection;
        this.encoder = encoder;
        this.sessions = sessions;
        this.audit = audit;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Outcome changePassword(Command command) {
        if (!command.temporary()) {
            return new Outcome.InvalidStateTransition();
        }
        if (command.temporaryPassword() == null) {
            return new Outcome.InvalidField("temporaryPassword");
        }
        if (command.newPassword() == null) {
            return new Outcome.InvalidField("newPassword");
        }
        if (command.confirmPassword() == null) {
            return new Outcome.InvalidField("confirmPassword");
        }
        if (command.temporaryPassword().getBytes(StandardCharsets.UTF_8).length > 256) {
            return new Outcome.InvalidField("temporaryPassword");
        }
        if (!command.newPassword().equals(command.confirmPassword())) {
            return new Outcome.InvalidField("confirmPassword");
        }
        try {
            protection.password(command.newPassword());
        } catch (IllegalArgumentException invalid) {
            return new Outcome.InvalidField("newPassword");
        }
        String currentHash = repository.findPasswordHash(command.actor().accountId());
        if (!encoder.matches(command.temporaryPassword(), currentHash)) {
            return new Outcome.InvalidCredentials();
        }
        if (encoder.matches(command.newPassword(), currentHash)) {
            return new Outcome.InvalidField("newPassword");
        }
        repository.updatePermanentPassword(command.actor().accountId(), encoder.encode(command.newPassword()));
        repository.activateAccount(command.actor().accountId());
        sessions.revokeAll(command.actor().accountId());
        audit.append(new AuditEventDetails(Instant.now(), command.actor().accountId(), command.actor().staffId(),
                "STAFF_PASSWORD_CHANGE", "STAFF_ACCOUNT", command.actor().staffId(), "SUCCESS",
                command.requestId(), null));
        return new Outcome.Changed();
    }
}
