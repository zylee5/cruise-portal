package com.cruiseportal.passenger;

import com.cruiseportal.passenger.api.PassengerRouteHandler;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.DefaultCsrfToken;
import org.springframework.session.Session;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

class PassengerApi extends OncePerRequestFilter {
    static final String PREFIX = "/api/v1/passenger";
    private static final String COOKIE = "PASSENGER_SESSION";
    private static final String REQUEST_STATE = PassengerApi.class.getName() + ".state";
    private static final String CSRF_HEADER = "X-CSRF-TOKEN";
    private static final int BODY_LIMIT = 8192;

    /** Route catalog shared by dispatch and the generated OpenAPI description. */
    enum Route {
        CSRF("GET", "/auth/csrf", "Get a session-backed CSRF token", "200"),
        LOGIN("POST", "/auth/login", "Sign in with a booking reference and PIN", "200"),
        SESSION("GET", "/auth/session", "Get the given name of the signed-in passenger", "200"),
        LOGOUT("POST", "/auth/logout", "End the current passenger session", "204"),
        VOYAGE("GET", "/me/voyage", "Read the voyage summary of the signed-in passenger", "200"),
        ITINERARY("GET", "/me/itinerary", "Read the passenger itinerary for all voyage dates", "200"),
        MANAGED_RESERVATIONS("GET", "/me/managed-reservations", "Read active dining reservations managed by the passenger", "200"),
        DINING_SESSIONS("GET", "/dining/sessions", "Read dining sessions in the passenger reservation window", "200"),
        DINING_MENU("GET", "/dining/sessions/{sessionId}/menu", "Read the session menu in the passenger window", "200"),
        DINING_FILE("GET", "/dining/menu-files/{fileId}", "Read an authorized private menu file", "200"),
        DINING_GROUP("GET", "/dining/group", "Read eligible members of the passenger booking group", "200"),
        DINING_RESERVE("POST", "/dining/reservations", "Create a dining reservation for booking group members", "201"),
        DINING_RESERVATION("GET", "/dining/reservations/{reservationId}", "Read a dining reservation", "200"),
        DINING_TRANSFER("POST", "/dining/reservations/{reservationId}/transfer", "Transfer dining reservation management", "200"),
        DINING_ADD("POST", "/dining/reservations/{reservationId}/attendees", "Add dining reservation attendees", "200"),
        DINING_REMOVE("POST", "/dining/reservations/{reservationId}/attendees/{passengerId}/remove", "Remove an attendee or leave", "200"),
        DINING_CANCEL("POST", "/dining/reservations/{reservationId}/cancel", "Cancel a dining reservation", "200"),
        OPENAPI("GET", "/openapi", "Read the passenger API description", "200");

        final String method;
        final String path;
        final String summary;
        final String success;

        Route(String method, String path, String summary, String success) {
            this.method = method;
            this.path = path;
            this.summary = summary;
            this.success = success;
        }

        static Route find(HttpServletRequest request) {
            for (Route route : values()) {
                boolean matches = request.getRequestURI().matches(PREFIX + route.path.replace("{reservationId}", "[^/]+")
                        .replace("{passengerId}", "[^/]+").replace("{sessionId}", "[^/]+").replace("{fileId}", "[^/]+"));
                if (route.method.equals(request.getMethod()) && matches) {
                    return route;
                }
            }
            throw new IllegalArgumentException("Unknown passenger route");
        }
    }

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
        final String path;
        final String body;
        Session session;
        PassengerAuthentication.SignedIn passenger;
        String newCsrfCookie;
        Result result;

        RequestState(UUID id, Route route, Input input, String path, String body) {
            this.id = id;
            this.route = route;
            this.input = input;
            this.path = path;
            this.body = body;
        }
    }

    private final PassengerAuthentication authentication;
    private final PassengerSessions sessions;
    private final com.cruiseportal.LoginCapacity loginSlots;
    private final ObjectMapper mapper;
    private final TransactionTemplate transactions;
    private final List<PassengerRouteHandler> handlers;

    PassengerApi(PassengerAuthentication authentication, PassengerSessions sessions, ObjectMapper mapper,
            PlatformTransactionManager manager, List<PassengerRouteHandler> handlers, com.cruiseportal.LoginCapacity loginSlots) {
        this.authentication = authentication;
        this.sessions = sessions;
        this.loginSlots = loginSlots;
        this.mapper = mapper;
        this.transactions = new TransactionTemplate(manager);
        this.handlers = List.copyOf(handlers);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws IOException {
        UUID id = UUID.randomUUID();
        response.setHeader("X-Request-ID", id.toString());
        response.setHeader("Cache-Control", "no-store");
        if (!request.isSecure()) {
            write(response, error(403, "ACCESS_DENIED", "You do not have access to this operation.", id));
            return;
        }
        Result result;
        boolean admitted = false;
        Route route = null;
        try {
            route = Route.find(request);
            if (route == Route.OPENAPI) {
                // The description holds no passenger data. It reads no session and does not restart the inactivity timer.
                write(response, new Result(200, PassengerApiDescription.openApi(), null));
                return;
            }
            Input input = null;
            String moduleBody = "{}";
            if ("POST".equals(route.method)) {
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
                } else if (route == Route.DINING_RESERVE || route == Route.DINING_TRANSFER || route == Route.DINING_ADD
                        || route == Route.DINING_REMOVE || route == Route.DINING_CANCEL) {
                    moduleBody = new String(body, StandardCharsets.UTF_8);
                } else if (body.length != 0) {
                    throw new IllegalArgumentException("Logout requires an empty body");
                }
            }
            var state = new RequestState(id, route, input, request.getRequestURI().substring(PREFIX.length()), moduleBody);
            request.setAttribute(REQUEST_STATE, state);
            if (route == Route.LOGIN) {
                admitted = loginSlots.tryAcquire();
                if (!admitted) {
                    write(response, error(503, "SERVICE_UNAVAILABLE", "The service is unavailable. Try again later.", id));
                    return;
                }
            }
            result = transactions.execute(status -> transact(request, response, chain, state));
        } catch (IllegalArgumentException | JacksonException invalid) {
            result = error(400, "INVALID_REQUEST", "Some details aren't valid. Check the highlighted fields.", id);
        } catch (Exception unavailable) {
            // Credential bodies, cookies and SQL parameter values must stay out of logs.
            com.cruiseportal.RequestFailureLog.unavailable(id, route == null ? null : PREFIX + route.path, unavailable);
            result = error(503, "SERVICE_UNAVAILABLE", "The service is unavailable. Try again later.", id);
        } finally {
            if (admitted) {
                loginSlots.release();
            }
            request.removeAttribute(REQUEST_STATE);
            SecurityContextHolder.clearContext();
        }
        write(response, result);
    }

    private Result transact(HttpServletRequest request, HttpServletResponse response, FilterChain chain, RequestState state) {
        state.session = sessions.lock(cookie(request));
        UUID passengerId = PassengerSessions.passengerId(state.session);
        if (passengerId != null) {
            state.passenger = authentication.eligiblePassenger(passengerId).orElse(null);
            if (state.passenger == null) {
                sessions.end(state.session);
                return authenticationRequired(state.id, "");
            }
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    new PassengerAuthentication.Actor(passengerId, state.passenger.voyageId()), null, List.of()));
        }
        try {
            chain.doFilter(request, response);
        } catch (IOException | ServletException failure) {
            throw new IllegalStateException("Passenger request failed", failure);
        }
        return state.result;
    }

    void dispatch(HttpServletRequest request) {
        var state = state(request);
        state.result = switch (state.route) {
            case CSRF -> {
                var token = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
                String value = token.getToken();
                yield new Result(200, Map.of("token", value, "headerName", token.getHeaderName()), state.newCsrfCookie);
            }
            case LOGIN -> login(state);
            case SESSION -> state.passenger == null ? authenticationRequired(state.id, null)
                    : new Result(200, new PassengerAuthentication.Name(state.passenger.summary().givenName()), null);
            case LOGOUT -> {
                authentication.logout(state.session, state.passenger, state.id);
                yield new Result(204, null, "");
            }
            case VOYAGE -> {
                if (state.passenger == null) {
                    yield authenticationRequired(state.id, null);
                }
                sessions.renew(state.session);
                yield new Result(200, state.passenger.summary(), null);
            }
            case OPENAPI -> new Result(200, PassengerApiDescription.openApi(), null);
            case DINING_MENU, DINING_FILE, DINING_SESSIONS, DINING_GROUP, DINING_RESERVE, DINING_RESERVATION, DINING_TRANSFER,
                    DINING_ADD, DINING_REMOVE, DINING_CANCEL, ITINERARY, MANAGED_RESERVATIONS -> moduleRoute(state);
        };
    }

    private Result moduleRoute(RequestState state) {
        if (state.passenger == null) {
            return authenticationRequired(state.id, null);
        }
        var handler = handlers.stream().filter(candidate -> candidate.supports(state.path))
                .findFirst().orElseThrow(() -> new IllegalStateException("Passenger route handler is unavailable"));
        var result = handler.handle(state.route.method, state.path, state.body, state.id);
        sessions.renew(state.session);
        return new Result(result.status(), result.body(), null);
    }

    private Result login(RequestState state) {
        if (state.passenger != null) {
            return error(409, "ALREADY_AUTHENTICATED", "You are already signed in.", state.id);
        }
        var login = authentication.login(state.session, state.input.reference(), state.input.pin(), state.id);
        if (login.retryAfter() != null) {
            var error = error(429, "LOGIN_RESTRICTED", "Sign-in is temporarily restricted. Try again later.", state.id);
            return new Result(error.status(), error.body(), null, login.retryAfter());
        }
        if (login.passenger() == null) {
            return error(401, "INVALID_CREDENTIALS", "Sign-in failed. Check your booking reference and PIN.", state.id);
        }
        return new Result(200, new PassengerAuthentication.Name(login.passenger().summary().givenName()), state.session.getId());
    }

    void csrfDenied(HttpServletRequest request) {
        var state = state(request);
        state.result = error(403, "CSRF_INVALID", "Refresh this page and try again.", state.id);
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
        return new Result(status, Map.of("code", code, "message", message, "requestId", id), null);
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
        if (result.body() instanceof PassengerRouteHandler.FileBody file) {
            file.headers().forEach(response::setHeader);
            response.getOutputStream().write(file.bytes());
        } else if (result.body() != null) {
            response.setContentType("application/json");
            mapper.writeValue(response.getOutputStream(), result.body());
        }
    }
}
