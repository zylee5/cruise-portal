package com.cruiseportal.staffaccess.portal;

import com.cruiseportal.ApiError;
import com.cruiseportal.DeferredResponse;
import com.cruiseportal.DeferredTransfer;
import com.cruiseportal.PortalOpenApi;
import com.cruiseportal.RequestFailureLog;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import com.cruiseportal.staffaccess.login.StaffLogin;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.session.Session;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.databind.ObjectMapper;

@Component
class StaffApiFilter extends OncePerRequestFilter {
    static final String AUTHORITY_STAFF = "PORTAL_STAFF";
    static final String AUTHORITY_TEMPORARY = "PORTAL_STAFF_TEMPORARY";
    static final String RESULT = StaffApiFilter.class.getName() + ".result";
    private static final String PREFIX = "/api/v1/staff";
    private static final String LOGIN = StaffApiFilter.class.getName() + ".login";
    private static final String INPUT = StaffApiFilter.class.getName() + ".input";
    private static final String REQUEST_ID = StaffApiFilter.class.getName() + ".requestId";
    private static final String AUTH_ROUTE = StaffApiFilter.class.getName() + ".authRoute";
    private static final String SESSION_CONTEXT = StaffApiFilter.class.getName() + ".sessionContext";
    private static final Pattern BULK_ASSIGNMENTS = Pattern.compile("^/accounts/STAFF-[0-9]{6,19}/assignments$");
    private static final Pattern DINING_BATCH = Pattern.compile(
            "^/dining/restaurants/[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}/sessions/batch(?:-preview)?$");
    private static final Pattern MENU_FILE_UPLOAD = Pattern.compile(
            "^/dining/(?:restaurants/[^/]+/menu-files|menus/[^/]+/file)$");
    private static final Pattern MENU_JSON_WRITE = Pattern.compile(
            "^/dining/(?:restaurants/[^/]+/(?:menus|permanent-menu|menu-plan(?:/cells(?:/remove)?|/rotation(?:-preview)?))|"
                    + "menus/[^/]+(?:/delete)?|menu-files/[^/]+/(?:cancel|dismiss)|sessions/[^/]+/menu)$");
    private static final int DEFAULT_BODY_LIMIT = 8192;
    private static final int BULK_ASSIGNMENT_BODY_LIMIT = 32768;
    private static final int DINING_BATCH_BODY_LIMIT = 65536;
    private static final int MENU_BODY_LIMIT = 1_048_576;

    /** Portal authentication routes and OpenAPI that remain in the portal adapter (Exception X1, ARC-16). */
    enum AuthRoute {
        CSRF("GET", "/auth/csrf"),
        LOGIN("POST", "/auth/login"),
        SESSION("GET", "/auth/session"),
        LOGOUT("POST", "/auth/logout"),
        OPENAPI("GET", "/openapi");

        final String method;
        final String path;

        AuthRoute(String method, String path) {
            this.method = method;
            this.path = path;
        }

        static AuthRoute match(String method, String path) {
            for (AuthRoute route : values()) {
                if (route.method.equals(method) && route.path.equals(path)) {
                    return route;
                }
            }
            return null;
        }
    }

    private record SessionContext(Session session, StaffActor actor, boolean temporary) {}

    private record FilePayload(byte[] bytes, Map<String, String> headers) {}

    private final StaffSessions sessions;
    private final StaffAuthorization authorization;
    private final StaffLogin login;
    private final ObjectMapper mapper;
    private final ObjectProvider<PortalOpenApi> openApi;
    private final boolean openApiEnabled;

    StaffApiFilter(StaffSessions sessions, StaffAuthorization authorization, StaffLogin login,
            ObjectMapper mapper, ObjectProvider<PortalOpenApi> openApi,
            @Value("${cruise.openapi.enabled:false}") boolean openApiEnabled) {
        this.sessions = sessions;
        this.authorization = authorization;
        this.login = login;
        this.mapper = mapper;
        this.openApi = openApi;
        this.openApiEnabled = openApiEnabled;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!request.getRequestURI().startsWith(PREFIX + "/")) {
            chain.doFilter(request, response);
            return;
        }
        UUID id = UUID.randomUUID();
        request.setAttribute(REQUEST_ID, id);
        request.setAttribute(ApiError.REQUEST_ID_ATTRIBUTE, id);
        response.setHeader("X-Request-ID", id.toString());
        response.setHeader("Cache-Control", "no-store");
        StaffResult result;
        DeferredResponse deferred = null;
        AuthRoute authRoute = null;
        HttpServletRequest dispatched = request;
        try {
            if (!request.isSecure()) {
                result = StaffResult.error(403, "ACCESS_DENIED", id);
            } else {
                String path = request.getRequestURI().substring(PREFIX.length());
                authRoute = AuthRoute.match(request.getMethod(), path);
                if (authRoute == AuthRoute.OPENAPI) {
                    PortalOpenApi spec = openApiEnabled ? openApi.getIfAvailable() : null;
                    if (spec == null) {
                        write(response, StaffResult.error(404, "NOT_FOUND", id));
                        return;
                    }
                    response.setStatus(200);
                    response.setContentType("application/json");
                    response.getOutputStream().write(spec.staff(request));
                    return;
                }
                request.setAttribute(AUTH_ROUTE, authRoute);
                Map<String, String> input = new HashMap<>();
                boolean upload = request.getMethod().equals("POST") && MENU_FILE_UPLOAD.matcher(path).matches();
                if (authRoute == AuthRoute.LOGIN || authRoute == AuthRoute.LOGOUT) {
                    byte[] body = request.getInputStream().readNBytes(DEFAULT_BODY_LIMIT + 1);
                    if (body.length > DEFAULT_BODY_LIMIT) {
                        write(response, StaffResult.error(413, "REQUEST_TOO_LARGE", id));
                        return;
                    }
                    if (body.length > 0) {
                        var tree = mapper.readTree(body);
                        if (!tree.isObject()) {
                            throw new IllegalArgumentException("Invalid request");
                        }
                        for (String key : List.of("staffId", "password")) {
                            if (tree.has(key)) {
                                if (!tree.get(key).isString()) {
                                    throw new IllegalArgumentException("Invalid request");
                                }
                                input.put(key, tree.get(key).asString());
                            }
                        }
                    }
                } else if (authRoute == null && !upload
                        && (request.getMethod().equals("POST") || request.getMethod().equals("PUT"))) {
                    int limit = bodyLimit(path);
                    if (request.getContentLengthLong() > limit) {
                        write(response, StaffResult.error(413, "REQUEST_TOO_LARGE", id));
                        return;
                    }
                    byte[] body = request.getInputStream().readNBytes(limit + 1);
                    if (body.length > limit) {
                        write(response, StaffResult.error(413, "REQUEST_TOO_LARGE", id));
                        return;
                    }
                    dispatched = new CachedBodyRequest(request, body);
                }
                dispatched.setAttribute(INPUT, input);
                var buffered = new DeferredResponse(response);
                deferred = buffered;
                HttpServletRequest activeRequest = dispatched;
                if (authRoute == AuthRoute.CSRF) {
                    // SEC-09: anonymous CSRF issuance executes in a short standalone transaction without the global lock.
                    result = sessions.inTransaction(() -> {
                        var session = sessions.lockSession(StaffCsrfTokenRepository.cookie(activeRequest));
                        var context = new SessionContext(session, null, false);
                        activeRequest.setAttribute(SESSION_CONTEXT, context);
                        activeRequest.setAttribute(StaffCsrfTokenRepository.SESSION_LOADED, Boolean.TRUE);
                        activeRequest.setAttribute(StaffCsrfTokenRepository.SESSION, session);
                        if (session != null) {
                            activeRequest.setAttribute(StaffCsrfTokenRepository.COOKIE, session.getId());
                        }
                        SecurityContextHolder.clearContext();
                        try {
                            chain.doFilter(activeRequest, buffered);
                        } catch (ServletException | IOException failure) {
                            throw new IllegalStateException("Staff request failed", failure);
                        }
                        return (StaffResult) activeRequest.getAttribute(RESULT);
                    });
                } else {
                    // Keep the session lock from CSRF validation through the business operation.
                    // Write the response only after the transaction commits.
                    result = sessions.inGlobalLock(() -> {
                        var context = authenticate(StaffCsrfTokenRepository.cookie(activeRequest));
                        activeRequest.setAttribute(SESSION_CONTEXT, context);
                        activeRequest.setAttribute(StaffCsrfTokenRepository.SESSION_LOADED, Boolean.TRUE);
                        activeRequest.setAttribute(StaffCsrfTokenRepository.SESSION, context.session());
                        if (context.session() != null) {
                            activeRequest.setAttribute(StaffCsrfTokenRepository.COOKIE, context.session().getId());
                        }
                        installAuthentication(context);
                        try {
                            chain.doFilter(activeRequest, buffered);
                        } catch (ServletException | IOException failure) {
                            throw new IllegalStateException("Staff request failed", failure);
                        }
                        var handled = (StaffResult) activeRequest.getAttribute(RESULT);
                        if (handled != null) {
                            if (context.temporary() && context.actor() != null && handled.status() == 403
                                    && isPasswordChangeRequired(handled) && sessions.exists(context.session())) {
                                sessions.renewActivity(context.session());
                            }
                            return handled;
                        }
                        if (activeRequest.getAttribute(LOGIN) != null
                                || activeRequest.getAttribute(DeferredTransfer.ATTRIBUTE) != null
                                || activeRequest.getAttribute(StaffSessions.PENDING_WORK_ATTRIBUTE) != null) {
                            return null;
                        }
                        if (context.actor() != null
                                && !Boolean.TRUE.equals(activeRequest.getAttribute(StaffSessions.SKIP_ACTIVITY_RENEWAL_ATTRIBUTE))
                                && renewsMvcActivity(activeRequest, buffered.getStatus())
                                && sessions.exists(context.session())) {
                            sessions.renewActivity(context.session());
                        }
                        return null;
                    });
                }
                Object transfer = activeRequest.getAttribute(DeferredTransfer.ATTRIBUTE);
                if (transfer instanceof DeferredTransfer.Upload deferredUpload) {
                    result = completeUpload(request, deferredUpload, id);
                } else if (transfer instanceof DeferredTransfer.Download deferredDownload) {
                    result = completeDownload(request, deferredDownload, id);
                }
                if (activeRequest.getAttribute(StaffSessions.PENDING_WORK_ATTRIBUTE) instanceof Supplier<?> pendingWork) {
                    result = (StaffResult) pendingWork.get();
                }
                if (request.getAttribute(LOGIN) instanceof StaffLogin.PendingLogin pending) {
                    result = toLoginResult(pending.finish(), id);
                }
            }
        } catch (StaffMultipart.FileTooLarge tooLarge) {
            result = StaffResult.error(413, "FILE_TOO_LARGE", id);
        } catch (IllegalArgumentException | tools.jackson.core.JacksonException invalid) {
            result = StaffResult.error(400, "INVALID_REQUEST", id);
        } catch (AccessDeniedException denied) {
            result = StaffResult.error(403, "ACCESS_DENIED", id);
        } catch (Exception unavailable) {
            // Never log credential bodies, cookies, or SQL parameter values.
            RequestFailureLog.unavailable(id, routeTemplate(dispatched, authRoute), unavailable);
            result = StaffResult.error(503, "SERVICE_UNAVAILABLE", id);
        } finally {
            request.removeAttribute(SESSION_CONTEXT);
            request.removeAttribute(StaffCsrfTokenRepository.SESSION_LOADED);
            request.removeAttribute(StaffCsrfTokenRepository.SESSION);
            request.removeAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
            request.removeAttribute(DeferredTransfer.ATTRIBUTE);
            request.removeAttribute(StaffSessions.PENDING_WORK_ATTRIBUTE);
            request.removeAttribute(StaffSessions.SKIP_ACTIVITY_RENEWAL_ATTRIBUTE);
            SecurityContextHolder.clearContext();
        }
        boolean clearCookie = Boolean.TRUE.equals(request.getAttribute(StaffSessions.CLEAR_COOKIE_ATTRIBUTE));
        request.removeAttribute(StaffSessions.CLEAR_COOKIE_ATTRIBUTE);
        if (result != null) {
            write(response, result);
        } else {
            if (clearCookie) {
                response.addHeader("Set-Cookie", "STAFF_SESSION=; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=0");
            }
            deferred.writeTo(response);
        }
    }

    private static int bodyLimit(String path) {
        if (MENU_JSON_WRITE.matcher(path).matches()) {
            return MENU_BODY_LIMIT;
        }
        if (DINING_BATCH.matcher(path).matches()) {
            return DINING_BATCH_BODY_LIMIT;
        }
        if (BULK_ASSIGNMENTS.matcher(path).matches()) {
            return BULK_ASSIGNMENT_BODY_LIMIT;
        }
        return DEFAULT_BODY_LIMIT;
    }

    private SessionContext authenticate(String cookie) {
        var session = sessions.lockSession(cookie);
        var actor = session == null ? null : authorization.activeActor(session.getAttribute("staffAccountId"));
        boolean temporary = session != null && "TEMPORARY".equals(session.getAttribute("credentialMode"));
        if (temporary && session.getAttribute("staffAccountId") instanceof String accountId) {
            actor = authorization.temporaryActor(accountId);
        }
        return new SessionContext(session, actor, temporary);
    }

    private static void installAuthentication(SessionContext context) {
        if (context.actor() == null) {
            SecurityContextHolder.clearContext();
            return;
        }
        if (context.temporary()) {
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(
                            new StaffAuthorization.TemporaryPrincipal(
                                    context.actor().accountId(), context.actor().staffId()),
                            null, List.of(new SimpleGrantedAuthority(AUTHORITY_TEMPORARY))));
        } else {
            SecurityContextHolder.getContext().setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(
                            context.actor(), null, List.of(new SimpleGrantedAuthority(AUTHORITY_STAFF))));
        }
    }

    private StaffResult completeUpload(HttpServletRequest request, DeferredTransfer.Upload upload, UUID id)
            throws IOException {
        byte[] multipart = request.getInputStream().readNBytes(StaffMultipart.BODY_LIMIT + 1);
        if (multipart.length > StaffMultipart.BODY_LIMIT) {
            return StaffResult.error(413, "FILE_TOO_LARGE", id);
        }
        var fields = StaffMultipart.parse(request.getContentType(), multipart);
        byte[] content = Base64.getDecoder().decode(fields.get("file"));
        String filename = fields.get("filename");
        String mutationId = fields.get("mutationId");
        // Stage bytes to object storage outside the shared staff advisory lock and request transaction (F-06 §4, ARC-10).
        String stagedKey = upload.stage().apply(new DeferredTransfer.UploadInput(mutationId, content, filename));
        String cookie = StaffCsrfTokenRepository.cookie(request);
        String csrfHeader = request.getHeader("X-CSRF-TOKEN");
        var shouldDiscard = new AtomicBoolean(false);
        var shouldQueueOrphan = new AtomicBoolean(false);
        StaffResult result;
        try {
            result = sessions.inGlobalLock(() -> {
                var context = authenticate(cookie);
                if (context.session() == null || context.actor() == null) {
                    shouldQueueOrphan.set(true);
                    return StaffResult.error(401, "AUTHENTICATION_REQUIRED", id);
                }
                if (context.temporary()) {
                    if (sessions.exists(context.session())) {
                        sessions.renewActivity(context.session());
                    }
                    shouldQueueOrphan.set(true);
                    return StaffResult.error(403, "PASSWORD_CHANGE_REQUIRED", id);
                }
                String token = context.session().getAttribute("csrfToken");
                // Compare in constant time, as the framework CSRF filter does (ARC-12.1).
                if (token == null || csrfHeader == null || !MessageDigest.isEqual(
                        token.getBytes(StandardCharsets.UTF_8), csrfHeader.getBytes(StandardCharsets.UTF_8))) {
                    shouldQueueOrphan.set(true);
                    return StaffResult.error(403, "CSRF_INVALID", id);
                }
                installAuthentication(context);
                var completed = upload.complete().apply(
                        new DeferredTransfer.StagedUpload(mutationId, content, filename, stagedKey));
                if (completed.discardStaged()) {
                    shouldDiscard.set(true);
                }
                if (StaffSessions.renewsActivity(completed.status()) && sessions.exists(context.session())) {
                    sessions.renewActivity(context.session());
                }
                return new StaffResult(completed.status(), completed.body(), null, null);
            });
        } catch (RuntimeException failure) {
            if (stagedKey != null) {
                upload.queueOrphan().accept(stagedKey);
            }
            throw failure;
        }
        if (stagedKey != null) {
            if (shouldDiscard.get()) {
                upload.discard().accept(stagedKey);
            } else if (shouldQueueOrphan.get()) {
                upload.queueOrphan().accept(stagedKey);
            }
        }
        return result;
    }

    private StaffResult completeDownload(HttpServletRequest request, DeferredTransfer.Download download, UUID id) {
        // Fetch object bytes outside the shared staff advisory lock and request transaction (F-06 §4, ARC-10).
        byte[] bytes = download.fetch().get();
        String cookie = StaffCsrfTokenRepository.cookie(request);
        return sessions.inGlobalLock(() -> {
            var context = authenticate(cookie);
            if (context.actor() == null) {
                return StaffResult.error(401, "AUTHENTICATION_REQUIRED", id);
            }
            if (context.temporary()) {
                if (sessions.exists(context.session())) {
                    sessions.renewActivity(context.session());
                }
                return StaffResult.error(403, "PASSWORD_CHANGE_REQUIRED", id);
            }
            installAuthentication(context);
            var completed = download.complete().apply(bytes);
            if (StaffSessions.renewsActivity(completed.status()) && sessions.exists(context.session())) {
                sessions.renewActivity(context.session());
            }
            Object payload = completed.body() instanceof byte[] raw
                    ? new FilePayload(raw, completed.headers())
                    : completed.body();
            return new StaffResult(completed.status(), payload, null, null);
        });
    }

    void authenticationRequired(HttpServletRequest request) {
        UUID id = requestId(request);
        request.setAttribute(RESULT, StaffResult.error(401, "AUTHENTICATION_REQUIRED", id));
    }

    void accessDenied(HttpServletRequest request, AccessDeniedException denied) {
        if (denied instanceof CsrfException) {
            csrfDenied(request);
            return;
        }
        UUID id = requestId(request);
        var context = (SessionContext) request.getAttribute(SESSION_CONTEXT);
        if (context != null && context.temporary()) {
            request.setAttribute(RESULT, StaffResult.error(403, "PASSWORD_CHANGE_REQUIRED", id));
            return;
        }
        request.setAttribute(RESULT, StaffResult.error(403, "ACCESS_DENIED", id));
    }

    void csrfDenied(HttpServletRequest request) {
        UUID id = requestId(request);
        var authRoute = (AuthRoute) request.getAttribute(AUTH_ROUTE);
        boolean renewsRoute = authRoute == null;
        boolean ended = renewsRoute
                && StaffCsrfTokenRepository.cookie(request) != null
                && request.getAttribute(StaffCsrfTokenRepository.COOKIE) == null;
        request.setAttribute(RESULT, ended ? StaffResult.error(401, "AUTHENTICATION_REQUIRED", id)
                : StaffResult.error(403, "CSRF_INVALID", id));
    }

    @SuppressWarnings("unchecked")
    void dispatch(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (!request.getRequestURI().startsWith(PREFIX + "/")) {
            chain.doFilter(request, response);
            return;
        }
        var authRoute = (AuthRoute) request.getAttribute(AUTH_ROUTE);
        if (authRoute == null) {
            chain.doFilter(request, response);
            return;
        }
        UUID id = requestId(request);
        var context = (SessionContext) request.getAttribute(SESSION_CONTEXT);
        StaffResult result = null;
        switch (authRoute) {
            case CSRF -> {
                var token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
                String value = token.getToken();
                String cookie = (String) request.getAttribute(StaffCsrfTokenRepository.COOKIE);
                result = new StaffResult(200, Map.of("token", value, "headerName", token.getHeaderName()), cookie, null);
            }
            case LOGIN -> {
                var input = (Map<String, String>) request.getAttribute(INPUT);
                request.setAttribute(LOGIN, login.prepare(StaffCsrfTokenRepository.cookie(request),
                        input.get("staffId"), input.get("password"), id));
                return;
            }
            case LOGOUT -> {
                login.logout(context.session(), context.actor(), id);
                result = new StaffResult(204, null, "", null);
            }
            case SESSION -> {
                if (context.actor() == null) {
                    result = StaffResult.error(401, "AUTHENTICATION_REQUIRED", id);
                } else {
                    result = new StaffResult(200, context.temporary()
                            ? new StaffAuthorization.TemporarySession(context.actor().staffId(), true)
                            : authorization.permanentSession(context.actor().accountId(), context.actor().staffId()),
                            null, null);
                }
            }
            case OPENAPI -> throw new IllegalStateException("OpenAPI route handled before security dispatch");
        }
        request.setAttribute(RESULT, result);
    }

    private static StaffResult toLoginResult(StaffLogin.Outcome outcome, UUID requestId) {
        return switch (outcome) {
            case StaffLogin.Outcome.PermanentSignedIn signedIn ->
                    new StaffResult(200, signedIn.session(), signedIn.cookie(), null);
            case StaffLogin.Outcome.TemporarySignedIn signedIn ->
                    new StaffResult(200, signedIn.session(), signedIn.cookie(), null);
            case StaffLogin.Outcome.Rejected rejected -> {
                var error = StaffResult.error(rejected.status(), rejected.code(), requestId);
                yield new StaffResult(error.status(), error.body(), null, rejected.retryAfter());
            }
        };
    }

    private static boolean renewsMvcActivity(HttpServletRequest request, int status) {
        if (!StaffSessions.renewsActivity(status)) {
            return false;
        }
        Object handler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
        if (!(handler instanceof HandlerMethod method)) {
            return false;
        }
        var activity = method.getMethodAnnotation(SessionActivity.class);
        return activity != null && activity.value() == SessionActivity.Kind.RENEWS;
    }

    private static boolean isPasswordChangeRequired(StaffResult result) {
        return result.body() instanceof ApiError error && "PASSWORD_CHANGE_REQUIRED".equals(error.code());
    }

    private static String routeTemplate(HttpServletRequest request, AuthRoute authRoute) {
        if (authRoute != null) {
            return PREFIX + authRoute.path;
        }
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern instanceof String value ? value : null;
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(REQUEST_ID);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }

    private void write(HttpServletResponse response, StaffResult result) throws IOException {
        response.setStatus(result.status());
        if (result.cookie() != null) {
            response.addHeader("Set-Cookie", "STAFF_SESSION=" + result.cookie()
                    + "; Path=/; Secure; HttpOnly; SameSite=Lax" + (result.cookie().isEmpty() ? "; Max-Age=0" : ""));
        }
        if (result.retry() != null) {
            response.setHeader("Retry-After", result.retry().toString());
        }
        if (result.body() instanceof FilePayload file) {
            file.headers().forEach(response::setHeader);
            response.getOutputStream().write(file.bytes());
        } else if (result.body() != null) {
            response.setContentType("application/json");
            mapper.writeValue(response.getOutputStream(), result.body());
        }
    }

    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        private final byte[] body;

        CachedBodyRequest(HttpServletRequest request, byte[] body) {
            super(request);
            this.body = body;
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
        }

        @Override
        public ServletInputStream getInputStream() {
            var input = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return input.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                    // Buffered synchronous input.
                }

                @Override
                public int read() {
                    return input.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return input.read(b, off, len);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
