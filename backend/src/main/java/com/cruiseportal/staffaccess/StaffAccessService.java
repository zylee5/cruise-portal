package com.cruiseportal.staffaccess;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditQuery;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.List;
import java.util.function.Supplier;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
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
    record SessionContext(org.springframework.session.Session session, StaffActor actor, boolean temporary) {}
    record TemporaryPrincipal(UUID accountId, String staffId) {}
    static final Duration INACTIVITY_LIMIT = Duration.ofMinutes(30);
    private final JdbcTemplate jdbc;
    private final AuditTrail audit;
    private final org.springframework.session.SessionRepository<org.springframework.session.Session> sessions;
    private final Argon2PasswordEncoder encoder;
    private final TransactionTemplate transaction;
    private final String dummy;
    private final StaffAccountManagement accounts;
    private final StaffVenueManagement venues;
    private final StaffIdentityProtection protection;
    private final tools.jackson.databind.ObjectMapper mapper;
    private final DemoAccountGuard guard;
    private final TransactionTemplate separateAudit;
    @SuppressWarnings("unchecked")
    StaffAccessService(JdbcTemplate jdbc, AuditTrail audit, JdbcIndexedSessionRepository sessions,
            Argon2PasswordEncoder encoder, PlatformTransactionManager manager, StaffAccountManagement accounts,
            StaffIdentityProtection protection, tools.jackson.databind.ObjectMapper mapper, StaffVenueManagement venues,
            DemoAccountGuard guard) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.sessions = (org.springframework.session.SessionRepository<org.springframework.session.Session>) (Object) sessions;
        this.encoder = encoder;
        this.transaction = new TransactionTemplate(manager);
        this.dummy = encoder.encode(token());
        this.accounts = accounts;
        this.venues = venues;
        this.protection = protection;
        this.mapper = mapper;
        this.guard = guard;
        // The upload refusal throws in the dining request, which rolls back its transaction. The audit record must survive.
        this.separateAudit = new TransactionTemplate(manager);
        this.separateAudit.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    @Override
    public String displayName(UUID accountId) {
        return accountId == null ? null : accounts.fullName(accountId);
    }

    @Override
    public String staffId(UUID accountId) {
        return jdbc.queryForObject("SELECT staff_id FROM staff_account WHERE id=?", String.class, accountId);
    }

    static String token() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    private Map<String, Object> permanentSession(UUID accountId, String staffId) {
        var body = new LinkedHashMap<String, Object>();
        body.put("staffId", staffId);
        body.put("passwordChangeRequired", false);
        var permissions = accounts.permissions(accountId);
        body.put("administrativePermissions", permissions);
        var names = jdbc.queryForList("""
                SELECT DISTINCT r.name FROM staff_venue_assignment a JOIN staff_role r ON r.id=a.role_id
                WHERE a.staff_account_id=? ORDER BY r.name LIMIT 2
                """, String.class, accountId);
        body.put("roleLabel", switch (names.size()) {
            case 0 -> permissions.isEmpty() ? "No venue role" : "Administrator";
            case 1 -> names.getFirst();
            default -> "Multiple venue roles";
        });
        body.put("fullName", accounts.fullName(accountId));
        return body;
    }
    static Result error(int status, String code, UUID request) {
        String message = switch (code) {
            case "INVALID_REQUEST" -> "Some details aren't valid. Check the highlighted fields.";
            case "INVALID_CREDENTIALS" -> "Sign-in failed. Check your Staff ID and password.";
            case "AUTHENTICATION_REQUIRED" -> "Sign in to continue.";
            case "ACCESS_DENIED" -> "You do not have access to this operation.";
            case "DEMO_ACCOUNT_PROTECTED" -> "This account is part of the public demo, so this change is blocked. Use a practice account instead.";
            case "CSRF_INVALID" -> "Refresh this page and try again.";
            case "ALREADY_AUTHENTICATED" -> "You are already signed in.";
            case "FILE_TOO_LARGE" -> "Use a file of 5 MB or less.";
            case "REQUEST_TOO_LARGE" -> "The request is too large.";
            case "LOGIN_RESTRICTED" -> "Sign-in is temporarily restricted. Try again later.";
            case "ROLE_NOT_FOUND" -> "The role no longer exists.";
            case "VENUE_NOT_FOUND" -> "The venue could not be found.";
            case "ROLE_NAME_TAKEN" -> "Choose a name that is unique for this venue type.";
            case "ROLE_IN_USE" -> "Remove the role's venue assignments before you delete it.";
            case "PREVIEW_STALE" -> "Review the latest impact before you confirm the change.";
            case "ACCOUNT_NOT_ASSIGNABLE" -> "You cannot change assignments for an archived account.";
            case "ACCOUNT_NOT_FOUND" -> "The staff account was not found.";
            case "REVISION_CONFLICT" -> "Someone else changed this account. Reload the page to see the latest details.";
            case "DUPLICATE_IDENTITY" -> "This document matches an existing staff identity.";
            case "DUPLICATE_REVIEW_REQUIRED" -> "Verify that this is a different person and provide a justification.";
            case "INVALID_STATE_TRANSITION" -> "This account status change is not permitted.";
            case "REQUEST_ID_REUSED" -> "This change was already submitted. Reload the account and try again.";
            case "PASSWORD_CHANGE_REQUIRED" -> "Change your temporary password to continue.";
            case "LAST_ACCOUNT_ADMINISTRATOR" -> "Keep at least one active account administrator.";
            default -> "The service is unavailable. Try again later.";
        };
        return new Result(status, Map.of("code", code, "message", message, "requestId", request), null, null);
    }
    static Result invalidRequest(UUID request, String... fields) {
        var base = error(400, "INVALID_REQUEST", request);
        @SuppressWarnings("unchecked")
        var body = new LinkedHashMap<String, Object>((Map<String, Object>) base.body());
        body.put("fields", java.util.List.of(fields));
        return new Result(base.status(), body, null, null);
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
    @Override
    public boolean hasAdministrativePermission(String permission) {
        return permitted(currentActor(), permission);
    }

    @Override
    public List<UUID> venuesWithPermission(VenueType type, String permission) {
        if (!VenuePermissions.CATALOG.getOrDefault(type, List.of()).contains(permission)) {
            throw new IllegalArgumentException("Invalid venue permission");
        }
        return jdbc.query("""
                SELECT coalesce(a.restaurant_id,a.activity_venue_id)
                FROM staff_venue_assignment a
                JOIN staff_role_permission p ON p.role_id=a.role_id
                WHERE a.staff_account_id=? AND a.venue_type=? AND p.permission=?
                ORDER BY 1
                """, (rs, n) -> rs.getObject(1, UUID.class), currentActor().accountId(), type.name(), permission);
    }

    public StaffActor requireAdministrativePermission(String permission) {
        var actor = currentActor();
        if (actor == null || !permitted(actor, permission)) {
            throw new org.springframework.security.access.AccessDeniedException("Access denied");
        }
        return actor;
    }
    @Override
    public StaffActor requireVenuePermission(VenueRef venue, String permission) {
        List<String> catalog = venue == null || venue.type() == null ? null : VenuePermissions.CATALOG.get(venue.type());
        if (catalog == null || venue.venueId() == null || permission == null || !catalog.contains(permission)) {
            throw new IllegalArgumentException("Invalid venue permission");
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        // Only a validated permanent staff session installs a StaffActor principal.
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof StaffActor staff)) {
            throw new AccessDeniedException("Access denied");
        }
        boolean allowed = jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM staff_account s
                    JOIN staff_venue_assignment a ON a.staff_account_id=s.id
                    JOIN staff_role_permission p ON p.role_id=a.role_id
                    WHERE s.id=? AND s.state='ACTIVE' AND a.venue_type=?
                      AND coalesce(a.restaurant_id,a.activity_venue_id)=? AND p.permission=?)
                """, Boolean.class, staff.accountId(), venue.type().name(), venue.venueId(), permission);
        if (!allowed) {
            throw new AccessDeniedException("Access denied");
        }
        return staff;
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
    private static final java.util.regex.Pattern GUARDED_ACCOUNT = java.util.regex.Pattern.compile("^/accounts/(STAFF-[0-9]{6,19})(/.*)?$");
    private static final java.util.regex.Pattern GUARDED_ROLE = java.util.regex.Pattern.compile("^/roles/([0-9a-fA-F-]{36})(/delete)?$");

    /**
     * F-10 contract, Decision 13. With the guard on, refuses any change to a published demo account, and any change
     * or deletion of a role that a published account holds. Reads and previews stay available. Returns null to continue.
     */
    private Result demoGuardRefusal(String method, String path, StaffActor actor, UUID request) {
        if (!guard.enabled() || method.equals("GET")) {
            return null;
        }
        var account = GUARDED_ACCOUNT.matcher(path);
        if (account.matches() && Boolean.TRUE.equals(jdbc.query("SELECT demo_guarded FROM staff_account WHERE staff_id=?",
                rs -> rs.next() ? rs.getBoolean(1) : null, account.group(1)))) {
            return refuseProtectedChange("STAFF_ACCOUNT", account.group(1), actor, request);
        }
        var role = GUARDED_ROLE.matcher(path);
        boolean roleChange = role.matches() && (method.equals("PUT") || (method.equals("POST") && role.group(2) != null));
        if (roleChange && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM staff_venue_assignment v "
                + "JOIN staff_account a ON a.id=v.staff_account_id WHERE v.role_id=?::uuid AND a.demo_guarded)", Boolean.class, role.group(1)))) {
            return refuseProtectedChange("STAFF_ROLE", role.group(1), actor, request);
        }
        return null;
    }

    private Result refuseProtectedChange(String targetType, String target, StaffActor actor, UUID request) {
        audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(), "DEMO_ACCOUNT_GUARD", targetType, target,
                "DENIED", request, "DEMO_ACCOUNT_PROTECTED"));
        return error(403, "DEMO_ACCOUNT_PROTECTED", request);
    }

    /** F-10 contract, Decision 13: refuses a menu file upload by a published demo account, and records the refusal. */
    @Override
    public boolean refuseDemoGuardedUpload(String targetId, UUID requestId) {
        if (!guard.enabled()) {
            return false;
        }
        StaffActor actor = currentActor();
        if (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT demo_guarded FROM staff_account WHERE id=?", Boolean.class, actor.accountId()))) {
            return false;
        }
        separateAudit.executeWithoutResult(status -> audit.append(new AuditEventDetails(Instant.now(), actor.accountId(), actor.staffId(),
                "DEMO_ACCOUNT_GUARD", "DINING_MENU", targetId, "DENIED", requestId, "DEMO_ACCOUNT_PROTECTED")));
        return true;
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
        boolean expired = false;
        if (session.getAttribute("staffAccountId") != null) {
            Long last = session.getAttribute("lastForegroundActionAt");
            String mode = session.getAttribute("credentialMode");
            expired = last == null || checkedAt - last >= INACTIVITY_LIMIT.toMillis()
                    || !java.util.Set.of("PERMANENT", "TEMPORARY").contains(mode == null ? "" : mode);
            if ("TEMPORARY".equals(mode)) {
                Long deadline = session.getAttribute("temporaryDeadline");
                expired |= deadline == null || checkedAt >= deadline;
            }
        }
        if (expired) {
            sessions.deleteById(cookie);
            return null;
        }
        session.setMaxInactiveInterval(INACTIVITY_LIMIT);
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
    Result execute(StaffApiRoutes.Route route, String path, String cookie, Map<String, String> input, UUID request) {
        return execute(route, path, cookie, input, request, null);
    }

    Result execute(StaffApiRoutes.Route route, String path, String cookie, Map<String, String> input, UUID request,
            Supplier<Result> moduleRoute) {
        return execute(route, path, cookie, input, request, moduleRoute, false);
    }

    SessionContext authenticate(String cookie) {
        var session = session(cookie);
        var actor = session == null ? null : actor(session.getAttribute("staffAccountId"));
        boolean temporary = session != null && "TEMPORARY".equals(session.getAttribute("credentialMode"));
        if (temporary && session.getAttribute("staffAccountId") instanceof String id) {
            var rows = jdbc.queryForList("SELECT a.id,a.staff_id FROM staff_account a JOIN staff_credential c ON c.staff_account_id=a.id "
                    + "WHERE a.id=?::uuid AND a.state IN ('PENDING_ACTIVATION','ACTIVE') AND c.kind='TEMPORARY' AND c.expires_at>clock_timestamp()", id);
            actor = rows.isEmpty() ? null : new StaffActor((UUID) rows.getFirst().get("id"), (String) rows.getFirst().get("staff_id"));
        }
        return new SessionContext(session, actor, temporary);
    }

    Result execute(StaffApiRoutes.Route route, String path, String cookie, Map<String, String> input, UUID request,
            Supplier<Result> moduleRoute, boolean preparingUpload) {
        return transaction.execute(status -> {
            lock();
            return execute(route, path, authenticate(cookie), input, request, moduleRoute, preparingUpload);
        });
    }

    Result execute(StaffApiRoutes.Route route, String path, SessionContext context, Map<String, String> input, UUID request,
            Supplier<Result> moduleRoute, boolean preparingUpload) {
        var session = context.session();
        var actor = context.actor();
        var result = handle(route.method(), path, session, actor, context.temporary(), input, request, moduleRoute);
        if (actor != null && route.activity() == StaffApiRoutes.Activity.RENEWS && renewsActivity(result.status())
                && !(preparingUpload && result.status() == 204)
                && sessionExists(session)) {
            renewActivity(session);
        }
        return result;
    }

    boolean sessionExists(org.springframework.session.Session session) {
        return session != null && Boolean.TRUE.equals(
                jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM spring_session WHERE session_id=?)", Boolean.class, session.getId()));
    }

    static boolean renewsActivity(int status) {
        return switch (status) {
            // Dispatch runs only after CSRF validation.
            case 401, 413, 429, 503 -> false;
            default -> true;
        };
    }

    void renewActivity(org.springframework.session.Session session) {
        Instant actionTime = now();
        session.setAttribute("lastForegroundActionAt", actionTime.toEpochMilli());
        session.setLastAccessedTime(actionTime);
        sessions.save(session);
    }
    void lock() {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(6006,1)");
    }
    private Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }
    interface PendingLogin {
        Result finish();
    }

    // Called after the security filter validates CSRF in the first transaction.
    PendingLogin prepareLogin(String cookie, Map<String, String> input, UUID request) {
        var session = session(cookie);
        if (session == null) {
            return () -> error(403, "CSRF_INVALID", request);
        }
        if (session.getAttribute("staffAccountId") != null) {
            return () -> error(409, "ALREADY_AUTHENTICATED", request);
        }
        String rawId = input.getOrDefault("staffId", "").strip();
        String id = rawId.toUpperCase(Locale.ROOT);
        String password = input.getOrDefault("password", "");
        if (!rawId.matches("[A-Za-z0-9-]+") || !id.matches("STAFF-([0-9]{6}|[1-9][0-9]{6,18})") || password.isEmpty()
                || password.getBytes(StandardCharsets.UTF_8).length > 256
                || !jdbc.queryForObject("SELECT valid_staff_id(?)", Boolean.class, id)) {
            return () -> error(400, "INVALID_REQUEST", request);
        }
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", id);
        var restrictions = jdbc.queryForList("SELECT restricted_until FROM staff_login_guard WHERE login_key=? AND restricted_until>clock_timestamp()",
                Timestamp.class, id);
        Instant checkedAt = now();
        if (!restrictions.isEmpty() && restrictions.getFirst().toInstant().isAfter(checkedAt)) {
            var refusal = loginRestricted(id, request, checkedAt, restrictions.getFirst());
            return () -> refusal;
        }
        String csrf = session.getAttribute("csrfToken");
        var snapshot = loginCredential(id);
        String hash = snapshot == null ? dummy : (String) snapshot.get("password_hash");
        return () -> {
            boolean matches = encoder.matches(password, hash);
            return transaction.execute(status -> completeLogin(cookie, csrf, id, request, snapshot, matches));
        };
    }

    private Map<String, Object> loginCredential(String id) {
        var credentials = jdbc.queryForList("""
                SELECT a.id,a.state,c.password_hash,c.kind,c.expires_at FROM staff_account a
                JOIN staff_credential c ON c.staff_account_id=a.id WHERE a.staff_id=?
                """, id);
        return credentials.isEmpty() ? null : credentials.getFirst();
    }

    private Result loginRestricted(String id, UUID request, Instant now, Timestamp until) {
        event("STAFF_LOGIN", "RESTRICTED", null, id, request);
        return new Result(429, error(429, "LOGIN_RESTRICTED", request).body(), null,
                (long) Math.ceil((until.toInstant().toEpochMilli() - now.toEpochMilli()) / 1000.0));
    }

    private Result completeLogin(String cookie, String csrf, String id, UUID request, Map<String, Object> snapshot, boolean matches) {
        lock();
        var session = session(cookie);
        if (session == null || csrf == null || !csrf.equals(session.getAttribute("csrfToken"))) {
            return error(403, "CSRF_INVALID", request);
        }
        if (session.getAttribute("staffAccountId") != null) {
            return error(409, "ALREADY_AUTHENTICATED", request);
        }
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", id);
        Instant now = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
        jdbc.update("INSERT INTO staff_login_guard(login_key) VALUES (?) ON CONFLICT DO NOTHING", id);
        var guard = jdbc.queryForMap("SELECT id, restricted_until FROM staff_login_guard WHERE login_key=?", id);
        var until = (Timestamp) guard.get("restricted_until");
        if (until != null && until.toInstant().isAfter(now)) {
            return loginRestricted(id, request, now, until);
        }
        var credential = loginCredential(id);
        boolean correct = matches && snapshot != null && snapshot.equals(credential);
        boolean usableTemporary = credential != null && credential.get("kind").equals("TEMPORARY")
                && ((Timestamp) credential.get("expires_at")).toInstant().isAfter(now)
                && java.util.Set.of("ACTIVE", "PENDING_ACTIVATION").contains(credential.get("state"));
        boolean usablePermanent = credential != null && credential.get("kind").equals("PERMANENT") && credential.get("state").equals("ACTIVE");
        if (!correct || !(usableTemporary || usablePermanent)) {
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
        session.changeSessionId();
        session.setAttribute("csrfToken", token());
        session.setAttribute("staffAccountId", credential.get("id").toString());
        session.setAttribute("credentialMode", usableTemporary ? "TEMPORARY" : "PERMANENT");
        if (usableTemporary) {
            session.setAttribute("temporaryDeadline", ((Timestamp) credential.get("expires_at")).toInstant().toEpochMilli());
        } else {
            session.removeAttribute("temporaryDeadline");
        }
        renewActivity(session);
        event("STAFF_LOGIN", "SUCCESS", new StaffActor((UUID) credential.get("id"), id), id, request);
        return new Result(200, usableTemporary ? Map.of("staffId", id, "passwordChangeRequired", true)
                : permanentSession((UUID) credential.get("id"), id), session.getId(), null);
    }

    private Result handle(String method, String path, org.springframework.session.Session session,
            StaffActor actor, boolean temporary, Map<String, String> input, UUID request, Supplier<Result> moduleRoute) {
        if (actor != null && !temporary) {
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(actor, null, java.util.List.of()));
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
            return new Result(200, temporary ? Map.of("staffId", actor.staffId(), "passwordChangeRequired", true)
                    : permanentSession(actor.accountId(), actor.staffId()), null, null);
        }
        if (method.equals("POST") && path.equals("/auth/password")) {
            if (!temporary) {
                return error(409, "INVALID_STATE_TRANSITION", request);
            }
            var body = mapper.readTree(input.getOrDefault("_body", "{}"));
            for (String field : java.util.List.of("temporaryPassword", "newPassword", "confirmPassword")) {
                if (!body.path(field).isString()) {
                    return invalidRequest(request, field);
                }
            }
            String old = body.get("temporaryPassword").asString();
            String password = body.get("newPassword").asString();
            if (old.getBytes(StandardCharsets.UTF_8).length > 256) {
                return invalidRequest(request, "temporaryPassword");
            }
            if (!password.equals(body.get("confirmPassword").asString())) {
                return invalidRequest(request, "confirmPassword");
            }
            protection.password(password);
            var credential = jdbc.queryForMap("SELECT * FROM staff_credential WHERE staff_account_id=?", actor.accountId());
            if (!encoder.matches(old, (String) credential.get("password_hash"))) {
                return error(401, "INVALID_CREDENTIALS", request);
            }
            if (encoder.matches(password, (String) credential.get("password_hash"))) {
                return invalidRequest(request, "newPassword");
            }
            jdbc.update("UPDATE staff_credential SET password_hash=?,kind='PERMANENT',expires_at=NULL WHERE staff_account_id=?",
                    encoder.encode(password), actor.accountId());
            jdbc.update("UPDATE staff_account SET state='ACTIVE',activated_at=coalesce(activated_at,clock_timestamp()),revision=revision+1 WHERE id=?",
                    actor.accountId());
            accounts.revoke(actor.accountId());
            accounts.event("STAFF_PASSWORD_CHANGE", actor, actor.staffId(), request, false);
            return new Result(204, null, "", null);
        }
        if (temporary) {
            return error(403, "PASSWORD_CHANGE_REQUIRED", request);
        }
        if (moduleRoute != null) {
            try {
                return moduleRoute.get();
            } catch (AccessDeniedException denied) {
                return error(403, "ACCESS_DENIED", request);
            }
        }
        Result protectedChange = demoGuardRefusal(method, path, actor, request);
        if (protectedChange != null) {
            return protectedChange;
        }
        if (path.equals("/roles") || path.startsWith("/roles/")) {
            return venues.roles(method, path, actor, input.getOrDefault("_body", "{}"), request);
        }
        if (path.startsWith("/accounts/") && path.contains("/assignments")) {
            return venues.assignments(method, path, actor, input.getOrDefault("_body", "{}"), request);
        }
        if (path.equals("/accounts") || path.startsWith("/accounts/")) {
            return accounts.execute(method, path, actor, input, request);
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
                if (e.entry().targetRevision() != null) {
                    item.put("targetRevision", e.entry().targetRevision());
                }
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
        jdbc.update("DELETE FROM spring_session WHERE expiry_time <= ?", now().toEpochMilli());
    }
}
