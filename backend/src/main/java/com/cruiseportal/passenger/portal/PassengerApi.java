package com.cruiseportal.passenger.portal;

import com.cruiseportal.ApiError;
import com.cruiseportal.DeferredResponse;
import com.cruiseportal.PortalOpenApi;
import com.cruiseportal.RequestFailureLog;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.passenger.login.PassengerLogin;
import com.cruiseportal.passenger.profile.PassengerAccessService;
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
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseCookie;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.session.Session;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

class PassengerApi extends OncePerRequestFilter {
    static final String PREFIX = "/api/v1/passenger";
    static final String AUTHORITY = "PORTAL_PASSENGER";
    private static final String COOKIE = "PASSENGER_SESSION";
    private static final String REQUEST_STATE = PassengerApi.class.getName() + ".state";
    private static final String CSRF_HEADER = "X-CSRF-TOKEN";
    private static final int BODY_LIMIT = 8192;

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

        static AuthRoute match(HttpServletRequest request) {
            String uri = request.getRequestURI();
            if (!uri.startsWith(PREFIX + "/")) {
                return null;
            }
            String sub = uri.substring(PREFIX.length());
            for (AuthRoute route : values()) {
                if (route.method.equals(request.getMethod()) && route.path.equals(sub)) {
                    return route;
                }
            }
            return null;
        }
    }

    private record Name(String givenName) {}
    private record Input(String reference, String pin) {}
    private record Result(int status, Object body, String cookie, Long retryAfter) {
        Result(int status, Object body, String cookie) {
            this(status, body, cookie, null);
        }
    }

    private static class RequestState {
        final UUID id;
        final AuthRoute route;
        final Input input;
        Session session;
        PassengerAccessService.SignedIn passenger;
        String newCsrfCookie;
        PassengerLogin.PendingLogin pendingLogin;
        Result result;

        RequestState(UUID id, AuthRoute route, Input input) {
            this.id = id;
            this.route = route;
            this.input = input;
        }
    }

    private final PassengerLogin login;
    private final PassengerAccessService access;
    private final PassengerSessions sessions;
    private final ObjectMapper mapper;
    private final ObjectProvider<PortalOpenApi> openApi;
    private final boolean openApiEnabled;
    private final TransactionTemplate transactions;

    PassengerApi(PassengerLogin login, PassengerAccessService access, PassengerSessions sessions, ObjectMapper mapper,
            PlatformTransactionManager manager, ObjectProvider<PortalOpenApi> openApi, boolean openApiEnabled) {
        this.login = login;
        this.access = access;
        this.sessions = sessions;
        this.mapper = mapper;
        this.openApi = openApi;
        this.openApiEnabled = openApiEnabled;
        this.transactions = new TransactionTemplate(manager);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws IOException {
        UUID id = UUID.randomUUID();
        request.setAttribute(ApiError.REQUEST_ID_ATTRIBUTE, id);
        response.setHeader("X-Request-ID", id.toString());
        response.setHeader("Cache-Control", "no-store");
        if (!request.isSecure()) {
            write(response, error(403, "ACCESS_DENIED", "You do not have access to this operation.", id));
            return;
        }
        Result result;
        DeferredResponse deferred = null;
        AuthRoute route = null;
        HttpServletRequest dispatched = request;
        try {
            route = AuthRoute.match(request);
            if (route == AuthRoute.OPENAPI) {
                PortalOpenApi spec = openApiEnabled ? openApi.getIfAvailable() : null;
                if (spec == null) {
                    write(response, error(404, "NOT_FOUND", "The requested resource does not exist.", id));
                    return;
                }
                // The description holds no passenger data. It reads no session and does not restart the inactivity timer.
                response.setStatus(200);
                response.setContentType("application/json");
                response.getOutputStream().write(spec.passenger(request));
                return;
            }
            Input input = null;
            if (route == AuthRoute.LOGIN || route == AuthRoute.LOGOUT) {
                byte[] body = request.getInputStream().readNBytes(BODY_LIMIT + 1);
                if (body.length > BODY_LIMIT) {
                    write(response, error(413, "REQUEST_TOO_LARGE", "The request is too large.", id));
                    return;
                }
                if (route == AuthRoute.LOGIN) {
                    var json = mapper.readTree(body);
                    if (json == null || !json.isObject() || json.size() != 2 || !json.path("bookingReference").isString()
                            || !json.path("pin").isString()) {
                        throw new IllegalArgumentException("Invalid login input");
                    }
                    input = new Input(json.path("bookingReference").asString(), json.path("pin").asString());
                } else if (body.length != 0) {
                    throw new IllegalArgumentException("Logout requires an empty body");
                }
            } else if (route == null && ("POST".equals(request.getMethod()) || "PUT".equals(request.getMethod()))) {
                if (request.getContentLengthLong() > BODY_LIMIT) {
                    write(response, error(413, "REQUEST_TOO_LARGE", "The request is too large.", id));
                    return;
                }
                byte[] body = request.getInputStream().readNBytes(BODY_LIMIT + 1);
                if (body.length > BODY_LIMIT) {
                    write(response, error(413, "REQUEST_TOO_LARGE", "The request is too large.", id));
                    return;
                }
                dispatched = new CachedBodyRequest(request, body);
            }
            var state = new RequestState(id, route, input);
            dispatched.setAttribute(REQUEST_STATE, state);
            var buffered = new DeferredResponse(response);
            deferred = buffered;
            HttpServletRequest activeRequest = dispatched;
            result = transactions.execute(status -> transact(activeRequest, buffered, chain, state));
            if (state.pendingLogin != null) {
                result = toLoginResult(state.pendingLogin.finish(), id);
            }
        } catch (IllegalArgumentException | JacksonException invalid) {
            result = error(400, "INVALID_REQUEST", "Some details aren't valid. Check the highlighted fields.", id);
        } catch (Exception unavailable) {
            // Credential bodies, cookies and SQL parameter values must stay out of logs.
            RequestFailureLog.unavailable(id, routeTemplate(dispatched, route), unavailable);
            result = error(503, "SERVICE_UNAVAILABLE", "The service is unavailable. Try again later.", id);
        } finally {
            request.removeAttribute(REQUEST_STATE);
            request.removeAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
            SecurityContextHolder.clearContext();
        }
        if (result != null) {
            write(response, result);
        } else {
            deferred.writeTo(response);
        }
    }

    private Result transact(HttpServletRequest request, DeferredResponse response, FilterChain chain, RequestState state) {
        state.session = sessions.lock(cookie(request));
        UUID passengerId = PassengerSessions.passengerId(state.session);
        if (passengerId != null) {
            state.passenger = access.eligiblePassenger(passengerId).orElse(null);
            if (state.passenger == null) {
                sessions.end(state.session);
                return authenticationRequired(state.id, "");
            }
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    new PassengerAccessService.Actor(passengerId, state.passenger.voyageId()), null,
                    List.of(new SimpleGrantedAuthority(AUTHORITY))));
        }
        try {
            chain.doFilter(request, response);
        } catch (IOException | ServletException failure) {
            throw new IllegalStateException("Passenger request failed", failure);
        }
        if (state.result != null) {
            return state.result;
        }
        if (state.pendingLogin != null) {
            return null;
        }
        if (state.passenger != null && renewsActivity(request, response.getStatus())) {
            sessions.renew(state.session);
        }
        return null;
    }

    void dispatch(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var state = state(request);
        if (state.route == null) {
            chain.doFilter(request, response);
            return;
        }
        if (state.route == AuthRoute.LOGIN) {
            if (state.passenger != null) {
                state.result = error(409, "ALREADY_AUTHENTICATED", "You are already signed in.", state.id);
            } else {
                state.pendingLogin = login.prepare(state.session, state.input.reference(), state.input.pin(), state.id);
            }
            return;
        }
        state.result = switch (state.route) {
            case CSRF -> {
                var token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
                String value = token.getToken();
                yield new Result(200, Map.of("token", value, "headerName", token.getHeaderName()), state.newCsrfCookie);
            }
            case SESSION -> state.passenger == null ? authenticationRequired(state.id, null)
                    : new Result(200, new Name(state.passenger.summary().givenName()), null);
            case LOGOUT -> {
                login.logout(state.session, state.passenger, state.id);
                yield new Result(204, null, "");
            }
            case LOGIN, OPENAPI -> throw new IllegalStateException("Route handled before security dispatch");
        };
    }

    private static Result toLoginResult(PassengerLogin.Outcome outcome, UUID requestId) {
        return switch (outcome) {
            case PassengerLogin.Outcome.Authenticated authenticated ->
                    new Result(200, new Name(authenticated.passenger().summary().givenName()), authenticated.cookie());
            case PassengerLogin.Outcome.Rejected rejected ->
                    new Result(rejected.status(), ApiError.of(rejected.code(), rejected.message(), requestId),
                            null, rejected.retryAfter());
        };
    }

    void authenticationRequired(HttpServletRequest request) {
        var state = state(request);
        state.result = authenticationRequired(state.id, null);
    }

    void accessDenied(HttpServletRequest request, AccessDeniedException denied) {
        var state = state(request);
        if (denied instanceof CsrfException) {
            state.result = error(403, "CSRF_INVALID", "Refresh this page and try again.", state.id);
            return;
        }
        state.result = error(403, "ACCESS_DENIED", "You do not have access to this operation.", state.id);
    }

    final CsrfTokenRepository csrf = new CsrfTokenRepository() {
        @Override
        public CsrfToken generateToken(HttpServletRequest request) {
            return new DefaultCsrfToken(CSRF_HEADER, "_csrf", PassengerSessions.token());
        }

        @Override
        public CsrfToken loadToken(HttpServletRequest request) {
            Session session = state(request).session;
            String token = session == null ? null : session.getAttribute("csrfToken");
            return token == null ? null : new DefaultCsrfToken(CSRF_HEADER, "_csrf", token);
        }

        @Override
        public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
            var state = state(request);
            if (state.route == AuthRoute.CSRF && token != null) {
                state.session = sessions.saveCsrf(state.session, token.getToken());
                state.newCsrfCookie = state.session.getId();
            }
        }
    };

    private static boolean renewsActivity(HttpServletRequest request, int status) {
        if (status == 401 || status == 413 || status == 429 || status == 503) {
            return false;
        }
        Object handler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
        if (!(handler instanceof HandlerMethod method)) {
            return false;
        }
        var activity = method.getMethodAnnotation(SessionActivity.class);
        return activity != null && activity.value() == SessionActivity.Kind.RENEWS;
    }

    private static String routeTemplate(HttpServletRequest request, AuthRoute route) {
        if (route != null) {
            return PREFIX + route.path;
        }
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern instanceof String value ? value : null;
    }

    private static RequestState state(HttpServletRequest request) {
        return (RequestState) request.getAttribute(REQUEST_STATE);
    }

    private static String cookie(HttpServletRequest request) {
        if (request.getCookies() != null) {
            for (var cookie : request.getCookies()) {
                if (COOKIE.equals(cookie.getName())) {
                    return cookie.getValue();
                }
            }
        }
        return null;
    }

    private static Result error(int status, String code, String message, UUID id) {
        return new Result(status, ApiError.of(code, message, id), null);
    }

    private static Result authenticationRequired(UUID id, String cookie) {
        var error = error(401, "AUTHENTICATION_REQUIRED", "Sign in to continue.", id);
        return new Result(error.status(), error.body(), cookie);
    }

    private void write(HttpServletResponse response, Result result) throws IOException {
        response.setStatus(result.status());
        if (result.cookie() != null) {
            var cookie = ResponseCookie.from(COOKIE, result.cookie()).path("/").secure(true).httpOnly(true).sameSite("Lax");
            if (result.cookie().isEmpty()) {
                cookie.maxAge(Duration.ZERO);
            }
            response.addHeader("Set-Cookie", cookie.build().toString());
        }
        if (result.retryAfter() != null) {
            response.setHeader("Retry-After", result.retryAfter().toString());
        }
        if (result.body() != null) {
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
