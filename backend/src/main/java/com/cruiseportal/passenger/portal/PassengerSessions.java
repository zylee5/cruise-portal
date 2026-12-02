package com.cruiseportal.passenger.portal;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.FlushMode;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Passenger JDBC session storage. Public within the passenger module only. */
@Component
public class PassengerSessions {
    private static final Duration INACTIVITY = Duration.ofMinutes(30);
    private static final Duration ANONYMOUS_INACTIVITY = Duration.ofMinutes(5);
    private static final int CLEANUP_BATCH_SIZE = 1000;
    private static final int CLEANUP_MAX_BATCHES = 100;
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;
    private final SessionRepository<Session> sessions;

    @SuppressWarnings("unchecked")
    PassengerSessions(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        var repository = new JdbcIndexedSessionRepository(jdbc, new TransactionTemplate(manager));
        repository.setTableName("passenger_session");
        repository.setFlushMode(FlushMode.ON_SAVE);
        repository.setDefaultMaxInactiveInterval(INACTIVITY);
        repository.setCleanupCron("-");
        // Enforce expiry with the database clock while the row is locked.
        repository.setGetSessionQuery("""
                SELECT s.primary_id, s.session_id, s.creation_time, s.last_access_time,
                       -1 AS max_inactive_interval, a.attribute_name, a.attribute_bytes
                FROM %TABLE_NAME% s LEFT JOIN %TABLE_NAME%_ATTRIBUTES a ON s.primary_id = a.session_primary_id
                WHERE s.session_id = ?
                """);
        var conversion = new GenericConversionService();
        conversion.addConverter(Object.class, byte[].class, value -> {
            if (!(value instanceof String) && !(value instanceof Long)) {
                throw new IllegalArgumentException("Unsupported session attribute");
            }
            String json = value instanceof Long ? "{\"long\":" + value + "}"
                    : "{\"text\":\"" + Base64.getEncoder().encodeToString(
                    ((String) value).getBytes(StandardCharsets.UTF_8)) + "\"}";
            return json.getBytes(StandardCharsets.UTF_8);
        });
        conversion.addConverter(byte[].class, Object.class, bytes -> {
            String json = new String(bytes, StandardCharsets.UTF_8);
            if (json.matches("\\{\"long\":-?[0-9]+}")) {
                return Long.valueOf(json.substring(8, json.length() - 1));
            }
            if (json.matches("\\{\"text\":\"[A-Za-z0-9+/=]*\"}")) {
                return new String(Base64.getDecoder().decode(json.substring(9, json.length() - 2)), StandardCharsets.UTF_8);
            }
            throw new IllegalArgumentException("Invalid session attribute");
        });
        repository.setConversionService(conversion);
        sessions = (SessionRepository<Session>) (Object) repository;
    }

    public Session lock(String id) {
        if (id == null) {
            return null;
        }
        var expiry = jdbc.queryForList(
                "SELECT expiry_time FROM passenger_session WHERE session_id = ? FOR UPDATE", Long.class, id);
        if (expiry.isEmpty()) {
            return null;
        }
        long checkedAt = now().toEpochMilli();
        if (checkedAt >= expiry.getFirst()) {
            sessions.deleteById(id);
            return null;
        }
        var session = sessions.findById(id);
        Long last = session.getAttribute("lastForegroundActionAt");
        boolean authenticated = passengerId(session) != null;
        if (authenticated && (last == null || checkedAt - last >= INACTIVITY.toMillis())) {
            sessions.deleteById(id);
            return null;
        }
        session.setMaxInactiveInterval(authenticated ? INACTIVITY : ANONYMOUS_INACTIVITY);
        return session;
    }

    Session saveCsrf(Session session, String token) {
        if (session == null) {
            session = sessions.createSession();
            session.setLastAccessedTime(now());
            session.setMaxInactiveInterval(ANONYMOUS_INACTIVITY);
        }
        session.setAttribute("csrfToken", token);
        sessions.save(session);
        return session;
    }

    public void signIn(Session session, UUID passengerId) {
        session.changeSessionId();
        session.setAttribute("passengerId", passengerId.toString());
        session.setAttribute("csrfToken", token());
        renew(session);
    }

    void renew(Session session) {
        Instant at = now();
        session.setMaxInactiveInterval(INACTIVITY);
        session.setLastAccessedTime(at);
        session.setAttribute("lastForegroundActionAt", at.toEpochMilli());
        sessions.save(session);
    }

    public void end(Session session) {
        if (session != null) {
            sessions.deleteById(session.getId());
        }
    }

    public void cleanup() {
        long cutoff = now().toEpochMilli();
        for (int batch = 0; batch < CLEANUP_MAX_BATCHES; batch++) {
            int deleted = jdbc.update("""
                    DELETE FROM passenger_session
                    WHERE primary_id IN (
                        SELECT primary_id FROM passenger_session WHERE expiry_time <= ? LIMIT ?
                    )
                    """, cutoff, CLEANUP_BATCH_SIZE);
            if (deleted < CLEANUP_BATCH_SIZE) {
                break;
            }
        }
    }

    public Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    public static UUID passengerId(Session session) {
        String id = session == null ? null : session.getAttribute("passengerId");
        return id == null ? null : UUID.fromString(id);
    }

    public static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
