package com.cruiseportal.staffaccess;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditQuery;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class StaffAccessService implements StaffAccess {
    record Result(int status, Object body, String cookie, Long retry) {}
    private final JdbcTemplate jdbc;
    private final AuditTrail audit;
    private final org.springframework.session.SessionRepository<org.springframework.session.Session> sessions;
    private final JdbcIndexedSessionRepository repository;
    private final Argon2PasswordEncoder encoder;
    private final TransactionTemplate transaction;
    private final String dummy;
    @SuppressWarnings("unchecked")
    StaffAccessService(JdbcTemplate jdbc, AuditTrail audit, JdbcIndexedSessionRepository sessions,
            Argon2PasswordEncoder encoder, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.repository = sessions;
        this.sessions = (org.springframework.session.SessionRepository<org.springframework.session.Session>) (Object) sessions;
        this.encoder = encoder;
        this.transaction = new TransactionTemplate(manager);
        this.dummy = encoder.encode(token());
    }
    static String token() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    Result error(int status, String code, UUID request) {
        String message = switch (code) {
            case "INVALID_REQUEST" -> "Check the supplied information.";
            case "INVALID_CREDENTIALS" -> "Sign-in failed. Check your Staff ID and password.";
            case "AUTHENTICATION_REQUIRED" -> "Sign in to continue.";
            case "ACCESS_DENIED" -> "You do not have access to this operation.";
            case "CSRF_INVALID" -> "Refresh this page and try again.";
            case "ALREADY_AUTHENTICATED" -> "You are already signed in.";
            case "REQUEST_TOO_LARGE" -> "The request is too large.";
            case "LOGIN_RESTRICTED" -> "Sign-in is temporarily restricted. Try again later.";
            default -> "The service is unavailable. Try again later.";
        };
        return new Result(status, Map.of("code", code, "message", message, "requestId", request), null, null);
    }
    public StaffActor currentActor() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof StaffActor actor)) {
            throw new IllegalStateException("Authentication required");
        }
        var current = actor(actor.accountId().toString());
        if (current == null) {
            throw new org.springframework.security.authentication.BadCredentialsException("Authentication required");
        }
        return current;
    }
    public StaffActor requireAdministrativePermission(String permission) {
        var actor = currentActor();
        if (actor == null || !permitted(actor, permission)) {
            throw new org.springframework.security.access.AccessDeniedException("Access denied");
        }
        return actor;
    }
    private StaffActor actor(String id) {
        if (id == null) {
            return null;
        }
        var rows = jdbc.query("SELECT id, staff_id FROM staff_account WHERE id=?::uuid AND state='ACTIVE'",
                (rs, n) -> new StaffActor(rs.getObject(1, UUID.class), rs.getString(2)), id);
        return rows.isEmpty() ? null : rows.getFirst();
    }
    private boolean permitted(StaffActor actor, String permission) {
        return jdbc.queryForObject("SELECT count(*) FROM staff_admin_permission WHERE staff_account_id=? AND permission=?",
                Integer.class, actor.accountId(), permission) > 0;
    }
    private void event(String action, String outcome, StaffActor actor, String target, UUID request) {
        audit.append(new AuditEventDetails(Instant.now(), actor == null ? null : actor.accountId(),
                actor == null ? null : actor.staffId(), action,
                action.equals("AUDIT_READ") ? "AUDIT_EVENTS" : "STAFF_ACCOUNT", target, outcome, request,
                switch (outcome) {
                    case "FAILURE" -> "INVALID_CREDENTIALS";
                    case "RESTRICTED" -> "LOGIN_RESTRICTED";
                    case "DENIED" -> "ACCESS_DENIED";
                    default -> null;
                }));
    }
    org.springframework.session.Session session(String cookie) {
        if (cookie != null) {
            jdbc.queryForList("SELECT primary_id FROM spring_session WHERE session_id=? FOR UPDATE", cookie);
        }
        var session = cookie == null ? null : sessions.findById(cookie);
        boolean expired = session != null && session.getAttribute("lastForegroundActionAt") instanceof Long last
                && Instant.now().toEpochMilli() - last >= 1800000;
        if (expired) {
            sessions.deleteById(cookie);
            session = null;
        }
        return session;
    }
    org.springframework.session.Session saveCsrf(String cookie, String token) {
        var session = session(cookie);
        if (session == null) {
            session = sessions.createSession();
        }
        session.setAttribute("csrfToken", token);
        sessions.save(session);
        return session;
    }
    Result execute(String method, String path, String cookie, Map<String, String> input, UUID request) {
        return transaction.execute(status -> handle(method, path, cookie, input, request));
    }
    private Result handle(String method, String path, String cookie, Map<String, String> input, UUID request) {
        var session = session(cookie);
        var actor = session == null ? null : actor(session.getAttribute("staffAccountId"));
        if (actor != null) {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(actor, null, java.util.List.of()));
        }
        if (method.equals("POST") && path.equals("/auth/login")) {
            if (actor != null) {
                return error(409, "ALREADY_AUTHENTICATED", request);
            }
            String rawId = input.getOrDefault("staffId", "").strip();
            String id = rawId.toUpperCase(Locale.ROOT);
            String password = input.getOrDefault("password", "");
            if (!rawId.matches("[A-Za-z0-9-]+") || !id.matches("STAFF-([0-9]{6}|[1-9][0-9]{6,18})") || password.isEmpty()
                    || password.getBytes(StandardCharsets.UTF_8).length > 256
                    || !jdbc.queryForObject("SELECT valid_staff_id(?)", Boolean.class, id)) {
                return error(400, "INVALID_REQUEST", request);
            }
            jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", id);
            Instant now = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
            jdbc.update("INSERT INTO staff_login_guard(login_key) VALUES (?) ON CONFLICT DO NOTHING", id);
            var guard = jdbc.queryForMap("SELECT id, restricted_until FROM staff_login_guard WHERE login_key=?", id);
            var until = (Timestamp) guard.get("restricted_until");
            if (until != null && until.toInstant().isAfter(now)) {
                event("STAFF_LOGIN", "RESTRICTED", null, id, request);
                return new Result(429, error(429, "LOGIN_RESTRICTED", request).body(), null,
                        (long) Math.ceil((until.toInstant().toEpochMilli() - now.toEpochMilli()) / 1000.0));
            }
            var credentials = jdbc.queryForList("""
                    SELECT a.id,a.state,c.password_hash FROM staff_account a
                    JOIN staff_credential c ON c.staff_account_id=a.id WHERE a.staff_id=?
                    """, id);
            var credential = credentials.isEmpty() ? null : credentials.getFirst();
            boolean correct = encoder.matches(password, credential == null ? dummy : (String) credential.get("password_hash"));
            if (!correct || credential == null || !credential.get("state").equals("ACTIVE")) {
                jdbc.update("INSERT INTO staff_login_failure(guard_id,failed_at) VALUES (?,?)", guard.get("id"), Timestamp.from(now));
                int failures = jdbc.queryForObject("SELECT count(*) FROM staff_login_failure WHERE guard_id=? AND failed_at>?",
                        Integer.class, guard.get("id"), Timestamp.from(now.minusSeconds(900)));
                boolean restricted = failures >= 5;
                if (restricted) {
                    jdbc.update("UPDATE staff_login_guard SET restricted_until=? WHERE id=?", Timestamp.from(now.plusSeconds(900)), guard.get("id"));
                }
                event("STAFF_LOGIN", restricted ? "RESTRICTED" : "FAILURE", null, id, request);
                return new Result(restricted ? 429 : 401,
                        error(restricted ? 429 : 401, restricted ? "LOGIN_RESTRICTED" : "INVALID_CREDENTIALS", request).body(),
                        null, restricted ? 900L : null);
            }
            jdbc.update("DELETE FROM staff_login_failure WHERE guard_id=?", guard.get("id"));
            jdbc.update("UPDATE staff_login_guard SET restricted_until=NULL WHERE id=?", guard.get("id"));
            if (session == null) {
                return error(403, "CSRF_INVALID", request);
            }
            session.changeSessionId();
            session.setAttribute("csrfToken", token());
            session.setAttribute("staffAccountId", credential.get("id").toString());
            session.setAttribute("lastForegroundActionAt", now.toEpochMilli());
            sessions.save(session);
            event("STAFF_LOGIN", "SUCCESS", new StaffActor((UUID) credential.get("id"), id), id, request);
            return new Result(200, Map.of("staffId", id), session.getId(), null);
        }
        if (method.equals("POST") && path.equals("/auth/logout")) {
            if (actor != null) {
                event("STAFF_LOGOUT", "SUCCESS", actor, actor.staffId(), request);
            }
            if (session != null) {
                sessions.deleteById(session.getId());
            }
            return new Result(204, null, "", null);
        }
        if (actor == null) {
            return error(401, "AUTHENTICATION_REQUIRED", request);
        }
        if (method.equals("GET") && path.equals("/auth/session")) {
            return new Result(200, Map.of("staffId", actor.staffId()), null, null);
        }
        if (method.equals("GET") && path.equals("/audit/events")) {
            if (!permitted(actor, "audit.read")) {
                event("AUDIT_READ", "DENIED", actor, null, request);
                return error(403, "ACCESS_DENIED", request);
            }
            var query = new AuditQuery(input.containsKey("before") ? UUID.fromString(input.get("before")) : null,
                    Integer.parseInt(input.getOrDefault("limit", "20")));
            if (query.limit() < 1 || query.limit() > 100) {
                return error(400, "INVALID_REQUEST", request);
            }
            var page = audit.read(query);
            event("AUDIT_READ", "SUCCESS", actor, null, request);
            var body = new LinkedHashMap<String, Object>();
            body.put("items", page.items().stream().map(e -> {
                var item = new LinkedHashMap<String, Object>();
                item.put("id", e.id());
                item.put("occurredAt", e.entry().occurredAt());
                item.put("actorAccountId", e.entry().actorAccountId());
                item.put("actorStaffId", e.entry().actorStaffId());
                item.put("action", e.entry().action());
                item.put("targetType", e.entry().targetType());
                item.put("targetId", e.entry().targetId());
                item.put("outcome", e.entry().outcome());
                item.put("requestId", e.entry().requestId());
                item.put("reasonCode", e.entry().reasonCode());
                return item;
            }).toList());
            body.put("nextCursor", page.nextCursor());
            return new Result(200, body, null, null);
        }
        return error(400, "INVALID_REQUEST", request);
    }
    @Scheduled(fixedDelay = 60000)
    void cleanup() {
        for (String key : jdbc.queryForList("SELECT login_key FROM staff_login_guard", String.class)) {
            transaction.executeWithoutResult(status -> {
                jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", key);
                jdbc.update("""
                        DELETE FROM staff_login_failure WHERE guard_id IN
                        (SELECT id FROM staff_login_guard WHERE login_key=?) AND failed_at<=clock_timestamp()-interval '15 minutes'
                        """, key);
                jdbc.update("""
                        DELETE FROM staff_login_guard g WHERE login_key=?
                        AND (restricted_until IS NULL OR restricted_until<=clock_timestamp())
                        AND NOT EXISTS(SELECT 1 FROM staff_login_failure f WHERE f.guard_id=g.id)
                        """, key);
            });
        }
        repository.cleanUpExpiredSessions();
    }
}
