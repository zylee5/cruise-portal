package com.cruiseportal.staffaccess.portal;

import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Route catalog shared by dispatch validation and generated OpenAPI. Public within the staffaccess module only. */
public final class StaffApiRoutes {
    public enum Activity { NONE, STARTS, RENEWS }

    public record Route(String method, String path, String summary, Activity activity, boolean mvc) {
        public Route {
            java.util.Objects.requireNonNull(activity);
        }

        public Route(String method, String path, String summary, Activity activity) {
            this(method, path, summary, activity, false);
        }
    }

    public static final List<Route> ROUTES = List.of(
            new Route("GET", "/auth/csrf", "Get a session-backed CSRF token", Activity.NONE),
            new Route("POST", "/auth/login", "Authenticate staff", Activity.STARTS),
            new Route("GET", "/auth/session", "Get current staff identity", Activity.NONE),
            new Route("POST", "/auth/logout", "Revoke the current session", Activity.NONE),
            new Route("POST", "/auth/password", "Replace a temporary password and revoke sessions", Activity.RENEWS, true),
            new Route("GET", "/accounts", "List staff accounts with staff.accounts.manage permission", Activity.RENEWS, true),
            new Route("POST", "/accounts", "Create a pending staff account", Activity.RENEWS, true),
            new Route("POST", "/accounts/search", "Search and filter staff accounts without placing names in URLs", Activity.RENEWS, true),
            new Route("GET", "/accounts/{staffId}", "Read protected staff identity and current access", Activity.RENEWS, true),
            new Route("GET", "/accounts/{staffId}/identity-history", "Read protected identity history", Activity.RENEWS, true),
            new Route("PUT", "/accounts/{staffId}/identity", "Append a protected identity version", Activity.RENEWS, true),
            new Route("POST", "/accounts/{staffId}/status", "Disable or reactivate an account", Activity.RENEWS, true),
            new Route("POST", "/accounts/{staffId}/recovery", "Issue a 24-hour temporary recovery password", Activity.RENEWS, true),
            new Route("GET", "/roles", "List venue roles and available permissions", Activity.RENEWS, true),
            new Route("POST", "/roles", "Create a venue role", Activity.RENEWS, true),
            new Route("POST", "/roles/{roleId}/preview", "Preview the impact of a venue role change", Activity.RENEWS, true),
            new Route("PUT", "/roles/{roleId}", "Change a venue role after confirmation", Activity.RENEWS, true),
            new Route("POST", "/roles/{roleId}/delete", "Delete an unassigned venue role", Activity.RENEWS, true),
            new Route("GET", "/accounts/{staffId}/assignments", "List staff venue assignments", Activity.RENEWS, true),
            new Route("PUT", "/accounts/{staffId}/assignments", "Replace all venue roles of a staff member in one save", Activity.RENEWS, true),
            new Route("PUT", "/accounts/{staffId}/assignments/{venueType}/{venueId}", "Set or remove a staff venue role", Activity.RENEWS, true),
            new Route("GET", "/dining/restaurants", "List visible restaurants", Activity.RENEWS, true),
            new Route("POST", "/dining/restaurants", "Create a restaurant", Activity.RENEWS, true),
            new Route("PUT", "/dining/restaurants/{restaurantId}", "Change a restaurant", Activity.RENEWS, true),
            new Route("GET", "/dining/voyages", "List voyages for dining", Activity.RENEWS, true),
            new Route("GET", "/dining/restaurants/{restaurantId}/sessions", "List dining sessions for a voyage", Activity.RENEWS, true),
            new Route("POST", "/dining/restaurants/{restaurantId}/sessions", "Create a dining session", Activity.RENEWS, true),
            new Route("POST", "/dining/restaurants/{restaurantId}/sessions/batch-preview", "Preview a batch of dining sessions", Activity.RENEWS, true),
            new Route("POST", "/dining/restaurants/{restaurantId}/sessions/batch", "Create a batch of dining sessions", Activity.RENEWS, true),
            new Route("PUT", "/dining/sessions/{sessionId}", "Change a dining session", Activity.RENEWS, true),
            new Route("GET", "/dining/sessions/{sessionId}/reservations", "Read active reservations with dining.reservations.access at the restaurant", Activity.RENEWS, true),
            new Route("POST", "/dining/sessions/{sessionId}/delete", "Delete a dining session", Activity.RENEWS, true),
            new Route("GET", "/dining/restaurants/{restaurantId}/menus", "GET dining menu resource", Activity.RENEWS),
            new Route("POST", "/dining/restaurants/{restaurantId}/menus", "POST dining menu resource", Activity.RENEWS),
            new Route("GET", "/dining/menus/{menuId}", "GET dining menu resource", Activity.RENEWS),
            new Route("PUT", "/dining/menus/{menuId}", "PUT dining menu resource", Activity.RENEWS),
            new Route("POST", "/dining/menus/{menuId}/delete", "POST dining menu resource", Activity.RENEWS),
            new Route("POST", "/dining/menus/{menuId}/file", "POST dining menu resource", Activity.RENEWS),
            new Route("POST", "/dining/restaurants/{restaurantId}/menu-files", "POST dining menu resource", Activity.RENEWS),
            new Route("GET", "/dining/menu-files/{fileId}", "GET dining menu resource", Activity.RENEWS),
            new Route("GET", "/dining/menu-files/{fileId}/status", "GET dining menu resource", Activity.RENEWS),
            new Route("POST", "/dining/menu-files/{fileId}/cancel", "POST dining menu resource", Activity.RENEWS),
            new Route("POST", "/dining/menu-files/{fileId}/dismiss", "POST dining menu resource", Activity.RENEWS),
            new Route("GET", "/dining/restaurants/{restaurantId}/permanent-menu", "GET dining menu resource", Activity.RENEWS),
            new Route("PUT", "/dining/restaurants/{restaurantId}/permanent-menu", "PUT dining menu resource", Activity.RENEWS),
            new Route("GET", "/dining/restaurants/{restaurantId}/menu-plan", "GET dining menu resource", Activity.RENEWS),
            new Route("PUT", "/dining/restaurants/{restaurantId}/menu-plan/cells", "PUT dining menu resource", Activity.RENEWS),
            new Route("POST", "/dining/restaurants/{restaurantId}/menu-plan/cells/remove", "POST dining menu resource", Activity.RENEWS),
            new Route("POST", "/dining/restaurants/{restaurantId}/menu-plan/rotation-preview", "POST dining menu resource", Activity.RENEWS),
            new Route("POST", "/dining/restaurants/{restaurantId}/menu-plan/rotation", "POST dining menu resource", Activity.RENEWS),
            new Route("GET", "/dining/sessions/{sessionId}/menu", "GET dining menu resource", Activity.RENEWS),
            new Route("PUT", "/dining/sessions/{sessionId}/menu", "PUT dining menu resource", Activity.RENEWS),
            new Route("GET", "/dining/sessions/{sessionId}/entry", "Read dining entry and history", Activity.RENEWS, true),
            new Route("POST", "/dining/sessions/{sessionId}/entry/scan", "Scan a cruise card", Activity.RENEWS, true),
            new Route("POST", "/dining/sessions/{sessionId}/entry/admit", "Confirm dining admission", Activity.RENEWS, true),
            new Route("POST", "/dining/sessions/{sessionId}/entry/release", "Release one attendee place", Activity.RENEWS, true),
            new Route("GET", "/activity/venues", "List activity venues for staff assignments", Activity.RENEWS, true),
            new Route("GET", "/audit/events", "Read audit events with audit.read permission", Activity.RENEWS, true),
            new Route("GET", "/openapi", "Read the staff API description", Activity.NONE));
    private static final String UUID_PATTERN = "\\E[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\\Q";
    private static final Map<String, Object> UUID_SCHEMA = Map.of("type", "string", "format", "uuid");
    private static final Map<String, Object> VENUE_TYPE_SCHEMA = Map.of("type", "string",
            "enum", List.of("RESTAURANT", "ACTIVITY_VENUE"));

    public static Route find(String method, String path) {
        return ROUTES.stream().filter(route -> !route.mvc() && route.method().equals(method)
                && path.matches(java.util.regex.Pattern.quote(route.path()).replace("{staffId}", "\\E(STAFF-[0-9]{6,19})\\Q")
                        .replace("{roleId}", UUID_PATTERN).replace("{venueId}", UUID_PATTERN)
                        .replace("{menuId}", UUID_PATTERN).replace("{fileId}", UUID_PATTERN).replace("{restaurantId}", UUID_PATTERN).replace("{sessionId}", UUID_PATTERN)
                        .replace("{venueType}", "\\E[A-Za-z0-9_-]+\\Q")))
                .findFirst().orElse(null);
    }

    public static List<Route> legacyRoutes() {
        return ROUTES.stream().filter(route -> !route.mvc()).toList();
    }

    static Map<String, Object> openApi() {
        var paths = new LinkedHashMap<String, Object>();
        for (Route route : ROUTES) {
            if (route.path().equals("/openapi")) {
                continue;
            }
            var operation = new LinkedHashMap<String, Object>();
            operation.put("summary", route.summary());
            String success = switch (route.method() + " " + route.path()) {
                case "POST /auth/logout", "POST /auth/password", "POST /roles/{roleId}/delete",
                        "POST /dining/sessions/{sessionId}/delete", "POST /dining/menus/{menuId}/delete" -> "204";
                case "POST /accounts", "POST /roles", "POST /dining/restaurants",
                        "POST /dining/restaurants/{restaurantId}/sessions", "POST /dining/restaurants/{restaurantId}/menus" -> "201";
                case "POST /dining/menus/{menuId}/file", "POST /dining/restaurants/{restaurantId}/menu-files" -> "202";
                default -> "200";
            };
            operation.put("responses", Map.of(success, route.path().equals("/dining/menu-files/{fileId}")
                    ? Map.of("description", "Private menu file with safe response headers", "content", Map.of(
                            "application/pdf", Map.of("schema", Map.of("type", "string", "format", "binary")),
                            "image/png", Map.of("schema", Map.of("type", "string", "format", "binary")),
                            "image/jpeg", Map.of("schema", Map.of("type", "string", "format", "binary"))))
                    : Map.of("description", "Success"), "default", Map.of("description", "JSON error: code, message, requestId")));
            var parameters = new java.util.ArrayList<Map<String, Object>>();
            Map.of("staffId", Map.of("type", "string"), "roleId", UUID_SCHEMA, "venueId", UUID_SCHEMA,
                    "venueType", VENUE_TYPE_SCHEMA, "restaurantId", UUID_SCHEMA, "sessionId", UUID_SCHEMA).forEach((name, schema) -> {
                if (route.path().contains("{" + name + "}")) {
                    parameters.add(Map.of("name", name, "in", "path", "required", true, "schema", schema));
                }
            });
            for (String name : List.of("menuId", "fileId")) {
                if (route.path().contains("{" + name + "}")) {
                    parameters.add(Map.of("name", name, "in", "path", "required", true, "schema", UUID_SCHEMA));
                }
            }
            if (route.method().equals("GET") && isMenuRoute(route) && (route.path().endsWith("/menus")
                    || route.path().endsWith("/{menuId}") || route.path().endsWith("/menu-plan"))) {
                parameters.add(Map.of("name", "voyageId", "in", "query", "required", route.path().endsWith("/menu-plan"), "schema", UUID_SCHEMA));
            }
            if (route.method().equals("POST") || route.method().equals("PUT")) {
                parameters.add(Map.of("name", "X-CSRF-TOKEN", "in", "header", "required", true,
                        "schema", Map.of("type", "string")));
                if (!route.path().equals("/auth/logout")) {
                    operation.put("requestBody", Map.of("required", true, "content", Map.of("application/json",
                            Map.of("schema", requestSchema(route)))));
                }
            }
            if (isFileUpload(route)) {
                operation.put("requestBody", Map.of("required", true, "content", Map.of("multipart/form-data", Map.of("schema",
                        Map.of("type", "object", "required", List.of("file", "mutationId"), "properties", Map.of(
                                "file", Map.of("type", "string", "format", "binary"), "mutationId", UUID_SCHEMA))))));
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
            if (route.method().equals("GET") && route.path().equals("/dining/restaurants/{restaurantId}/sessions")) {
                parameters.add(Map.of("name", "voyageId", "in", "query", "required", true, "schema", UUID_SCHEMA));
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
        if (route.path().startsWith("/dining/")) {
            return diningRequestSchema(route);
        }
        if (route.path().startsWith("/roles") || route.path().contains("/assignments")) {
            return venueRequestSchema(route.path());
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

    private static Map<String, Object> venueRequestSchema(String path) {
        var properties = new LinkedHashMap<String, Object>();
        if (!path.endsWith("/preview")) {
            properties.put("mutationId", UUID_SCHEMA);
        }
        var revision = Map.of("type", "integer", "minimum", 0);
        if (path.endsWith("/assignments")) {
            properties.put("expectedAssignmentRevision", revision);
            properties.put("assignments", Map.of("type", "array", "maxItems", 200, "items", Map.of("type", "object",
                    "properties", Map.of("venueType", VENUE_TYPE_SCHEMA, "venueId", UUID_SCHEMA, "roleId", UUID_SCHEMA),
                    "required", List.of("venueType", "venueId", "roleId"))));
        } else if (path.contains("/assignments")) {
            properties.put("roleId", Map.of("type", List.of("string", "null"), "format", "uuid"));
            properties.put("expectedAssignmentRevision", revision);
        } else {
            if (path.equals("/roles")) {
                properties.put("venueType", VENUE_TYPE_SCHEMA);
            } else if (!path.endsWith("/preview")) {
                properties.put("expectedRevision", revision);
                properties.put("confirmed", Map.of("const", true));
            }
            if (!path.endsWith("/delete")) {
                properties.put("name", Map.of("type", "string", "minLength", 1, "maxLength", 60));
                properties.put("permissions", Map.of("type", "array", "minItems", 1, "uniqueItems", true,
                        "items", Map.of("type", "string")));
            }
            if (path.equals("/roles/{roleId}")) {
                properties.put("impactToken", Map.of("type", "string"));
            }
        }
        return Map.of("type", "object", "properties", properties, "required", List.copyOf(properties.keySet()));
    }

    private static Map<String, Object> diningRequestSchema(Route route) {
        if (route.path().contains("/entry/")) {
            if (route.path().endsWith("/scan")) {
                return Map.of("type", "object", "required", List.of("credential"), "properties",
                        Map.of("credential", Map.of("type", "string", "format", "password")));
            }
            if (route.path().endsWith("/admit")) {
                return Map.of("type", "object", "required", List.of("scanId"), "properties", Map.of("scanId", UUID_SCHEMA,
                        "reason", Map.of("type", List.of("string", "null"), "maxLength", 200)));
            }
            return Map.of("type", "object", "required", List.of("mutationId", "attendeeId"), "properties",
                    Map.of("mutationId", UUID_SCHEMA, "attendeeId", UUID_SCHEMA));
        }
        if (isMenuRoute(route)) {
            return StaffMenuSchemas.request(route);
        }
        var properties = new LinkedHashMap<String, Object>();
        if (isDiningBatch(route)) {
            if (route.path().endsWith("/batch")) {
                properties.put("mutationId", UUID_SCHEMA);
            }
            properties.put("voyageId", UUID_SCHEMA);
            properties.put("items", Map.of("type", "array", "minItems", 1, "maxItems", 200, "uniqueItems", true,
                    "items", diningSessionSchema(new LinkedHashMap<>())));
            return Map.of("type", "object", "properties", properties, "required", List.copyOf(properties.keySet()));
        }
        properties.put("mutationId", UUID_SCHEMA);
        if (route.method().equals("PUT") || route.path().endsWith("/delete")) {
            properties.put("expectedRevision", Map.of("type", "integer", "minimum", 0));
        }
        var seats = Map.of("type", "integer", "minimum", 1, "maximum", 1000);
        var admission = Map.of("type", "string",
                "enum", List.of("RESERVATION_ONLY", "RESERVATION_AND_WALK_IN", "WALK_IN_ONLY"));
        if (route.path().endsWith("/delete")) {
            properties.put("confirmed", Map.of("const", true));
        } else if (route.path().endsWith("/restaurants") || route.path().endsWith("/{restaurantId}")) {
            properties.put("name", Map.of("type", "string", "minLength", 1, "maxLength", 80));
            properties.put("priceType", Map.of("const", "COMPLIMENTARY"));
            properties.put("defaultSeats", seats);
            properties.put("defaultAdmissionType", admission);
        } else {
            if (route.method().equals("POST")) {
                properties.put("voyageId", UUID_SCHEMA);
            }
            return diningSessionSchema(properties);
        }
        return Map.of("type", "object", "properties", properties, "required", List.copyOf(properties.keySet()));
    }

    public static boolean isMenuRoute(Route route) {
        return route.path().contains("/menus") || route.path().contains("/menu-plan")
                || route.path().contains("/menu-files") || route.path().contains("/permanent-menu") || route.path().endsWith("/menu");
    }

    /** A replacement file for a menu, or the file of a new file menu. */
    public static boolean isFileUpload(Route route) {
        return route.path().equals("/dining/menus/{menuId}/file") || route.path().equals("/dining/restaurants/{restaurantId}/menu-files");
    }

    static boolean isDiningBatch(Route route) {
        return route.path().endsWith("/sessions/batch") || route.path().endsWith("/sessions/batch-preview");
    }

    private static Map<String, Object> diningSessionSchema(Map<String, Object> properties) {
        properties.put("sessionDate", Map.of("type", "string", "format", "date"));
        properties.put("mealPeriod", Map.of("type", "string", "enum", List.of("BREAKFAST", "LUNCH", "DINNER")));
        var time = Map.of("type", "string", "pattern", "^[0-9]{2}:[0-9]{2}$");
        properties.put("localStart", time);
        properties.put("localEnd", time);
        properties.put("seats", Map.of("type", "integer", "minimum", 1, "maximum", 1000));
        properties.put("admissionType", Map.of("type", "string",
                "enum", List.of("RESERVATION_ONLY", "RESERVATION_AND_WALK_IN", "WALK_IN_ONLY")));
        var required = List.copyOf(properties.keySet());
        var dateTime = Map.of("type", List.of("string", "null"), "pattern",
                "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}$");
        properties.put("bookingOpensLocal", dateTime);
        properties.put("bookingClosesLocal", dateTime);
        return Map.of("type", "object", "properties", properties, "required", required);
    }

    private StaffApiRoutes() {}
}
