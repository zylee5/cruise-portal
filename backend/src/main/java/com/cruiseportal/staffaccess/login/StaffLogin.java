package com.cruiseportal.staffaccess.login;

import com.cruiseportal.LoginCapacity;
import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization.PermanentSession;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization.TemporarySession;
import com.cruiseportal.staffaccess.login.StaffLoginRepository.CredentialSnapshot;
import com.cruiseportal.staffaccess.portal.StaffSessions;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Staff two-phase login (hashing outside locked transactions), logout, rate-limit guards, and scheduled cleanup (F-05).
 * Exception X1 portal authentication helper. Public within the staffaccess module only.
 */
@Service
public class StaffLogin {
    public interface PendingLogin {
        Outcome finish();
    }

    public sealed interface Outcome {
        record PermanentSignedIn(PermanentSession session, String cookie) implements Outcome {}

        record TemporarySignedIn(TemporarySession session, String cookie) implements Outcome {}

        record Rejected(int status, String code, Long retryAfter) implements Outcome {}
    }

    private static final Set<String> TEMPORARY_STATES = Set.of("ACTIVE", "PENDING_ACTIVATION");

    private final StaffLoginRepository repository;
    private final AuditTrail audit;
    private final StaffSessions sessions;
    private final StaffAuthorization authorization;
    private final Argon2PasswordEncoder encoder;
    private final LoginCapacity loginSlots;
    private final TransactionTemplate transaction;
    private final String dummyHash;

    StaffLogin(StaffLoginRepository repository, AuditTrail audit, StaffSessions sessions,
            StaffAuthorization authorization, Argon2PasswordEncoder encoder, LoginCapacity loginSlots,
            PlatformTransactionManager manager) {
        this.repository = repository;
        this.audit = audit;
        this.sessions = sessions;
        this.authorization = authorization;
        this.encoder = encoder;
        this.loginSlots = loginSlots;
        this.transaction = new TransactionTemplate(manager);
        this.dummyHash = encoder.encode(StaffSessions.token());
    }

    // Called after the security filter validates CSRF in the first locked transaction.
    public PendingLogin prepare(String cookie, String rawStaffId, String password, UUID requestId) {
        var session = sessions.lockSession(cookie);
        if (session == null) {
            return () -> new Outcome.Rejected(403, "CSRF_INVALID", null);
        }
        if (session.getAttribute("staffAccountId") != null) {
            return () -> new Outcome.Rejected(409, "ALREADY_AUTHENTICATED", null);
        }
        String rawId = rawStaffId == null ? "" : rawStaffId.strip();
        String id = rawId.toUpperCase(Locale.ROOT);
        String submitted = password == null ? "" : password;
        if (!rawId.matches("[A-Za-z0-9-]+") || !id.matches("STAFF-([0-9]{6}|[1-9][0-9]{6,18})") || submitted.isEmpty()
                || submitted.getBytes(StandardCharsets.UTF_8).length > 256
                || !repository.isValidStaffId(id)) {
            return () -> new Outcome.Rejected(400, "INVALID_REQUEST", null);
        }
        repository.lockGuard(id);
        var restrictedUntil = repository.findActiveRestriction(id);
        Instant checkedAt = sessions.now();
        if (restrictedUntil.isPresent() && restrictedUntil.get().isAfter(checkedAt)) {
            var refusal = loginRestricted(id, requestId, checkedAt, restrictedUntil.get());
            return () -> refusal;
        }
        String csrf = session.getAttribute("csrfToken");
        CredentialSnapshot snapshot = repository.findCredential(id).orElse(null);
        String hash = snapshot == null ? dummyHash : snapshot.passwordHash();
        return () -> {
            if (!loginSlots.tryAcquireStaff()) {
                return new Outcome.Rejected(503, "SERVICE_UNAVAILABLE", null);
            }
            boolean matches;
            try {
                matches = encoder.matches(submitted, hash);
            } finally {
                loginSlots.releaseStaff();
            }
            return sessions.inGlobalLock(() -> complete(cookie, csrf, id, requestId, snapshot, matches));
        };
    }

    private Outcome complete(String cookie, String csrf, String id, UUID requestId,
            CredentialSnapshot snapshot, boolean matches) {
        var session = sessions.lockSession(cookie);
        if (session == null || csrf == null || !csrf.equals(session.getAttribute("csrfToken"))) {
            return new Outcome.Rejected(403, "CSRF_INVALID", null);
        }
        if (session.getAttribute("staffAccountId") != null) {
            return new Outcome.Rejected(409, "ALREADY_AUTHENTICATED", null);
        }
        repository.lockGuard(id);
        Instant now = sessions.now();
        var guard = repository.ensureAndReadGuard(id);
        if (guard.restrictedUntil() != null && guard.restrictedUntil().isAfter(now)) {
            return loginRestricted(id, requestId, now, guard.restrictedUntil());
        }
        CredentialSnapshot credential = repository.findCredential(id).orElse(null);
        boolean correct = matches && snapshot != null && snapshot.equals(credential);
        boolean usableTemporary = credential != null && "TEMPORARY".equals(credential.kind())
                && credential.expiresAt() != null && credential.expiresAt().isAfter(now)
                && TEMPORARY_STATES.contains(credential.state());
        boolean usablePermanent = credential != null && "PERMANENT".equals(credential.kind())
                && "ACTIVE".equals(credential.state());
        if (!correct || !(usableTemporary || usablePermanent)) {
            int failures = repository.recordFailureAndCountRecent(guard.id(), now);
            boolean restricted = failures >= 5;
            if (restricted) {
                repository.restrictGuard(guard.id(), now.plusSeconds(900));
            }
            event("STAFF_LOGIN", restricted ? "RESTRICTED" : "FAILURE", null, id, requestId);
            return new Outcome.Rejected(restricted ? 429 : 401,
                    restricted ? "LOGIN_RESTRICTED" : "INVALID_CREDENTIALS", restricted ? 900L : null);
        }
        repository.clearGuard(guard.id());
        session.changeSessionId();
        session.setAttribute("csrfToken", StaffSessions.token());
        session.setAttribute("staffAccountId", credential.accountId().toString());
        session.setAttribute("credentialMode", usableTemporary ? "TEMPORARY" : "PERMANENT");
        if (usableTemporary) {
            session.setAttribute("temporaryDeadline", credential.expiresAt().toEpochMilli());
        } else {
            session.removeAttribute("temporaryDeadline");
        }
        sessions.renewActivity(session);
        event("STAFF_LOGIN", "SUCCESS", new StaffActor(credential.accountId(), id), id, requestId);
        if (usableTemporary) {
            return new Outcome.TemporarySignedIn(new TemporarySession(id, true), session.getId());
        }
        return new Outcome.PermanentSignedIn(authorization.permanentSession(credential.accountId(), id), session.getId());
    }

    public void logout(Session session, StaffActor actor, UUID requestId) {
        if (actor != null) {
            event("STAFF_LOGOUT", "SUCCESS", actor, actor.staffId(), requestId);
        }
        if (session != null) {
            sessions.delete(session.getId());
        }
    }

    private Outcome.Rejected loginRestricted(String id, UUID requestId, Instant now, Instant until) {
        event("STAFF_LOGIN", "RESTRICTED", null, id, requestId);
        long retryAfter = (long) Math.ceil((until.toEpochMilli() - now.toEpochMilli()) / 1000.0);
        return new Outcome.Rejected(429, "LOGIN_RESTRICTED", retryAfter);
    }

    private void event(String action, String outcome, StaffActor actor, String target, UUID requestId) {
        audit.append(new AuditEventDetails(Instant.now(), actor == null ? null : actor.accountId(),
                actor == null ? null : actor.staffId(), action, "STAFF_ACCOUNT", target, outcome, requestId,
                switch (outcome) {
                    case "FAILURE" -> "INVALID_CREDENTIALS";
                    case "RESTRICTED" -> "LOGIN_RESTRICTED";
                    case "DENIED" -> "ACCESS_DENIED";
                    default -> null;
                }));
    }

    @Scheduled(fixedDelay = 60000)
    public void cleanup() {
        for (String key : repository.allGuardKeys()) {
            transaction.executeWithoutResult(status -> repository.cleanupGuard(key));
        }
        sessions.cleanupExpired();
    }
}
