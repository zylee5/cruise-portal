package com.cruiseportal.staffaccess;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

@Component
class StaffApiFilter extends OncePerRequestFilter {
    private final StaffAccessService service;
    static final String RESULT = StaffApiFilter.class.getName() + ".result";
    private static final String INPUT = StaffApiFilter.class.getName() + ".input";
    private static final String REQUEST_ID = StaffApiFilter.class.getName() + ".requestId";
    private static final String ROUTE = StaffApiFilter.class.getName() + ".route";
    private final ObjectMapper mapper;
    private final org.springframework.transaction.support.TransactionTemplate transaction;
    StaffApiFilter(StaffAccessService service, ObjectMapper mapper, org.springframework.transaction.PlatformTransactionManager manager) {
        this.service = service;
        this.mapper = mapper;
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
                if (request.getMethod().equals("POST") || request.getMethod().equals("PUT")) {
                    byte[] body = request.getInputStream().readNBytes(8193);
                    if (body.length > 8192) {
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
                } else {
                    for (String key : java.util.List.of("before", "limit")) {
                        if (request.getParameter(key) != null) {
                            input.put(key, request.getParameter(key));
                        }
                    }
                }
                request.setAttribute(INPUT, input);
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
            }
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
        } catch (Exception unavailable) {
            // Never log credential bodies, cookies, or SQL parameter values.
            result = service.error(503, "SERVICE_UNAVAILABLE", id);
        } finally {
            SecurityContextHolder.clearContext();
        }
        write(response, result);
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
        } else {
            result = service.execute((StaffApiRoutes.Route) request.getAttribute(ROUTE), path,
                    StaffCsrfTokenRepository.cookie(request),
                    (Map<String, String>) request.getAttribute(INPUT), id);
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
        if (result.body() != null) {
            response.setContentType("application/json");
            mapper.writeValue(response.getOutputStream(), result.body());
        }
    }
}
