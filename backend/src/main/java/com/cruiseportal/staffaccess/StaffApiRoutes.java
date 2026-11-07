package com.cruiseportal.staffaccess;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Route catalog shared by dispatch validation and generated OpenAPI. */
final class StaffApiRoutes {
    enum Activity { NONE, STARTS, RENEWS }
    record Route(String method, String path, String summary, Activity activity) {
        Route {
            java.util.Objects.requireNonNull(activity);
        }
    }
    static final List<Route> ROUTES = List.of(
            new Route("GET", "/auth/csrf", "Get a session-backed CSRF token", Activity.NONE),
            new Route("POST", "/auth/login", "Authenticate staff", Activity.STARTS),
            new Route("GET", "/auth/session", "Get current staff identity", Activity.NONE),
            new Route("POST", "/auth/logout", "Revoke the current session", Activity.NONE),
            new Route("POST", "/auth/password", "Replace a temporary password and revoke sessions", Activity.RENEWS),
            new Route("GET", "/accounts", "List staff accounts with staff.accounts.manage permission", Activity.RENEWS),
            new Route("POST", "/accounts", "Create a pending staff account", Activity.RENEWS),
            new Route("POST", "/accounts/search", "Search and filter staff accounts without placing names in URLs", Activity.RENEWS),
            new Route("GET", "/accounts/{staffId}", "Read protected staff identity and current access", Activity.RENEWS),
            new Route("GET", "/accounts/{staffId}/identity-history", "Read protected identity history", Activity.RENEWS),
            new Route("PUT", "/accounts/{staffId}/identity", "Append a protected identity version", Activity.RENEWS),
            new Route("POST", "/accounts/{staffId}/status", "Disable or reactivate an account", Activity.RENEWS),
            new Route("POST", "/accounts/{staffId}/recovery", "Issue a 24-hour temporary recovery password", Activity.RENEWS),
            new Route("GET", "/audit/events", "Read audit events with audit.read permission", Activity.RENEWS),
            new Route("GET", "/openapi", "Read the staff API description", Activity.NONE));
    static Route find(String method, String path) {
        return ROUTES.stream().filter(route -> route.method().equals(method)
                && path.matches(java.util.regex.Pattern.quote(route.path()).replace("{staffId}", "\\E(STAFF-[0-9]{6,19})\\Q")))
                .findFirst().orElse(null);
    }
    static Map<String, Object> openApi() {
        var paths = new LinkedHashMap<String, Object>();
        for (Route route : ROUTES) {
            if (route.path().equals("/openapi")) {
                continue;
            }
            var operation = new LinkedHashMap<String, Object>();
            operation.put("summary", route.summary());
            operation.put("responses", Map.of(route.path().equals("/auth/logout") || route.path().equals("/auth/password") ? "204"
                    : route.path().equals("/accounts") && route.method().equals("POST") ? "201" : "200",
                    Map.of("description", "Success"), "default", Map.of("description", "JSON error: code, message, requestId")));
            var parameters = new java.util.ArrayList<Map<String, Object>>();
            if (route.path().contains("{staffId}")) {
                parameters.add(Map.of("name", "staffId", "in", "path", "required", true, "schema", Map.of("type", "string")));
            }
            if (route.method().equals("POST") || route.method().equals("PUT")) {
                parameters.add(Map.of("name", "X-CSRF-TOKEN", "in", "header", "required", true,
                        "schema", Map.of("type", "string")));
                if (!route.path().equals("/auth/logout")) {
                    operation.put("requestBody", Map.of("required", true, "content", Map.of("application/json",
                            Map.of("schema", requestSchema(route)))));
                }
            }
            if (route.path().equals("/auth/login")) {
                operation.put("requestBody", Map.of("required", true, "content", Map.of("application/json", Map.of("schema",
                        Map.of("type", "object", "required", List.of("staffId", "password"), "properties",
                                Map.of("staffId", Map.of("type", "string"), "password", Map.of("type", "string", "format", "password")))))));
            }
            if (route.path().equals("/audit/events") || (route.method().equals("GET")
                    && (route.path().equals("/accounts") || route.path().endsWith("identity-history")))) {
                parameters.add(Map.of("name", "before", "in", "query", "schema", Map.of("type", "string", "format", "uuid")));
                parameters.add(Map.of("name", "limit", "in", "query", "schema", Map.of("type", "integer", "minimum", 1, "maximum", 100, "default", 20)));
            }
            operation.put("parameters", parameters);
            if (!route.path().equals("/auth/login") && !route.path().equals("/auth/csrf")) {
                operation.put("security", List.of(Map.of("staffSession", List.of())));
            }
            @SuppressWarnings("unchecked")
            var methods = (Map<String, Object>) paths.computeIfAbsent("/api/v1/staff" + route.path(), key -> new LinkedHashMap<String, Object>());
            methods.put(route.method().toLowerCase(java.util.Locale.ROOT), operation);
        }
        return Map.of("openapi", "3.1.0", "info", Map.of("title", "Cruise Portal Staff API", "version", "v1"), "paths", paths,
                "components", Map.of("securitySchemes", Map.of("staffSession",
                        Map.of("type", "apiKey", "in", "cookie", "name", "STAFF_SESSION"))));
    }
    private static Map<String, Object> requestSchema(Route route) {
        var properties = new LinkedHashMap<String, Object>();
        var required = new java.util.ArrayList<String>();
        if (route.path().equals("/auth/login")) {
            return Map.of("type", "object", "required", List.of("staffId", "password"), "properties",
                    Map.of("staffId", Map.of("type", "string"), "password", Map.of("type", "string", "format", "password")));
        }
        if (route.path().equals("/accounts/search")) {
            return Map.of("type", "object", "properties", Map.of(
                    "q", Map.of("type", "string", "minLength", 1, "maxLength", 100,
                            "description", "Part of a full name or Staff ID, without regard to letter case."),
                    "state", Map.of("type", "string", "enum", List.of("PENDING_ACTIVATION", "ACTIVE", "DISABLED", "ARCHIVED")),
                    "attention", Map.of("type", "boolean"),
                    "before", Map.of("type", "string", "format", "uuid"),
                    "limit", Map.of("type", "integer", "minimum", 1, "maximum", 100, "default", 20)));
        }
        if (route.path().equals("/auth/password")) {
            for (String field : List.of("temporaryPassword", "newPassword", "confirmPassword")) {
                properties.put(field, Map.of("type", "string", "format", "password"));
                required.add(field);
            }
        } else {
            properties.put("mutationId", Map.of("type", "string", "format", "uuid"));
            required.add("mutationId");
            if (!route.path().equals("/accounts")) {
                properties.put("expectedRevision", Map.of("type", "integer", "minimum", 0));
                required.add("expectedRevision");
            }
            if (route.path().equals("/accounts") || route.path().endsWith("/identity")) {
                var identity = new LinkedHashMap<String, Object>();
                for (String field : StaffIdentityProtection.FIELDS) {
                    identity.put(field, field.equals("expirationDate") ? Map.of("type", List.of("string", "null"), "format", "date")
                            : Map.of("type", "string"));
                }
                properties.put("identity", Map.of("type", "object", "properties", identity,
                        "required", List.of("fullName", "dateOfBirth", "documentType", "issuingCountry", "documentNumber")));
                required.add("identity");
                properties.put("identityVerified", Map.of("type", "boolean"));
                properties.put("duplicateJustification", Map.of("type", "string", "maxLength", 1000));
            }
            if (route.path().equals("/accounts") || route.path().endsWith("/recovery")) {
                properties.put("temporaryPassword", Map.of("type", "string", "format", "password", "minLength", 15));
                required.add("temporaryPassword");
            }
            if (route.path().endsWith("/status") || route.path().endsWith("/recovery")) {
                properties.put("confirmedStaffId", Map.of("type", "string"));
                required.add("confirmedStaffId");
            }
            if (route.path().endsWith("/status")) {
                properties.put("state", Map.of("type", "string", "enum", List.of("DISABLED", "ACTIVE", "PENDING_ACTIVATION")));
                properties.put("accessReviewed", Map.of("type", "boolean"));
                properties.put("resetPassword", Map.of("type", "boolean", "description", "Optional during reviewed reactivation only."));
                properties.put("temporaryPassword", Map.of("type", "string", "format", "password", "minLength", 15,
                        "description", "Required when resetPassword is true; omitted otherwise."));
                required.add("state");
            }
        }
        return Map.of("type", "object", "properties", properties, "required", required);
    }
    private StaffApiRoutes() {}
}
