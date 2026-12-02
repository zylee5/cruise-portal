package com.cruiseportal.staffaccess.password;

import com.cruiseportal.ApiError;
import com.cruiseportal.LoginCapacity;
import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import com.cruiseportal.staffaccess.password.StaffCredentialRepository.TemporaryCredential;
import com.cruiseportal.staffaccess.portal.StaffResult;
import com.cruiseportal.staffaccess.portal.StaffSessions;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mandatory temporary-password replacement with out-of-lock Argon2id verification/hashing,
 * reuse short-circuit, 5-failure session revocation, and failure auditing (F-06, SEC-09).
 */
@Service
class PasswordService {
    private static final long MAX_TEMPORARY_PASSWORD_FAILURES = 5L;
    private static final String FAILURES_ATTRIBUTE = "temporaryPasswordFailures";

    record Command(String temporaryPassword, String newPassword, String confirmPassword, UUID requestId) {}

    record PreparedChange(boolean reuseRejected, Supplier<StaffResult> pendingWork) {}

    private final StaffCredentialRepository repository;
    private final StaffAuthorization authorization;
    private final StaffIdentityProtection protection;
    private final Argon2PasswordEncoder encoder;
    private final StaffSessions sessions;
    private final LoginCapacity loginSlots;
    private final AuditTrail audit;

    PasswordService(StaffCredentialRepository repository, StaffAuthorization authorization,
            StaffIdentityProtection protection, Argon2PasswordEncoder encoder, StaffSessions sessions,
            LoginCapacity loginSlots, AuditTrail audit) {
        this.repository = repository;
        this.authorization = authorization;
        this.protection = protection;
        this.encoder = encoder;
        this.sessions = sessions;
        this.loginSlots = loginSlots;
        this.audit = audit;
    }

    /**
     * Phase 1 (inside short global staff lock): validates temporary session, field format/blocklist, and reuse
     * short-circuit, then returns Phase 2/3 work to execute Argon2id outside the global staff lock (SEC-09).
     */
    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    PreparedChange prepareChangePassword(Command command, String cookie, String csrfHeader) {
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
        if (command.newPassword().equals(command.temporaryPassword())) {
            return new PreparedChange(true, null);
        }
        StaffActor actor = principal.actor();
        TemporaryCredential snapshot = repository.findTemporaryCredential(actor.accountId())
                .orElseThrow(() -> StaffProblem.of(401, "AUTHENTICATION_REQUIRED"));
        Supplier<StaffResult> pendingWork = () -> {
            if (!loginSlots.tryAcquireStaff()) {
                return StaffResult.error(503, "SERVICE_UNAVAILABLE", command.requestId());
            }
            boolean matched;
            String encodedNewPassword = null;
            try {
                matched = encoder.matches(command.temporaryPassword(), snapshot.passwordHash());
                if (matched) {
                    encodedNewPassword = encoder.encode(command.newPassword());
                }
            } finally {
                loginSlots.releaseStaff();
            }
            String finalHash = encodedNewPassword;
            return sessions.inGlobalLock(() -> completeChangePassword(
                    command, actor, cookie, csrfHeader, snapshot, matched, finalHash));
        };
        return new PreparedChange(false, pendingWork);
    }

    private StaffResult completeChangePassword(Command command, StaffActor actor, String cookie, String csrfHeader,
            TemporaryCredential snapshot, boolean matched, String encodedNewPassword) {
        var session = sessions.lockSession(cookie);
        if (session == null) {
            return StaffResult.error(401, "AUTHENTICATION_REQUIRED", command.requestId());
        }
        String token = session.getAttribute("csrfToken");
        if (token == null || csrfHeader == null || !MessageDigest.isEqual(
                token.getBytes(StandardCharsets.UTF_8), csrfHeader.getBytes(StandardCharsets.UTF_8))) {
            return StaffResult.error(403, "CSRF_INVALID", command.requestId());
        }
        if (!"TEMPORARY".equals(session.getAttribute("credentialMode"))
                || !actor.accountId().toString().equals(session.getAttribute("staffAccountId"))
                || authorization.temporaryActor(actor.accountId().toString()) == null) {
            return StaffResult.error(401, "AUTHENTICATION_REQUIRED", command.requestId());
        }
        var current = repository.findTemporaryCredential(actor.accountId()).orElse(null);
        if (current == null || !current.equals(snapshot)) {
            return StaffResult.error(401, "AUTHENTICATION_REQUIRED", command.requestId());
        }
        if (!matched) {
            Long prior = session.getAttribute(FAILURES_ATTRIBUTE);
            long failures = (prior == null ? 0L : prior) + 1L;
            audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(),
                    "STAFF_PASSWORD_CHANGE", "STAFF_ACCOUNT", actor.staffId(), "FAILURE",
                    command.requestId(), "INVALID_CREDENTIALS"));
            if (failures >= MAX_TEMPORARY_PASSWORD_FAILURES) {
                sessions.delete(session.getId());
                return new StaffResult(401, ApiError.of("INVALID_CREDENTIALS",
                        StaffProblem.message("INVALID_CREDENTIALS"), command.requestId()), "", null);
            }
            session.setAttribute(FAILURES_ATTRIBUTE, failures);
            sessions.saveWithoutRenewing(session);
            return StaffResult.error(401, "INVALID_CREDENTIALS", command.requestId());
        }
        repository.updatePermanentPassword(actor.accountId(), encodedNewPassword);
        repository.activateAccount(actor.accountId());
        sessions.revokeAll(actor.accountId());
        audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(),
                "STAFF_PASSWORD_CHANGE", "STAFF_ACCOUNT", actor.staffId(), "SUCCESS",
                command.requestId(), null));
        return new StaffResult(204, null, "", null);
    }
}
