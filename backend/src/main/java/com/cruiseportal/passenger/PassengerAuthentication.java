package com.cruiseportal.passenger;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.portal.PassengerSessions;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PassengerAuthentication implements PassengerAccess {
    public record Actor(UUID id, UUID voyageId) {}
    public record SignedIn(UUID id, UUID voyageId, VoyageSummary summary) {}
    public record VoyageSummary(String givenName, String surname, String bookingReference, String shipName, String voyageName,
            String startDate, String endDate, String shipTimezone, String cabinLabel) {}
    public record Name(String givenName) {}
    public record Login(SignedIn passenger, Long retryAfter) {}
    private record Group(UUID id, long credentialCount) {}
    private record Credential(UUID passengerId, String pinHash) {}
    private record Guard(UUID id, Instant restrictedUntil) {}
    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final Duration RESTRICTION = Duration.ofMinutes(5);

    private final JdbcTemplate jdbc;
    private final VoyageDirectory voyages;
    private final AuditTrail audit;
    private final PassengerSessions sessions;
    private final PassengerPinLookup pins;
    private final Argon2PasswordEncoder encoder;
    private final String dummyHash;
    private final TransactionTemplate transactions;

    PassengerAuthentication(JdbcTemplate jdbc, VoyageDirectory voyages, AuditTrail audit, PassengerSessions sessions,
            PassengerPinLookup pins, Argon2PasswordEncoder encoder, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.voyages = voyages;
        this.audit = audit;
        this.sessions = sessions;
        this.pins = pins;
        this.encoder = encoder;
        this.dummyHash = encoder.encode(PassengerSessions.token());
        this.transactions = new TransactionTemplate(manager);
    }

    @Override
    public Optional<UUID> currentPassengerId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated() && authentication.getPrincipal() instanceof Actor actor
                ? Optional.of(actor.id()) : Optional.empty();
    }

    @Override
    public Optional<UUID> currentVoyageId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated() && authentication.getPrincipal() instanceof Actor actor
                ? Optional.of(actor.voyageId()) : Optional.empty();
    }

    @Override
    public Optional<CardHolder> findByCard(String credential, UUID voyageId) {
        if (credential == null || credential.isEmpty() || credential.length() > 128
                || credential.chars().anyMatch(value -> value < 32 || value > 126)) {
            return Optional.empty();
        }
        return jdbc.query("""
                SELECT p.*,g.voyage_id FROM passenger_cruise_card c
                JOIN passenger_passenger p ON p.id=c.passenger_id
                JOIN passenger_booking_group g ON g.id=p.booking_group_id
                WHERE c.credential_hash=? AND c.revoked_at IS NULL AND g.voyage_id=?
                """, (rs, row) -> {
                    var person = eligibility(rs);
                    return new CardHolder(person.passengerId(), person.givenName(), person.surname(), !person.adult(),
                            rs.getBoolean("participation_active"));
                }, pins.cardHash(credential), voyageId).stream().findFirst();
    }

    @Override
    public Optional<CardHolder> cardHolder(UUID passengerId, UUID voyageId) {
        return jdbc.query("""
                SELECT p.*,g.voyage_id FROM passenger_passenger p JOIN passenger_booking_group g ON g.id=p.booking_group_id
                WHERE p.id=? AND g.voyage_id=?
                """, (rs, n) -> {
                    var person = eligibility(rs);
                    return new CardHolder(person.passengerId(), person.givenName(), person.surname(), !person.adult(), rs.getBoolean("participation_active"));
                }, passengerId, voyageId).stream().findFirst();
    }

    @Override
    public List<Eligibility> eligibility(List<UUID> passengerIds) {
        return passengerIds.stream().distinct().flatMap(id -> jdbc.query("""
                SELECT p.*,g.voyage_id FROM passenger_passenger p
                JOIN passenger_booking_group g ON g.id=p.booking_group_id WHERE p.id=?
                """, (rs, row) -> eligibility(rs), id).stream()).toList();
    }

    @Override
    public List<GroupMember> groupMembers(UUID bookingGroupId) {
        return jdbc.query("""
                SELECT p.*,g.voyage_id FROM passenger_passenger p
                JOIN passenger_booking_group g ON g.id=p.booking_group_id WHERE g.id=?
                """, (rs, row) -> new GroupMember(eligibility(rs), rs.getBoolean("onboard")), bookingGroupId);
    }

    private Eligibility eligibility(ResultSet rs) throws SQLException {
        UUID voyageId = rs.getObject("voyage_id", UUID.class);
        var voyage = voyages.find(voyageId).orElseThrow();
        boolean adult = Period.between(rs.getObject("birth_date", LocalDate.class), voyage.startDate()).getYears() >= 18;
        return new Eligibility(rs.getObject("id", UUID.class), rs.getObject("booking_group_id", UUID.class), voyageId,
                rs.getString("given_name"), rs.getString("surname"), adult,
                rs.getBoolean("participation_active") && "ACTIVE".equals(voyage.status()));
    }

    public Optional<SignedIn> eligiblePassenger(UUID passengerId) {
        return jdbc.query("""
                SELECT p.given_name, p.surname, g.booking_reference, g.voyage_id, a.cabin_id
                FROM passenger_passenger p
                JOIN passenger_booking_group g ON g.id = p.booking_group_id
                LEFT JOIN passenger_cabin_assignment a ON a.passenger_id = p.id AND a.ended_at IS NULL
                WHERE p.id = ? AND p.participation_active
                """, (rs, row) -> new PassengerRow(rs.getString("given_name"), rs.getString("surname"),
                    rs.getString("booking_reference"), rs.getObject("voyage_id", UUID.class), rs.getObject("cabin_id", UUID.class)),
                passengerId).stream().findFirst()
                .flatMap(passenger -> voyages.find(passenger.voyageId(), passenger.cabinId())
                        .filter(VoyageDirectory.Voyage::active)
                        .map(voyage -> new SignedIn(passengerId, passenger.voyageId(), new VoyageSummary(passenger.givenName(), passenger.surname(),
                                passenger.reference(), voyage.shipName(), voyage.voyageName(), voyage.startDate(), voyage.endDate(),
                                voyage.shipTimezone(), voyage.cabinLabel()))));
    }

    private record PassengerRow(String givenName, String surname, String reference, UUID voyageId, UUID cabinId) {}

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
                ? eligiblePassenger(credential.passengerId()) : Optional.empty();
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
    void cleanup() {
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
