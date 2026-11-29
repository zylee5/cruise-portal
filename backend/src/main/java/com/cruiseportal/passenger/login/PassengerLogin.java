package com.cruiseportal.passenger.login;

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

/** Passenger login, logout, rate-limit guards, and scheduled cleanup (F-09). Public within the passenger module only. */
@Service
public class PassengerLogin {
    public record Login(SignedIn passenger, Long retryAfter) {}
    private record Group(UUID id, long credentialCount) {}
    private record Credential(UUID passengerId, String pinHash) {}
    private record Guard(UUID id, Instant restrictedUntil) {}

    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final Duration RESTRICTION = Duration.ofMinutes(5);

    private final JdbcTemplate jdbc;
    private final AuditTrail audit;
    private final PassengerSessions sessions;
    private final PassengerPinLookup pins;
    private final PassengerAccessService access;
    private final Argon2PasswordEncoder encoder;
    private final String dummyHash;
    private final TransactionTemplate transactions;

    PassengerLogin(JdbcTemplate jdbc, AuditTrail audit, PassengerSessions sessions, PassengerPinLookup pins,
            PassengerAccessService access, Argon2PasswordEncoder encoder, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.sessions = sessions;
        this.pins = pins;
        this.access = access;
        this.encoder = encoder;
        this.dummyHash = encoder.encode(PassengerSessions.token());
        this.transactions = new TransactionTemplate(manager);
    }

    public Login login(Session session, String rawReference, String rawPin, UUID requestId) {
        String reference = rawReference.strip();
        String pin = rawPin.strip();
        if (!reference.matches("[A-Za-z0-9-]{1,64}") || !pin.matches("[0-9]{6}")) {
            throw new IllegalArgumentException("Invalid credentials format");
        }
        reference = reference.toUpperCase(Locale.ROOT);
        pins.requireKey();
        lockGuard(reference);
        Instant now = sessions.now();
        jdbc.update("INSERT INTO passenger_login_guard(login_key) VALUES (?) ON CONFLICT (login_key) DO NOTHING", reference);
        Guard guard = jdbc.queryForObject("""
                SELECT id, restricted_until FROM passenger_login_guard WHERE login_key = ?
                """, (rs, row) -> {
                    Timestamp until = rs.getTimestamp("restricted_until");
                    return new Guard(rs.getObject("id", UUID.class), until == null ? null : until.toInstant());
                }, reference);
        var group = jdbc.query("""
                SELECT g.id, (SELECT count(*) FROM passenger_credential c
                    WHERE c.booking_group_id = g.id AND c.state = 'ACTIVE') AS credential_count
                FROM passenger_booking_group g WHERE g.booking_reference = ?
                """, (rs, row) -> new Group(rs.getObject("id", UUID.class), rs.getLong("credential_count")), reference)
                .stream().findFirst().orElse(null);
        UUID groupId = group == null ? null : group.id();
        if (guard.restrictedUntil() != null && now.isBefore(guard.restrictedUntil())) {
            Duration remaining = Duration.between(now, guard.restrictedUntil());
            event(now, "PASSENGER_LOGIN", "RESTRICTED", "BOOKING_GROUP", groupId, requestId, "LOGIN_RESTRICTED");
            return new Login(null, remaining.toSeconds() + (remaining.getNano() == 0 ? 0 : 1));
        }

        var credential = jdbc.query("""
                SELECT passenger_id, pin_hash FROM passenger_credential
                WHERE booking_group_id = ?::uuid AND pin_lookup = ? AND state = 'ACTIVE'
                """, (rs, row) -> new Credential(rs.getObject("passenger_id", UUID.class), rs.getString("pin_hash")),
                groupId, pins.lookup(pin)).stream().findFirst().orElse(null);
        boolean matches = encoder.matches(pin, credential == null ? dummyHash : credential.pinHash());
        Optional<SignedIn> passenger = matches && credential != null
                ? access.eligiblePassenger(credential.passengerId()) : Optional.empty();
        if (passenger.isPresent()) {
            var signedIn = passenger.get();
            sessions.signIn(session, signedIn.id());
            event(now, "PASSENGER_LOGIN", "SUCCESS", "PASSENGER", signedIn.id(), requestId, null);
            return new Login(signedIn, null);
        }

        jdbc.update("INSERT INTO passenger_login_failure(guard_id, failed_at) VALUES (?, ?)", guard.id(), Timestamp.from(now));
        long failures = jdbc.queryForObject("""
                SELECT count(*) FROM passenger_login_failure WHERE guard_id = ? AND failed_at > ?
                """, Long.class, guard.id(), Timestamp.from(now.minus(WINDOW)));
        // A group without active credentials gets the unknown-reference limit (F-09.1), so it is never 0.
        long limit = 10 * Math.max(1, group == null ? 0 : group.credentialCount());
        if (failures >= limit) {
            jdbc.update("UPDATE passenger_login_guard SET restricted_until = ? WHERE id = ?",
                    Timestamp.from(now.plus(RESTRICTION)), guard.id());
            event(now, "PASSENGER_LOGIN", "RESTRICTED", "BOOKING_GROUP", groupId, requestId, "LOGIN_RESTRICTED");
            return new Login(null, RESTRICTION.toSeconds());
        }
        event(now, "PASSENGER_LOGIN", "FAILURE", "BOOKING_GROUP", groupId, requestId, "INVALID_CREDENTIALS");
        return new Login(null, null);
    }

    public void logout(Session session, SignedIn passenger, UUID requestId) {
        if (passenger != null) {
            event(sessions.now(), "PASSENGER_LOGOUT", "SUCCESS", "PASSENGER", passenger.id(), requestId, null);
        }
        sessions.end(session);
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
                WHERE g.restricted_until IS NULL OR g.restricted_until <= clock_timestamp()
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
                        WHERE g.login_key = ? AND (g.restricted_until IS NULL OR g.restricted_until <= ?)
                        AND NOT EXISTS (SELECT 1 FROM passenger_login_failure f WHERE f.guard_id = g.id)
                        """, reference, Timestamp.from(now));
            });
        }
    }
}
