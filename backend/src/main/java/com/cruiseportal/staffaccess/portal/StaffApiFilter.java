package com.cruiseportal.staffaccess.portal;

import com.cruiseportal.ApiError;
import com.cruiseportal.DeferredResponse;
import com.cruiseportal.LoginCapacity;
import com.cruiseportal.RequestFailureLog;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.api.StaffRouteHandler;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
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
    private static final String ROUTE = StaffApiFilter.class.getName() + ".route";
    private static final String SESSION_CONTEXT = StaffApiFilter.class.getName() + ".sessionContext";
    private static final Pattern BULK_ASSIGNMENTS = Pattern.compile("^/accounts/STAFF-[0-9]{6,19}/assignments$");
    private static final Pattern DINING_BATCH = Pattern.compile(
            "^/dining/restaurants/[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}/sessions/batch(?:-preview)?$");
    private static final int DEFAULT_BODY_LIMIT = 8192;
    private static final int BULK_ASSIGNMENT_BODY_LIMIT = 32768;
    private static final int DINING_BATCH_BODY_LIMIT = 65536;

    private record SessionContext(Session session, StaffActor actor, boolean temporary) {}

    private final StaffSessions sessions;
    private final StaffAuthorization authorization;
    private final StaffLogin login;
    private final LoginCapacity loginSlots;
    private final ObjectMapper mapper;
    private final List<StaffRouteHandler> handlers;

    StaffApiFilter(StaffSessions sessions, StaffAuthorization authorization, StaffLogin login,
            ObjectMapper mapper, List<StaffRouteHandler> handlers, LoginCapacity loginSlots) {
        this.sessions = sessions;
        this.authorization = authorization;
        this.login = login;
        this.loginSlots = loginSlots;
        this.mapper = mapper;
        this.handlers = List.copyOf(handlers);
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
        boolean admitted = false;
        StaffApiRoutes.Route route = null;
        HttpServletRequest dispatched = request;
        try {
            if (!request.isSecure()) {
                result = StaffResult.error(403, "ACCESS_DENIED", id);
            } else {
                String path = request.getRequestURI().substring(PREFIX.length());
                route = StaffApiRoutes.find(request.getMethod(), path);
                if (route != null && route.path().equals("/openapi")) {
                    write(response, new StaffResult(200, StaffApiRoutes.openApi(), null, null));
                    return;
                }
                request.setAttribute(ROUTE, route);
                Map<String, String> input = new HashMap<>();
                boolean upload = route != null && StaffApiRoutes.isFileUpload(route);
                if (route != null && !upload && (request.getMethod().equals("POST") || request.getMethod().equals("PUT"))) {
                    int limit = StaffApiRoutes.isMenuRoute(route) ? 1048576
                            : StaffApiRoutes.isDiningBatch(route) ? 65536 : DEFAULT_BODY_LIMIT;
                    byte[] body = request.getInputStream().readNBytes(limit + 1);
                    if (body.length > limit) {
                        write(response, StaffResult.error(413, "REQUEST_TOO_LARGE", id));
                        return;
                    }
                    if (body.length > 0) {
                        var tree = mapper.readTree(body);
                        if (!tree.isObject()) {
                            throw new IllegalArgumentException("Invalid request");
                        }
                        input.put("_body", mapper.writeValueAsString(tree));
                        for (String key : List.of("staffId", "password")) {
                            if (tree.has(key)) {
                                if (!tree.get(key).isString()) {
                                    throw new IllegalArgumentException("Invalid request");
                                }
                                input.put(key, tree.get(key).asString());
                            }
                        }
                    }
                } else if (route != null && !upload) {
                    for (String key : List.of("before", "limit", "voyageId")) {
                        if (request.getParameter(key) != null) {
                            input.put(key, request.getParameter(key));
                        }
                    }
                } else if (route == null && (request.getMethod().equals("POST") || request.getMethod().equals("PUT"))) {
                    int limit = BULK_ASSIGNMENTS.matcher(path).matches()
                            ? BULK_ASSIGNMENT_BODY_LIMIT
                            : DINING_BATCH.matcher(path).matches() ? DINING_BATCH_BODY_LIMIT : DEFAULT_BODY_LIMIT;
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
                if (path.equals("/auth/login")) {
                    admitted = loginSlots.tryAcquire();
                    if (!admitted) {
                        write(response, StaffResult.error(503, "SERVICE_UNAVAILABLE", id));
                        return;
                    }
                }
                var buffered = new DeferredResponse(response);
                deferred = buffered;
                HttpServletRequest activeRequest = dispatched;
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
                    if (activeRequest.getAttribute(LOGIN) != null) {
                        return null;
                    }
                    if (context.actor() != null && renewsMvcActivity(activeRequest, buffered.getStatus())
                            && sessions.exists(context.session())) {
                        sessions.renewActivity(context.session());
                    }
                    return null;
                });
                if (upload && result != null && result.status() == 204) {
                    result = completeUpload(request, path, route, id);
                } else if (result != null && result.body() instanceof StaffRouteHandler.DeferredFileBody pendingFile) {
                    result = completeDownload(request, path, route, pendingFile, id);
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
            RequestFailureLog.unavailable(id, routeTemplate(dispatched, route), unavailable);
            result = StaffResult.error(503, "SERVICE_UNAVAILABLE", id);
        } finally {
            if (admitted) {
                loginSlots.release();
            }
            request.removeAttribute(SESSION_CONTEXT);
            request.removeAttribute(StaffCsrfTokenRepository.SESSION_LOADED);
            request.removeAttribute(StaffCsrfTokenRepository.SESSION);
            request.removeAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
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

    private StaffResult completeUpload(HttpServletRequest request, String path, StaffApiRoutes.Route route, UUID id)
            throws IOException {
        byte[] multipart = request.getInputStream().readNBytes(StaffMultipart.BODY_LIMIT + 1);
        if (multipart.length > StaffMultipart.BODY_LIMIT) {
            return StaffResult.error(413, "FILE_TOO_LARGE", id);
        }
        var fields = StaffMultipart.parse(request.getContentType(), multipart);
        var input = new HashMap<String, String>();
        input.put("_file", fields.get("file"));
        input.put("_filename", fields.get("filename"));
        input.put("_body", mapper.writeValueAsString(Map.of("mutationId", fields.get("mutationId"))));
        var handler = handler(path);
        // Stage bytes to object storage outside the shared staff advisory lock and request transaction (F-06 §4, ARC-10).
        String stagedKey = handler.stageUpload(path, input);
        if (stagedKey != null) {
            input.put("_stagedKey", stagedKey);
        }
        String cookie = StaffCsrfTokenRepository.cookie(request);
        String csrfHeader = request.getHeader("X-CSRF-TOKEN");
        return sessions.inGlobalLock(() -> {
            var context = authenticate(cookie);
            if (context.session() == null) {
                return StaffResult.error(401, "AUTHENTICATION_REQUIRED", id);
            }
            String token = context.session().getAttribute("csrfToken");
            // Compare in constant time, as the framework CSRF filter does (ARC-12.1).
            if (token == null || csrfHeader == null || !MessageDigest.isEqual(
                    token.getBytes(StandardCharsets.UTF_8), csrfHeader.getBytes(StandardCharsets.UTF_8))) {
                return StaffResult.error(403, "CSRF_INVALID", id);
            }
            installAuthentication(context);
            return executeLegacy(route, path, context, input, id, () -> {
                var written = handler.handle("POST", path, input, id);
                return new StaffResult(written.status(), written.body(), null, null);
            }, false);
        });
    }

    private StaffResult completeDownload(HttpServletRequest request, String path, StaffApiRoutes.Route route,
            StaffRouteHandler.DeferredFileBody pendingFile, UUID id) {
        // Fetch object bytes outside the shared staff advisory lock and request transaction (F-06 §4, ARC-10).
        byte[] bytes = pendingFile.fetch().get();
        String cookie = StaffCsrfTokenRepository.cookie(request);
        var handler = handler(path);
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
            StaffResult checked;
            try {
                var res = handler.handle("GET", path, Map.of(), id);
                checked = new StaffResult(res.status(), res.body(), null, null);
            } catch (AccessDeniedException denied) {
                checked = StaffResult.error(403, "ACCESS_DENIED", id);
            }
            if (checked.status() != 200) {
                if (route.activity() == StaffApiRoutes.Activity.RENEWS && StaffSessions.renewsActivity(checked.status())
                        && sessions.exists(context.session())) {
                    sessions.renewActivity(context.session());
                }
                return checked;
            }
            Map<String, String> headers = checked.body() instanceof StaffRouteHandler.DeferredFileBody refreshed
                    ? refreshed.headers()
                    : pendingFile.headers();
            if (route.activity() == StaffApiRoutes.Activity.RENEWS && sessions.exists(context.session())) {
                sessions.renewActivity(context.session());
            }
            return new StaffResult(200, new StaffRouteHandler.FileBody(bytes, headers), null, null);
        });
    }

    private StaffRouteHandler handler(String path) {
        return handlers.stream().filter(candidate -> path.startsWith(candidate.prefix() + "/")).findFirst().orElse(null);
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
        var route = (StaffApiRoutes.Route) request.getAttribute(ROUTE);
        boolean renewsRoute = route == null || route.activity() == StaffApiRoutes.Activity.RENEWS;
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
        var route = (StaffApiRoutes.Route) request.getAttribute(ROUTE);
        if (route == null) {
            chain.doFilter(request, response);
            return;
        }
        UUID id = requestId(request);
        String path = request.getRequestURI().substring(PREFIX.length());
        StaffResult result;
        if (request.getMethod().equals("GET") && path.equals("/auth/csrf")) {
            var token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
            String value = token.getToken();
            String cookie = (String) request.getAttribute(StaffCsrfTokenRepository.COOKIE);
            result = new StaffResult(200, Map.of("token", value, "headerName", token.getHeaderName()), cookie, null);
        } else if (request.getMethod().equals("POST") && path.equals("/auth/login")) {
            var input = (Map<String, String>) request.getAttribute(INPUT);
            request.setAttribute(LOGIN, login.prepare(StaffCsrfTokenRepository.cookie(request),
                    input.get("staffId"), input.get("password"), id));
            return;
        } else {
            var handler = handler(path);
            boolean upload = StaffApiRoutes.isFileUpload(route);
            var input = (Map<String, String>) request.getAttribute(INPUT);
            Supplier<StaffResult> moduleRoute = null;
            if (handler != null) {
                moduleRoute = () -> {
                    var res = upload ? handler.authorizeUpload(path, id) : handler.handle(request.getMethod(), path, input, id);
                    return new StaffResult(res.status(), res.body(), null, null);
                };
            }
            var context = (SessionContext) request.getAttribute(SESSION_CONTEXT);
            result = executeLegacy(route, path, context, input, id, moduleRoute, upload);
        }
        request.setAttribute(RESULT, result);
    }

    private StaffResult executeLegacy(StaffApiRoutes.Route route, String path, SessionContext context,
            Map<String, String> input, UUID requestId, Supplier<StaffResult> moduleRoute, boolean preparingUpload) {
        var session = context.session();
        var actor = context.actor();
        var result = handleLegacy(route.method(), path, session, actor, context.temporary(), requestId, moduleRoute);
        boolean deferRenewal = (preparingUpload && result.status() == 204)
                || result.body() instanceof StaffRouteHandler.DeferredFileBody;
        if (actor != null && route.activity() == StaffApiRoutes.Activity.RENEWS
                && StaffSessions.renewsActivity(result.status())
                && !deferRenewal
                && sessions.exists(session)) {
            sessions.renewActivity(session);
        }
        return result;
    }

    private StaffResult handleLegacy(String method, String path, Session session, StaffActor actor, boolean temporary,
            UUID requestId, Supplier<StaffResult> moduleRoute) {
        if (method.equals("POST") && path.equals("/auth/logout")) {
            login.logout(session, actor, requestId);
            return new StaffResult(204, null, "", null);
        }
        if (actor == null) {
            return StaffResult.error(401, "AUTHENTICATION_REQUIRED", requestId);
        }
        if (method.equals("GET") && path.equals("/auth/session")) {
            return new StaffResult(200, temporary ? new StaffAuthorization.TemporarySession(actor.staffId(), true)
                    : authorization.permanentSession(actor.accountId(), actor.staffId()), null, null);
        }
        if (temporary) {
            return StaffResult.error(403, "PASSWORD_CHANGE_REQUIRED", requestId);
        }
        if (moduleRoute != null) {
            try {
                return moduleRoute.get();
            } catch (AccessDeniedException denied) {
                return StaffResult.error(403, "ACCESS_DENIED", requestId);
            }
        }
        return StaffResult.error(400, "INVALID_REQUEST", requestId);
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

    private static String routeTemplate(HttpServletRequest request, StaffApiRoutes.Route route) {
        if (route != null) {
            return PREFIX + route.path();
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
        if (result.body() instanceof StaffRouteHandler.FileBody file) {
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
