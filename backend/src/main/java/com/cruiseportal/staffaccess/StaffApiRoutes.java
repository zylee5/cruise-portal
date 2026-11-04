package com.cruiseportal.staffaccess;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Route catalog shared by dispatch validation and generated OpenAPI. */
final class StaffApiRoutes {
    record Route(String method, String path, String summary) {}
    static final List<Route> ROUTES = List.of(
            new Route("GET", "/auth/csrf", "Get a session-backed CSRF token"),
            new Route("POST", "/auth/login", "Authenticate staff"),
            new Route("GET", "/auth/session", "Get current staff identity"),
            new Route("POST", "/auth/logout", "Revoke the current session"),
            new Route("GET", "/audit/events", "Read audit events with audit.read permission"));
    static Map<String, Object> openApi() {
        var paths = new LinkedHashMap<String, Object>();
        for (Route route : ROUTES) {
            var operation = new LinkedHashMap<String, Object>();
            operation.put("summary", route.summary());
            operation.put("responses", Map.of(route.path().equals("/auth/logout") ? "204" : "200",
                    Map.of("description", "Success"), "default", Map.of("description", "JSON error: code, message, requestId")));
            if (route.method().equals("POST")) {
                operation.put("parameters", List.of(Map.of("name", "X-CSRF-TOKEN", "in", "header", "required", true,
                        "schema", Map.of("type", "string"))));
            }
            if (route.path().equals("/auth/login")) {
                operation.put("requestBody", Map.of("required", true, "content", Map.of("application/json", Map.of("schema",
                        Map.of("type", "object", "required", List.of("staffId", "password"), "properties",
                                Map.of("staffId", Map.of("type", "string"), "password", Map.of("type", "string", "format", "password")))))));
            }
            if (route.path().equals("/audit/events")) {
                operation.put("parameters", List.of(
                        Map.of("name", "before", "in", "query", "schema", Map.of("type", "string", "format", "uuid")),
                        Map.of("name", "limit", "in", "query", "schema", Map.of("type", "integer", "minimum", 1, "maximum", 100, "default", 20))));
            }
            if (!route.path().equals("/auth/login") && !route.path().equals("/auth/csrf")) {
                operation.put("security", List.of(Map.of("staffSession", List.of())));
            }
            paths.put("/api/v1/staff" + route.path(), Map.of(route.method().toLowerCase(java.util.Locale.ROOT), operation));
        }
        return Map.of("openapi", "3.1.0", "info", Map.of("title", "Cruise Portal Staff API", "version", "v1"), "paths", paths,
                "components", Map.of("securitySchemes", Map.of("staffSession",
                        Map.of("type", "apiKey", "in", "cookie", "name", "STAFF_SESSION"))));
    }
    private StaffApiRoutes() {}
}
