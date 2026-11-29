package com.cruiseportal.passenger.portal;

import com.cruiseportal.ApiError;
import com.cruiseportal.DeferredResponse;
import com.cruiseportal.LoginCapacity;
import com.cruiseportal.RequestFailureLog;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.passenger.api.PassengerRouteHandler;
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
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

    /** Route catalog shared by portal authentication routes and the OpenAPI description until ARC-16. */
    enum Route {
        CSRF("GET", "/auth/csrf", "Get a session-backed CSRF token", "200", false),
        LOGIN("POST", "/auth/login", "Sign in with a booking reference and PIN", "200", false),
        SESSION("GET", "/auth/session", "Get the given name of the signed-in passenger", "200", false),
        LOGOUT("POST", "/auth/logout", "End the current passenger session", "204", false),
        VOYAGE("GET", "/me/voyage", "Read the voyage summary of the signed-in passenger", "200", true),
        ITINERARY("GET", "/me/itinerary", "Read the passenger itinerary for all voyage dates", "200", true),
        MANAGED_RESERVATIONS("GET", "/me/managed-reservations", "Read active dining reservations managed by the passenger", "200", true),
        DINING_SESSIONS("GET", "/dining/sessions", "Read dining sessions in the passenger reservation window", "200", true),
        DINING_MENU("GET", "/dining/sessions/{sessionId}/menu", "Read the session menu in the passenger window", "200", true),
        DINING_FILE("GET", "/dining/menu-files/{fileId}", "Read an authorized private menu file", "200", true),
        DINING_GROUP("GET", "/dining/group", "Read eligible members of the passenger booking group", "200", true),
        DINING_RESERVE("POST", "/dining/reservations", "Create a dining reservation for booking group members", "201", true),
        DINING_RESERVATION("GET", "/dining/reservations/{reservationId}", "Read a dining reservation", "200", true),
        DINING_TRANSFER("POST", "/dining/reservations/{reservationId}/transfer", "Transfer dining reservation management", "200", true),
        DINING_ADD("POST", "/dining/reservations/{reservationId}/attendees", "Add dining reservation attendees", "200", true),
        DINING_REMOVE("POST", "/dining/reservations/{reservationId}/attendees/{passengerId}/remove", "Remove an attendee or leave", "200", true),
        DINING_CANCEL("POST", "/dining/reservations/{reservationId}/cancel", "Cancel a dining reservation", "200", true),
        OPENAPI("GET", "/openapi", "Read the passenger API description", "200", false);

        final String method;
        final String path;
        final String summary;
        final String success;
        final boolean mvc;

        Route(String method, String path, String summary, String success, boolean mvc) {
            this.method = method;
            this.path = path;
            this.summary = summary;
            this.success = success;
            this.mvc = mvc;
        }

        static Route findLegacy(HttpServletRequest request) {
            for (Route route : values()) {
                if (route.mvc) {
                    continue;
                }
                boolean matches = request.getRequestURI().matches(PREFIX + route.path.replace("{reservationId}", "[^/]+")
                        .replace("{passengerId}", "[^/]+").replace("{sessionId}", "[^/]+").replace("{fileId}", "[^/]+"));
                if (route.method.equals(request.getMethod()) && matches) {
                    return route;
                }
            }
            return null;
        }

        static List<Route> legacyRoutes() {
            return Arrays.stream(values()).filter(route -> !route.mvc).toList();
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
        final Route route;
        final Input input;
        Session session;
        PassengerAccessService.SignedIn passenger;
        String newCsrfCookie;
        Result result;

        RequestState(UUID id, Route route, Input input) {
            this.id = id;
            this.route = route;
            this.input = input;
        }
    }

    private final PassengerLogin login;
    private final PassengerAccessService access;
    private final PassengerSessions sessions;
    private final LoginCapacity loginSlots;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;

    PassengerApi(PassengerLogin login, PassengerAccessService access, PassengerSessions sessions, ObjectMapper mapper,
            PlatformTransactionManager manager, List<PassengerRouteHandler> handlers, LoginCapacity loginSlots) {
        this.login = login;
        this.access = access;
        this.sessions = sessions;
        this.loginSlots = loginSlots;
        this.mapper = mapper;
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
        boolean admitted = false;
        Route route = null;
        HttpServletRequest dispatched = request;
        try {
            route = Route.findLegacy(request);
            if (route == Route.OPENAPI) {
                // The description holds no passenger data. It reads no session and does not restart the inactivity timer.
                write(response, new Result(200, PassengerApiDescription.openApi(), null));
                return;
            }
            Input input = null;
            if (route != null && "POST".equals(route.method)) {
                byte[] body = request.getInputStream().readNBytes(BODY_LIMIT + 1);
                if (body.length > BODY_LIMIT) {
                    write(response, error(413, "REQUEST_TOO_LARGE", "The request is too large.", id));
                    return;
                }
                if (route == Route.LOGIN) {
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
            if (route == Route.LOGIN) {
                admitted = loginSlots.tryAcquire();
                if (!admitted) {
                    write(response, error(503, "SERVICE_UNAVAILABLE", "The service is unavailable. Try again later.", id));
                    return;
                }
            }
            var buffered = new DeferredResponse(response);
            deferred = buffered;
            HttpServletRequest activeRequest = dispatched;
            result = transactions.execute(status -> transact(activeRequest, buffered, chain, state));
        } catch (IllegalArgumentException | JacksonException invalid) {
            result = error(400, "INVALID_REQUEST", "Some details aren't valid. Check the highlighted fields.", id);
        } catch (Exception unavailable) {
            // Credential bodies, cookies and SQL parameter values must stay out of logs.
            RequestFailureLog.unavailable(id, routeTemplate(dispatched, route), unavailable);
            result = error(503, "SERVICE_UNAVAILABLE", "The service is unavailable. Try again later.", id);
        } finally {
            if (admitted) {
                loginSlots.release();
            }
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
        state.result = switch (state.route) {
            case CSRF -> {
                var token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
                String value = token.getToken();
                yield new Result(200, Map.of("token", value, "headerName", token.getHeaderName()), state.newCsrfCookie);
            }
            case LOGIN -> signIn(state);
            case SESSION -> state.passenger == null ? authenticationRequired(state.id, null)
                    : new Result(200, new Name(state.passenger.summary().givenName()), null);
            case LOGOUT -> {
                login.logout(state.session, state.passenger, state.id);
                yield new Result(204, null, "");
            }
            case OPENAPI -> new Result(200, PassengerApiDescription.openApi(), null);
            case VOYAGE, ITINERARY, MANAGED_RESERVATIONS, DINING_MENU, DINING_FILE, DINING_SESSIONS, DINING_GROUP,
                    DINING_RESERVE, DINING_RESERVATION, DINING_TRANSFER, DINING_ADD, DINING_REMOVE, DINING_CANCEL ->
                    throw new IllegalStateException("MVC route reached legacy passenger dispatch");
        };
    }

    private Result signIn(RequestState state) {
        if (state.passenger != null) {
            return error(409, "ALREADY_AUTHENTICATED", "You are already signed in.", state.id);
        }
        var outcome = login.login(state.session, state.input.reference(), state.input.pin(), state.id);
        if (outcome.retryAfter() != null) {
            var error = error(429, "LOGIN_RESTRICTED", "Sign-in is temporarily restricted. Try again later.", state.id);
            return new Result(error.status(), error.body(), null, outcome.retryAfter());
        }
        if (outcome.passenger() == null) {
            return error(401, "INVALID_CREDENTIALS", "Sign-in failed. Check your booking reference and PIN.", state.id);
        }
        return new Result(200, new Name(outcome.passenger().summary().givenName()), state.session.getId());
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
            if (state.route == Route.CSRF && token != null) {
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

    private static String routeTemplate(HttpServletRequest request, Route route) {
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
