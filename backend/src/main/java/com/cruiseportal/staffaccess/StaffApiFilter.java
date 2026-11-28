package com.cruiseportal.staffaccess;

import com.cruiseportal.staffaccess.api.StaffRouteHandler;
import com.cruiseportal.staffaccess.api.StaffVenueDirectory;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

@Component
class StaffApiFilter extends OncePerRequestFilter {
    private final StaffAccessService service;
    private static final String LOGIN = StaffApiFilter.class.getName() + ".login";
    static final String RESULT = StaffApiFilter.class.getName() + ".result";
    private static final String INPUT = StaffApiFilter.class.getName() + ".input";
    private static final String REQUEST_ID = StaffApiFilter.class.getName() + ".requestId";
    private static final String ROUTE = StaffApiFilter.class.getName() + ".route";
    private final com.cruiseportal.LoginCapacity loginSlots;
    private final ObjectMapper mapper;
    private final Map<String, StaffVenueDirectory> directories;
    private final List<StaffRouteHandler> handlers;
    private final org.springframework.transaction.support.TransactionTemplate transaction;
    StaffApiFilter(StaffAccessService service, ObjectMapper mapper, org.springframework.transaction.PlatformTransactionManager manager,
            List<StaffVenueDirectory> directories, List<StaffRouteHandler> handlers, com.cruiseportal.LoginCapacity loginSlots) {
        this.service = service;
        this.loginSlots = loginSlots;
        this.mapper = mapper;
        this.handlers = List.copyOf(handlers);
        this.directories = directories.stream().collect(Collectors.toUnmodifiableMap(StaffVenueDirectory::path, directory -> directory));
        this.transaction = new org.springframework.transaction.support.TransactionTemplate(manager);
    }
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String prefix = "/api/v1/staff";
        if (!request.getRequestURI().startsWith(prefix + "/")) {
            chain.doFilter(request, response);
            return;
        }
        UUID id = UUID.randomUUID();
        request.setAttribute(REQUEST_ID, id);
        response.setHeader("X-Request-ID", id.toString());
        response.setHeader("Cache-Control", "no-store");
        StaffAccessService.Result result;
        boolean admitted = false;
        try {
            if (!request.isSecure()) {
                result = service.error(403, "ACCESS_DENIED", id);
            } else {
                String path = request.getRequestURI().substring(prefix.length());
                var route = StaffApiRoutes.find(request.getMethod(), path);
                if (route == null) {
                    write(response, service.error(400, "INVALID_REQUEST", id));
                    return;
                }
                if (route.path().equals("/openapi")) {
                    write(response, new StaffAccessService.Result(200, StaffApiRoutes.openApi(), null, null));
                    return;
                }
                request.setAttribute(ROUTE, route);
                Map<String, String> input = new HashMap<>();
                boolean upload = StaffApiRoutes.isFileUpload(route);
                if (!upload && (request.getMethod().equals("POST") || request.getMethod().equals("PUT"))) {
                    // The batch and venue assignment routes can each accept up to 200 items.
                    int limit = StaffApiRoutes.isMenuRoute(route) ? 1048576 : StaffApiRoutes.isDiningBatch(route) ? 65536
                            : route.path().equals("/accounts/{staffId}/assignments") ? 32768 : 8192;
                    byte[] body = request.getInputStream().readNBytes(limit + 1);
                    if (body.length > limit) {
                        write(response, service.error(413, "REQUEST_TOO_LARGE", id));
                        return;
                    }
                    if (body.length > 0) {
                        var tree = mapper.readTree(body);
                        if (!tree.isObject()) {
                            throw new IllegalArgumentException("Invalid request");
                        }
                        input.put("_body", mapper.writeValueAsString(tree));
                        for (String key : java.util.List.of("staffId", "password")) {
                            if (tree.has(key)) {
                                if (!tree.get(key).isString()) {
                                    throw new IllegalArgumentException("Invalid request");
                                }
                                input.put(key, tree.get(key).asString());
                            }
                        }
                    }
                } else if (!upload) {
                    for (String key : java.util.List.of("before", "limit", "voyageId")) {
                        if (request.getParameter(key) != null) {
                            input.put(key, request.getParameter(key));
                        }
                    }
                }
                request.setAttribute(INPUT, input);
                if (path.equals("/auth/login")) {
                    admitted = loginSlots.tryAcquire();
                    if (!admitted) {
                        write(response, service.error(503, "SERVICE_UNAVAILABLE", id));
                        return;
                    }
                }
                // Keep the session lock from CSRF validation through the business operation.
                // Write the response only after the transaction commits.
                result = transaction.execute(status -> {
                    service.lock();
                    try {
                        chain.doFilter(request, response);
                    } catch (ServletException | IOException failure) {
                        throw new IllegalStateException("Staff request failed", failure);
                    }
                    return (StaffAccessService.Result) request.getAttribute(RESULT);
                });
                if (upload && result.status() == 204) {
                    result = completeUpload(request, path, route, id);
                }
                if (request.getAttribute(LOGIN) instanceof StaffAccessService.PendingLogin login) {
                    result = login.finish();
                }
            }
        } catch (StaffMultipart.FileTooLarge tooLarge) {
            result = service.error(413, "FILE_TOO_LARGE", id);
        } catch (IllegalArgumentException | tools.jackson.core.JacksonException invalid) {
            result = service.error(400, "INVALID_REQUEST", id);
            String field = invalid.getMessage();
            boolean accountMutation = request.getRequestURI().startsWith("/api/v1/staff/accounts");
            boolean passwordChange = request.getRequestURI().equals("/api/v1/staff/auth/password");
            if ((accountMutation || passwordChange) && field != null) {
                if (java.util.List.of(StaffIdentityProtection.FIELDS).contains(field)) {
                    result = StaffAccessService.invalidRequest(id, "identity." + field);
                } else if (field.equals("password")) {
                    result = StaffAccessService.invalidRequest(id, passwordChange ? "newPassword" : "temporaryPassword");
                } else if (java.util.Set.of("temporaryPassword", "duplicateJustification", "mutationId", "confirmedStaffId", "state", "reason", "q", "attention", "before", "limit").contains(field)) {
                    result = StaffAccessService.invalidRequest(id, field);
                }
            }
        } catch (org.springframework.security.access.AccessDeniedException denied) {
            result = service.error(403, "ACCESS_DENIED", id);
        } catch (Exception unavailable) {
            // Never log credential bodies, cookies, or SQL parameter values.
            var route = (StaffApiRoutes.Route) request.getAttribute(ROUTE);
            com.cruiseportal.RequestFailureLog.unavailable(id, route == null ? null : prefix + route.path(), unavailable);
            result = service.error(503, "SERVICE_UNAVAILABLE", id);
        } finally {
            if (admitted) {
                loginSlots.release();
            }
            SecurityContextHolder.clearContext();
        }
        write(response, result);
    }
    private StaffAccessService.Result completeUpload(HttpServletRequest request, String path, StaffApiRoutes.Route route, UUID id)
            throws IOException {
        byte[] multipart = request.getInputStream().readNBytes(StaffMultipart.BODY_LIMIT + 1);
        if (multipart.length > StaffMultipart.BODY_LIMIT) {
            return service.error(413, "FILE_TOO_LARGE", id);
        }
        var fields = StaffMultipart.parse(request.getContentType(), multipart);
        Map<String, String> input = Map.of("_file", fields.get("file"), "_filename", fields.get("filename"),
                "_body", mapper.writeValueAsString(Map.of("mutationId", fields.get("mutationId"))));
        String cookie = StaffCsrfTokenRepository.cookie(request);
        return transaction.execute(status -> {
            service.lock();
            var session = service.session(cookie);
            if (session == null) {
                return service.error(401, "AUTHENTICATION_REQUIRED", id);
            }
            String token = session.getAttribute("csrfToken");
            if (token == null || !token.equals(request.getHeader("X-CSRF-TOKEN"))) {
                return service.error(403, "CSRF_INVALID", id);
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
    void csrfDenied(HttpServletRequest request) {
        UUID id = (UUID) request.getAttribute(REQUEST_ID);
        var route = (StaffApiRoutes.Route) request.getAttribute(ROUTE);
        boolean ended = route != null && route.activity() == StaffApiRoutes.Activity.RENEWS
                && StaffCsrfTokenRepository.cookie(request) != null
                && request.getAttribute(StaffCsrfTokenRepository.COOKIE) == null;
        request.setAttribute(RESULT, ended ? service.error(401, "AUTHENTICATION_REQUIRED", id)
                : service.error(403, "CSRF_INVALID", id));
    }
    @SuppressWarnings("unchecked")
    void dispatch(HttpServletRequest request) {
        UUID id = (UUID) request.getAttribute(REQUEST_ID);
        String path = request.getRequestURI().substring("/api/v1/staff".length());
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
            var route = (StaffApiRoutes.Route) request.getAttribute(ROUTE);
            boolean upload = StaffApiRoutes.isFileUpload(route);
            var input = (Map<String, String>) request.getAttribute(INPUT);
            java.util.function.Supplier<StaffAccessService.Result> moduleRoute = null;
            if (handler != null) {
                moduleRoute = () -> {
                    var response = upload ? handler.authorizeUpload(path, id) : handler.handle(request.getMethod(), path, input, id);
                    return new StaffAccessService.Result(response.status(), response.body(), null, null);
                };
            } else if (directory != null) {
                moduleRoute = () -> new StaffAccessService.Result(200, Map.of("items", directory.list()), null, null);
            }
            result = service.execute(route, path, StaffCsrfTokenRepository.cookie(request), input, id, moduleRoute, upload);
        }
        request.setAttribute(RESULT, result);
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
