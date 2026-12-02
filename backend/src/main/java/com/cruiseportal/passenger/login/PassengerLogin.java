package com.cruiseportal.passenger.login;

import com.cruiseportal.LoginCapacity;
import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.passenger.portal.PassengerSessions;
import com.cruiseportal.passenger.profile.PassengerAccessService;
import com.cruiseportal.passenger.profile.PassengerAccessService.SignedIn;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Passenger two-phase login (Argon2id outside DB transactions/locks), logout, progressive backoff rate-limit guards,
 * and scheduled cleanup (F-09, SEC-08, SEC-09). Public within the passenger module only.
 */
@Service
public class PassengerLogin {
    public interface PendingLogin {
        Outcome finish();
    }

    public sealed interface Outcome {
        record Authenticated(SignedIn passenger, String cookie) implements Outcome {}

        record Rejected(int status, String code, String message, Long retryAfter) implements Outcome {}
    }

    private record CredentialSnapshot(UUID credentialId, UUID passengerId, String pinHash) {}
    private record Guard(UUID id, Instant restrictedUntil, int restrictionCount, Instant lastRestrictedAt) {}

    private static final long FAILURE_LIMIT = 10L;
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final Duration QUIET_RESET = Duration.ofHours(24);
    private static final Duration TIER_1 = Duration.ofMinutes(5);
    private static final Duration TIER_2 = Duration.ofMinutes(15);
    private static final Duration TIER_3 = Duration.ofMinutes(60);

    private final JdbcTemplate jdbc;
    private final AuditTrail audit;
    private final PassengerSessions sessions;
    private final PassengerPinLookup pins;
    private final PassengerAccessService access;
    private final Argon2PasswordEncoder encoder;
    private final LoginCapacity loginSlots;
    private final String dummyHash;
    private final TransactionTemplate transactions;

    PassengerLogin(JdbcTemplate jdbc, AuditTrail audit, PassengerSessions sessions, PassengerPinLookup pins,
            PassengerAccessService access, Argon2PasswordEncoder encoder, LoginCapacity loginSlots,
            PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.sessions = sessions;
        this.pins = pins;
        this.access = access;
        this.encoder = encoder;
        this.loginSlots = loginSlots;
        this.dummyHash = encoder.encode(PassengerSessions.token());
        this.transactions = new TransactionTemplate(manager);
    }

    /**
     * Phase 1 (inside short request transaction after CSRF validation): validates format, checks active restriction,
     * and captures a credential snapshot without inserting a guard row or holding locks during Argon2id (SEC-09).
     */
    public PendingLogin prepare(Session session, String rawReference, String rawPin, UUID requestId) {
        String reference = rawReference.strip();
        String pin = rawPin.strip();
        if (!reference.matches("[A-Za-z0-9-]{1,64}") || !pin.matches("[0-9]{6}")) {
            throw new IllegalArgumentException("Invalid credentials format");
        }
        String normalizedReference = reference.toUpperCase(Locale.ROOT);
        pins.requireKey();
        if (session == null) {
            return () -> new Outcome.Rejected(403, "CSRF_INVALID", "Refresh this page and try again.", null);
        }
        if (PassengerSessions.passengerId(session) != null) {
            return () -> new Outcome.Rejected(409, "ALREADY_AUTHENTICATED", "You are already signed in.", null);
        }
        lockGuard(normalizedReference);
        Instant now = sessions.now();
        Guard guard = findGuard(normalizedReference);
        UUID groupId = findGroupId(normalizedReference);
        if (guard != null && guard.restrictedUntil() != null && now.isBefore(guard.restrictedUntil())) {
            Duration remaining = Duration.between(now, guard.restrictedUntil());
            event(now, "PASSENGER_LOGIN", "RESTRICTED", "BOOKING_GROUP", groupId, requestId, "LOGIN_RESTRICTED");
            long retryAfter = remaining.toSeconds() + (remaining.getNano() == 0 ? 0 : 1);
            return () -> new Outcome.Rejected(429, "LOGIN_RESTRICTED",
                    "Sign-in is temporarily restricted. Try again later.", retryAfter);
        }

        CredentialSnapshot snapshot = groupId == null ? null : findActiveCredential(groupId, pin);
        String hash = snapshot == null ? dummyHash : snapshot.pinHash();
        String cookie = session.getId();
        String csrf = session.getAttribute("csrfToken");
        return () -> {
            if (!loginSlots.tryAcquirePassenger()) {
                return new Outcome.Rejected(503, "SERVICE_UNAVAILABLE",
                        "The service is unavailable. Try again later.", null);
            }
            boolean matches;
            try {
                matches = encoder.matches(pin, hash);
            } finally {
                loginSlots.releasePassenger();
            }
            return transactions.execute(status -> complete(
                    cookie, csrf, normalizedReference, pin, requestId, snapshot, matches));
        };
    }

    private Outcome complete(String cookie, String csrf, String reference, String pin, UUID requestId,
            CredentialSnapshot snapshot, boolean matches) {
        Session session = sessions.lock(cookie);
        if (session == null || csrf == null || !csrf.equals(session.getAttribute("csrfToken"))) {
            return new Outcome.Rejected(403, "CSRF_INVALID", "Refresh this page and try again.", null);
        }
        if (PassengerSessions.passengerId(session) != null) {
            return new Outcome.Rejected(409, "ALREADY_AUTHENTICATED", "You are already signed in.", null);
        }
        lockGuard(reference);
        Instant now = sessions.now();
        Guard guard = findGuard(reference);
        UUID groupId = findGroupId(reference);
        if (guard != null && guard.restrictedUntil() != null && now.isBefore(guard.restrictedUntil())) {
            Duration remaining = Duration.between(now, guard.restrictedUntil());
            event(now, "PASSENGER_LOGIN", "RESTRICTED", "BOOKING_GROUP", groupId, requestId, "LOGIN_RESTRICTED");
            long retryAfter = remaining.toSeconds() + (remaining.getNano() == 0 ? 0 : 1);
            return new Outcome.Rejected(429, "LOGIN_RESTRICTED",
                    "Sign-in is temporarily restricted. Try again later.", retryAfter);
        }

        CredentialSnapshot current = groupId == null ? null : findActiveCredential(groupId, pin);
        boolean correct = matches && snapshot != null && snapshot.equals(current);
        Optional<SignedIn> passenger = correct
                ? access.eligiblePassenger(current.passengerId()) : Optional.empty();
        if (passenger.isPresent()) {
            var signedIn = passenger.get();
            sessions.signIn(session, signedIn.id());
            event(now, "PASSENGER_LOGIN", "SUCCESS", "PASSENGER", signedIn.id(), requestId, null);
            return new Outcome.Authenticated(signedIn, session.getId());
        }

        Guard ensured = guard != null ? guard : ensureAndReadGuard(reference);
        jdbc.update("INSERT INTO passenger_login_failure(guard_id, failed_at) VALUES (?, ?)",
                ensured.id(), Timestamp.from(now));
        long failures = jdbc.queryForObject("""
                SELECT count(*) FROM passenger_login_failure WHERE guard_id = ? AND failed_at > ?
                """, Long.class, ensured.id(), Timestamp.from(now.minus(WINDOW)));
        if (failures >= FAILURE_LIMIT) {
            boolean reset = ensured.lastRestrictedAt() == null
                    || !now.isBefore(ensured.lastRestrictedAt().plus(QUIET_RESET));
            int nextCount = reset ? 1 : ensured.restrictionCount() + 1;
            Duration duration = restrictionDuration(nextCount);
            jdbc.update("""
                    UPDATE passenger_login_guard
                    SET restricted_until = ?, restriction_count = ?, last_restricted_at = ?
                    WHERE id = ?
                    """, Timestamp.from(now.plus(duration)), nextCount, Timestamp.from(now), ensured.id());
            event(now, "PASSENGER_LOGIN", "RESTRICTED", "BOOKING_GROUP", groupId, requestId, "LOGIN_RESTRICTED");
            return new Outcome.Rejected(429, "LOGIN_RESTRICTED",
                    "Sign-in is temporarily restricted. Try again later.", duration.toSeconds());
        }
        event(now, "PASSENGER_LOGIN", "FAILURE", "BOOKING_GROUP", groupId, requestId, "INVALID_CREDENTIALS");
        return new Outcome.Rejected(401, "INVALID_CREDENTIALS",
                "Sign-in failed. Check your booking reference and PIN.", null);
    }

    public void logout(Session session, SignedIn passenger, UUID requestId) {
        if (passenger != null) {
            event(sessions.now(), "PASSENGER_LOGOUT", "SUCCESS", "PASSENGER", passenger.id(), requestId, null);
        }
        sessions.end(session);
    }

    private Guard findGuard(String reference) {
        return jdbc.query("""
                SELECT id, restricted_until, restriction_count, last_restricted_at
                FROM passenger_login_guard WHERE login_key = ?
                """, (rs, row) -> {
                    Timestamp until = rs.getTimestamp("restricted_until");
                    Timestamp lastRestricted = rs.getTimestamp("last_restricted_at");
                    return new Guard(
                            rs.getObject("id", UUID.class),
                            until == null ? null : until.toInstant(),
                            rs.getInt("restriction_count"),
                            lastRestricted == null ? null : lastRestricted.toInstant());
                }, reference).stream().findFirst().orElse(null);
    }

    private Guard ensureAndReadGuard(String reference) {
        jdbc.update("INSERT INTO passenger_login_guard(login_key) VALUES (?) ON CONFLICT (login_key) DO NOTHING", reference);
        return findGuard(reference);
    }

    private UUID findGroupId(String reference) {
        return jdbc.query(
                "SELECT id FROM passenger_booking_group WHERE booking_reference = ?",
                (rs, row) -> rs.getObject("id", UUID.class), reference)
                .stream().findFirst().orElse(null);
    }

    private CredentialSnapshot findActiveCredential(UUID groupId, String pin) {
        return jdbc.query("""
                SELECT id, passenger_id, pin_hash FROM passenger_credential
                WHERE booking_group_id = ?::uuid AND pin_lookup = ? AND state = 'ACTIVE'
                """, (rs, row) -> new CredentialSnapshot(
                        rs.getObject("id", UUID.class),
                        rs.getObject("passenger_id", UUID.class),
                        rs.getString("pin_hash")),
                groupId, pins.lookup(groupId, pin)).stream().findFirst().orElse(null);
    }

    private static Duration restrictionDuration(int restrictionCount) {
        return switch (Math.min(restrictionCount, 3)) {
            case 1 -> TIER_1;
            case 2 -> TIER_2;
            default -> TIER_3;
        };
    }

    private void event(Instant now, String action, String outcome, String type, UUID target, UUID requestId, String reason) {
        audit.append(new AuditEventDetails(now, null, null, action, type, target == null ? null : target.toString(),
                outcome, requestId, reason));
    }

    private void lockGuard(String reference) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", reference);
    }

    @Scheduled(fixedDelay = 60_000)
    public void cleanup() {
        sessions.cleanup();
        for (String reference : jdbc.queryForList("""
                SELECT g.login_key FROM passenger_login_guard g
                WHERE ((g.restricted_until IS NULL OR g.restricted_until <= clock_timestamp())
                        AND (g.last_restricted_at IS NULL OR g.last_restricted_at <= clock_timestamp() - interval '24 hours'))
                    OR EXISTS (SELECT 1 FROM passenger_login_failure f
                        WHERE f.guard_id = g.id AND f.failed_at <= clock_timestamp() - interval '15 minutes')
                """, String.class)) {
            transactions.executeWithoutResult(status -> {
                lockGuard(reference);
                Instant now = sessions.now();
                jdbc.update("""
                        DELETE FROM passenger_login_failure f USING passenger_login_guard g
                        WHERE f.guard_id = g.id AND g.login_key = ? AND f.failed_at <= ?
                        """, reference, Timestamp.from(now.minus(WINDOW)));
                jdbc.update("""
                        DELETE FROM passenger_login_guard g
                        WHERE g.login_key = ?
                          AND (g.restricted_until IS NULL OR g.restricted_until <= ?)
                          AND (g.last_restricted_at IS NULL OR g.last_restricted_at <= ?)
                          AND NOT EXISTS (SELECT 1 FROM passenger_login_failure f WHERE f.guard_id = g.id)
                        """, reference, Timestamp.from(now), Timestamp.from(now.minus(QUIET_RESET)));
            });
        }
    }
}
