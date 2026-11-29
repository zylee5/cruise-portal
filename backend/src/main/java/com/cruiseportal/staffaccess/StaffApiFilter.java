package com.cruiseportal.staffaccess;

import com.cruiseportal.ApiError;
import com.cruiseportal.DeferredResponse;
import com.cruiseportal.LoginCapacity;
import com.cruiseportal.RequestFailureLog;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.staffaccess.api.StaffRouteHandler;
import com.cruiseportal.staffaccess.api.StaffVenueDirectory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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
    private static final int DEFAULT_BODY_LIMIT = 8192;

    private final StaffAccessService service;
    private final LoginCapacity loginSlots;
    private final ObjectMapper mapper;
    private final Map<String, StaffVenueDirectory> directories;
    private final List<StaffRouteHandler> handlers;
    private final TransactionTemplate transaction;

    StaffApiFilter(StaffAccessService service, ObjectMapper mapper, PlatformTransactionManager manager,
            List<StaffVenueDirectory> directories, List<StaffRouteHandler> handlers, LoginCapacity loginSlots) {
        this.service = service;
        this.loginSlots = loginSlots;
        this.mapper = mapper;
        this.handlers = List.copyOf(handlers);
        this.directories = directories.stream().collect(Collectors.toUnmodifiableMap(StaffVenueDirectory::path, directory -> directory));
        this.transaction = new TransactionTemplate(manager);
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
        StaffAccessService.Result result;
        DeferredResponse deferred = null;
        boolean admitted = false;
        StaffApiRoutes.Route route = null;
        try {
            if (!request.isSecure()) {
                result = StaffAccessService.error(403, "ACCESS_DENIED", id);
            } else {
                String path = request.getRequestURI().substring(PREFIX.length());
                route = StaffApiRoutes.find(request.getMethod(), path);
                if (route != null && route.path().equals("/openapi")) {
                    write(response, new StaffAccessService.Result(200, StaffApiRoutes.openApi(), null, null));
                    return;
                }
                request.setAttribute(ROUTE, route);
                Map<String, String> input = new HashMap<>();
                boolean upload = route != null && StaffApiRoutes.isFileUpload(route);
                if (route != null && !upload && (request.getMethod().equals("POST") || request.getMethod().equals("PUT"))) {
                    // The batch and venue assignment routes can each accept up to 200 items.
                    int limit = StaffApiRoutes.isMenuRoute(route) ? 1048576 : StaffApiRoutes.isDiningBatch(route) ? 65536
                            : route.path().equals("/accounts/{staffId}/assignments") ? 32768 : DEFAULT_BODY_LIMIT;
                    byte[] body = request.getInputStream().readNBytes(limit + 1);
                    if (body.length > limit) {
                        write(response, StaffAccessService.error(413, "REQUEST_TOO_LARGE", id));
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
                } else if (route == null && (request.getMethod().equals("POST") || request.getMethod().equals("PUT"))
                        && request.getContentLengthLong() > DEFAULT_BODY_LIMIT) {
                    write(response, StaffAccessService.error(413, "REQUEST_TOO_LARGE", id));
                    return;
                }
                request.setAttribute(INPUT, input);
                if (path.equals("/auth/login")) {
                    admitted = loginSlots.tryAcquire();
                    if (!admitted) {
                        write(response, StaffAccessService.error(503, "SERVICE_UNAVAILABLE", id));
                        return;
                    }
                }
                var buffered = new DeferredResponse(response);
                deferred = buffered;
                // Keep the session lock from CSRF validation through the business operation.
                // Write the response only after the transaction commits.
                result = transaction.execute(status -> {
                    service.lock();
                    var context = service.authenticate(StaffCsrfTokenRepository.cookie(request));
                    request.setAttribute(SESSION_CONTEXT, context);
                    request.setAttribute(StaffCsrfTokenRepository.SESSION_LOADED, Boolean.TRUE);
                    request.setAttribute(StaffCsrfTokenRepository.SESSION, context.session());
                    if (context.session() != null) {
                        request.setAttribute(StaffCsrfTokenRepository.COOKIE, context.session().getId());
                    }
                    if (context.actor() != null) {
                        if (context.temporary()) {
                            SecurityContextHolder.getContext().setAuthentication(
                                    UsernamePasswordAuthenticationToken.authenticated(
                                            new StaffAccessService.TemporaryPrincipal(
                                                    context.actor().accountId(), context.actor().staffId()),
                                            null, List.of(new SimpleGrantedAuthority(AUTHORITY_TEMPORARY))));
                        } else {
                            SecurityContextHolder.getContext().setAuthentication(
                                    UsernamePasswordAuthenticationToken.authenticated(
                                            context.actor(), null, List.of(new SimpleGrantedAuthority(AUTHORITY_STAFF))));
                        }
                    }
                    try {
                        chain.doFilter(request, buffered);
                    } catch (ServletException | IOException failure) {
                        throw new IllegalStateException("Staff request failed", failure);
                    }
                    var handled = (StaffAccessService.Result) request.getAttribute(RESULT);
                    if (handled != null) {
                        if (context.temporary() && context.actor() != null && handled.status() == 403
                                && isPasswordChangeRequired(handled) && service.sessionExists(context.session())) {
                            service.renewActivity(context.session());
                        }
                        return handled;
                    }
                    if (request.getAttribute(LOGIN) != null) {
                        return null;
                    }
                    if (context.actor() != null && renewsMvcActivity(request, buffered.getStatus())
                            && service.sessionExists(context.session())) {
                        service.renewActivity(context.session());
                    }
                    return null;
                });
                if (upload && result != null && result.status() == 204) {
                    result = completeUpload(request, path, route, id);
                }
                if (request.getAttribute(LOGIN) instanceof StaffAccessService.PendingLogin login) {
                    result = login.finish();
                }
            }
        } catch (StaffMultipart.FileTooLarge tooLarge) {
            result = StaffAccessService.error(413, "FILE_TOO_LARGE", id);
        } catch (IllegalArgumentException | tools.jackson.core.JacksonException invalid) {
            result = StaffAccessService.error(400, "INVALID_REQUEST", id);
            String field = invalid.getMessage();
            boolean accountMutation = request.getRequestURI().startsWith("/api/v1/staff/accounts");
            boolean passwordChange = request.getRequestURI().equals("/api/v1/staff/auth/password");
            if ((accountMutation || passwordChange) && field != null) {
                if (List.of(StaffIdentityProtection.FIELDS).contains(field)) {
                    result = StaffAccessService.invalidRequest(id, "identity." + field);
                } else if (field.equals("password")) {
                    result = StaffAccessService.invalidRequest(id, passwordChange ? "newPassword" : "temporaryPassword");
                } else if (java.util.Set.of("temporaryPassword", "duplicateJustification", "mutationId", "confirmedStaffId",
                        "state", "reason", "q", "attention", "before", "limit").contains(field)) {
                    result = StaffAccessService.invalidRequest(id, field);
                }
            }
        } catch (AccessDeniedException denied) {
            result = StaffAccessService.error(403, "ACCESS_DENIED", id);
        } catch (Exception unavailable) {
            // Never log credential bodies, cookies, or SQL parameter values.
            RequestFailureLog.unavailable(id, routeTemplate(request, route), unavailable);
            result = StaffAccessService.error(503, "SERVICE_UNAVAILABLE", id);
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
        if (result != null) {
            write(response, result);
        } else {
            deferred.writeTo(response);
        }
    }

    private StaffAccessService.Result completeUpload(HttpServletRequest request, String path, StaffApiRoutes.Route route, UUID id)
            throws IOException {
        byte[] multipart = request.getInputStream().readNBytes(StaffMultipart.BODY_LIMIT + 1);
        if (multipart.length > StaffMultipart.BODY_LIMIT) {
            return StaffAccessService.error(413, "FILE_TOO_LARGE", id);
        }
        var fields = StaffMultipart.parse(request.getContentType(), multipart);
        Map<String, String> input = Map.of("_file", fields.get("file"), "_filename", fields.get("filename"),
                "_body", mapper.writeValueAsString(Map.of("mutationId", fields.get("mutationId"))));
        String cookie = StaffCsrfTokenRepository.cookie(request);
        return transaction.execute(status -> {
            service.lock();
            var session = service.session(cookie);
            if (session == null) {
                return StaffAccessService.error(401, "AUTHENTICATION_REQUIRED", id);
            }
            String token = session.getAttribute("csrfToken");
            if (token == null || !token.equals(request.getHeader("X-CSRF-TOKEN"))) {
                return StaffAccessService.error(403, "CSRF_INVALID", id);
            }
            var handler = handler(path);
            return service.execute(route, path, cookie, input, id, () -> {
                var written = handler.handle("POST", path, input, id);
                return new StaffAccessService.Result(written.status(), written.body(), null, null);
            });
        });
    }

    private StaffRouteHandler handler(String path) {
        return handlers.stream().filter(candidate -> path.startsWith(candidate.prefix() + "/")).findFirst().orElse(null);
    }

    void authenticationRequired(HttpServletRequest request) {
        UUID id = requestId(request);
        request.setAttribute(RESULT, StaffAccessService.error(401, "AUTHENTICATION_REQUIRED", id));
    }

    void accessDenied(HttpServletRequest request, AccessDeniedException denied) {
        if (denied instanceof CsrfException) {
            csrfDenied(request);
            return;
        }
        UUID id = requestId(request);
        var context = (StaffAccessService.SessionContext) request.getAttribute(SESSION_CONTEXT);
        if (context != null && context.temporary()) {
            request.setAttribute(RESULT, StaffAccessService.error(403, "PASSWORD_CHANGE_REQUIRED", id));
            return;
        }
        request.setAttribute(RESULT, StaffAccessService.error(403, "ACCESS_DENIED", id));
    }

    void csrfDenied(HttpServletRequest request) {
        UUID id = requestId(request);
        var route = (StaffApiRoutes.Route) request.getAttribute(ROUTE);
        boolean renewsRoute = route == null || route.activity() == StaffApiRoutes.Activity.RENEWS;
        boolean ended = renewsRoute
                && StaffCsrfTokenRepository.cookie(request) != null
                && request.getAttribute(StaffCsrfTokenRepository.COOKIE) == null;
        request.setAttribute(RESULT, ended ? StaffAccessService.error(401, "AUTHENTICATION_REQUIRED", id)
                : StaffAccessService.error(403, "CSRF_INVALID", id));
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
        StaffAccessService.Result result;
        if (request.getMethod().equals("GET") && path.equals("/auth/csrf")) {
            var token = (org.springframework.security.web.csrf.CsrfToken) request.getAttribute(
                    org.springframework.security.web.csrf.CsrfToken.class.getName());
            String value = token.getToken();
            String cookie = (String) request.getAttribute(StaffCsrfTokenRepository.COOKIE);
            result = new StaffAccessService.Result(200, Map.of("token", value, "headerName", token.getHeaderName()), cookie, null);
        } else if (request.getMethod().equals("POST") && path.equals("/auth/login")) {
            request.setAttribute(LOGIN, service.prepareLogin(StaffCsrfTokenRepository.cookie(request),
                    (Map<String, String>) request.getAttribute(INPUT), id));
            return;
        } else {
            var directory = directories.get(path);
            var handler = handler(path);
            boolean upload = StaffApiRoutes.isFileUpload(route);
            var input = (Map<String, String>) request.getAttribute(INPUT);
            java.util.function.Supplier<StaffAccessService.Result> moduleRoute = null;
            if (handler != null) {
                moduleRoute = () -> {
                    var res = upload ? handler.authorizeUpload(path, id) : handler.handle(request.getMethod(), path, input, id);
                    return new StaffAccessService.Result(res.status(), res.body(), null, null);
                };
            } else if (directory != null) {
                moduleRoute = () -> new StaffAccessService.Result(200, Map.of("items", directory.list()), null, null);
            }
            var context = (StaffAccessService.SessionContext) request.getAttribute(SESSION_CONTEXT);
            result = service.execute(route, path, context, input, id, moduleRoute, upload);
        }
        request.setAttribute(RESULT, result);
    }

    private static boolean renewsMvcActivity(HttpServletRequest request, int status) {
        if (!StaffAccessService.renewsActivity(status)) {
            return false;
        }
        Object handler = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
        if (!(handler instanceof HandlerMethod method)) {
            return false;
        }
        var activity = method.getMethodAnnotation(SessionActivity.class);
        return activity != null && activity.value() == SessionActivity.Kind.RENEWS;
    }

    private static boolean isPasswordChangeRequired(StaffAccessService.Result result) {
        return result.body() instanceof Map<?, ?> body && "PASSWORD_CHANGE_REQUIRED".equals(body.get("code"));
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

    private void write(HttpServletResponse response, StaffAccessService.Result result) throws IOException {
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
}
