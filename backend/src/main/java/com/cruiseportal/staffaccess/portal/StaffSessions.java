package com.cruiseportal.staffaccess.portal;

import jakarta.servlet.http.HttpServletRequest;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Staff JDBC session storage and bounded global staff lock coordination (F-05, F-06 §4, F-07, ARC-10, SEC-09).
 * Public within the staffaccess module only.
 */
@Component
public class StaffSessions {
    public static final Duration INACTIVITY_LIMIT = Duration.ofMinutes(30);
    public static final Duration ANONYMOUS_INACTIVITY_LIMIT = Duration.ofMinutes(5);
    public static final String CLEAR_COOKIE_ATTRIBUTE = StaffSessions.class.getName() + ".clearCookie";
    public static final String PENDING_WORK_ATTRIBUTE = StaffSessions.class.getName() + ".pendingWork";
    public static final String SKIP_ACTIVITY_RENEWAL_ATTRIBUTE = StaffSessions.class.getName() + ".skipActivityRenewal";
    private static final int CLEANUP_BATCH_SIZE = 1000;
    private static final int CLEANUP_MAX_BATCHES = 100;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> CREDENTIAL_MODES = Set.of("PERMANENT", "TEMPORARY");

    private final JdbcTemplate jdbc;
    private final SessionRepository<Session> sessions;
    private final TransactionTemplate transaction;
    private final ReentrantLock localLock = new ReentrantLock(true);
    private final long lockWaitTimeoutMs;

    @SuppressWarnings("unchecked")
    StaffSessions(JdbcTemplate jdbc, JdbcIndexedSessionRepository sessions, PlatformTransactionManager manager,
            @Value("${staff.lock.wait-timeout-ms:5000}") long lockWaitTimeoutMs) {
        if (lockWaitTimeoutMs <= 0) {
            throw new IllegalArgumentException("staff.lock.wait-timeout-ms must be positive");
        }
        this.jdbc = jdbc;
        this.sessions = (SessionRepository<Session>) (Object) sessions;
        this.transaction = new TransactionTemplate(manager);
        this.lockWaitTimeoutMs = lockWaitTimeoutMs;
    }

    public long lockWaitTimeoutMs() {
        return lockWaitTimeoutMs;
    }

    /** Executes work in a standalone database transaction without acquiring the global staff advisory lock (SEC-09). */
    public <T> T inTransaction(Supplier<T> work) {
        return transaction.execute(status -> work.get());
    }

    /**
     * Acquires the in-process staff gate before opening a PostgreSQL transaction so waiting staff requests do not
     * occupy connection-pool slots, then bounds the PostgreSQL global staff advisory lock wait (F-06 §4, ARC-10).
     */
    public <T> T inGlobalLock(Supplier<T> work) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(lockWaitTimeoutMs);
        boolean acquired;
        try {
            acquired = localLock.tryLock(lockWaitTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new StaffLockTimeoutException();
        }
        if (!acquired) {
            throw new StaffLockTimeoutException();
        }
        try {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remainingMs <= 0) {
                throw new StaffLockTimeoutException();
            }
            return transaction.execute(status -> {
                lockAdvisory(remainingMs);
                return work.get();
            });
        } finally {
            localLock.unlock();
        }
    }

    private void lockAdvisory(long timeoutMs) {
        jdbc.queryForObject("SELECT set_config('lock_timeout', ?, true)", String.class, timeoutMs + "ms");
        jdbc.queryForList("SELECT pg_advisory_xact_lock(6006,1)");
        jdbc.queryForObject("SELECT set_config('lock_timeout', '0', true)", String.class);
    }

    public Session lockSession(String cookie) {
        if (cookie == null) {
            return null;
        }
        var expiry = jdbc.queryForList("SELECT expiry_time FROM spring_session WHERE session_id=? FOR UPDATE", Long.class, cookie);
        if (expiry.isEmpty()) {
            return null;
        }
        long checkedAt = now().toEpochMilli();
        if (checkedAt >= expiry.getFirst()) {
            sessions.deleteById(cookie);
            return null;
        }
        var session = sessions.findById(cookie);
        boolean authenticated = session.getAttribute("staffAccountId") != null;
        boolean expired = false;
        if (authenticated) {
            Long last = session.getAttribute("lastForegroundActionAt");
            String mode = session.getAttribute("credentialMode");
            expired = last == null || checkedAt - last >= INACTIVITY_LIMIT.toMillis()
                    || !CREDENTIAL_MODES.contains(mode == null ? "" : mode);
            if ("TEMPORARY".equals(mode)) {
                Long deadline = session.getAttribute("temporaryDeadline");
                expired |= deadline == null || checkedAt >= deadline;
            }
        }
        if (expired) {
            sessions.deleteById(cookie);
            return null;
        }
        session.setMaxInactiveInterval(authenticated ? INACTIVITY_LIMIT : ANONYMOUS_INACTIVITY_LIMIT);
        return session;
    }

    public Session saveCsrf(String cookie, String token) {
        return saveCsrf(lockSession(cookie), token);
    }

    public Session saveCsrf(Session existing, String token) {
        var session = existing;
        if (session == null) {
            session = sessions.createSession();
            session.setLastAccessedTime(now());
            session.setMaxInactiveInterval(ANONYMOUS_INACTIVITY_LIMIT);
        }
        session.setAttribute("csrfToken", token);
        sessions.save(session);
        return session;
    }

    public boolean exists(Session session) {
        return session != null && Boolean.TRUE.equals(
                jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM spring_session WHERE session_id=?)", Boolean.class, session.getId()));
    }

    public void renewActivity(Session session) {
        Instant actionTime = now();
        session.setMaxInactiveInterval(INACTIVITY_LIMIT);
        session.setAttribute("lastForegroundActionAt", actionTime.toEpochMilli());
        session.setLastAccessedTime(actionTime);
        sessions.save(session);
    }

    public void saveWithoutRenewing(Session session) {
        sessions.save(session);
    }

    public void delete(String sessionId) {
        if (sessionId != null) {
            sessions.deleteById(sessionId);
        }
    }

    public void revokeAll(UUID accountId) {
        jdbc.update("DELETE FROM spring_session WHERE principal_name=?", accountId.toString());
    }

    public boolean hasActiveSession(UUID accountId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM spring_session WHERE principal_name = ?
                  AND expiry_time > floor(extract(epoch FROM clock_timestamp()) * 1000)::bigint)
                """, Boolean.class, accountId.toString()));
    }

    public void cleanupExpired() {
        long cutoff = now().toEpochMilli();
        for (int batch = 0; batch < CLEANUP_MAX_BATCHES; batch++) {
            int deleted = jdbc.update("""
                    DELETE FROM spring_session
                    WHERE primary_id IN (
                        SELECT primary_id FROM spring_session WHERE expiry_time <= ? LIMIT ?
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

    public static String sessionCookie(HttpServletRequest request) {
        return StaffCsrfTokenRepository.cookie(request);
    }

    public static String token() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static boolean renewsActivity(int status) {
        return switch (status) {
            // Dispatch runs only after CSRF validation.
            case 401, 413, 429, 503 -> false;
            default -> true;
        };
    }
}
