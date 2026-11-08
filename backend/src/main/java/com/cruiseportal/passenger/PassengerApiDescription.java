package com.cruiseportal.passenger;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** OpenAPI 3.1 description generated from the passenger route catalog (TDD §6). */
final class PassengerApiDescription {
    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final Map<String, Object> ERROR = Map.of("description", "JSON error: code, message, requestId",
            "content", json(Map.of("type", "object", "required", List.of("code", "message", "requestId"),
                    "properties", Map.of("code", STRING, "message", STRING, "requestId", Map.of("type", "string", "format", "uuid")))));
    private static final Map<String, Object> GIVEN_NAME = Map.of("type", "object", "required", List.of("givenName"),
            "properties", Map.of("givenName", STRING));

    static Map<String, Object> openApi() {
        var paths = new LinkedHashMap<String, Object>();
        for (PassengerApi.Route route : PassengerApi.Route.values()) {
            if (route == PassengerApi.Route.OPENAPI) {
                continue;
            }
            var operation = new LinkedHashMap<String, Object>();
            operation.put("summary", route.summary);
            var success = new LinkedHashMap<String, Object>();
            success.put("description", "Success");
            Map<String, Object> body = switch (route) {
                case CSRF -> Map.of("type", "object", "required", List.of("token", "headerName"),
                        "properties", Map.of("token", STRING, "headerName", STRING));
                case LOGIN, SESSION -> GIVEN_NAME;
                case VOYAGE -> voyageSummary();
                default -> null;
            };
            if (body != null) {
                success.put("content", json(body));
            }
            operation.put("responses", Map.of(route.success, success, "default", ERROR));
            if (route.method.equals("POST")) {
                operation.put("parameters", List.of(Map.of("name", "X-CSRF-TOKEN", "in", "header", "required", true,
                        "schema", STRING)));
            }
            if (route == PassengerApi.Route.LOGIN) {
                operation.put("requestBody", Map.of("required", true, "content", json(Map.of("type", "object",
                        "required", List.of("bookingReference", "pin"), "additionalProperties", false, "properties", Map.of(
                                "bookingReference", Map.of("type", "string", "maxLength", 64,
                                        "description", "Letters, digits, and hyphens. Lower-case letters are accepted."),
                                "pin", Map.of("type", "string", "format", "password", "pattern", "^[0-9]{6}$"))))));
            }
            if (route == PassengerApi.Route.SESSION || route == PassengerApi.Route.LOGOUT || route == PassengerApi.Route.VOYAGE) {
                operation.put("security", List.of(Map.of("passengerSession", List.of())));
            }
            @SuppressWarnings("unchecked")
            var methods = (Map<String, Object>) paths.computeIfAbsent(PassengerApi.PREFIX + route.path,
                    key -> new LinkedHashMap<String, Object>());
            methods.put(route.method.toLowerCase(Locale.ROOT), operation);
        }
        return Map.of("openapi", "3.1.0", "info", Map.of("title", "Cruise Portal Passenger API", "version", "v1"),
                "paths", paths, "components", Map.of("securitySchemes", Map.of("passengerSession",
                        Map.of("type", "apiKey", "in", "cookie", "name", "PASSENGER_SESSION"))));
    }

    private static Map<String, Object> voyageSummary() {
        var properties = new LinkedHashMap<String, Object>();
        for (String field : List.of("givenName", "surname", "bookingReference", "shipName", "voyageName")) {
            properties.put(field, STRING);
        }
        properties.put("startDate", Map.of("type", "string", "format", "date"));
        properties.put("endDate", Map.of("type", "string", "format", "date"));
        properties.put("shipTimezone", Map.of("type", "string", "description", "IANA time zone name"));
        properties.put("cabinLabel", Map.of("type", List.of("string", "null")));
        return Map.of("type", "object", "required", List.copyOf(properties.keySet()), "properties", properties);
    }

    private static Map<String, Object> json(Map<String, Object> schema) {
        return Map.of("application/json", Map.of("schema", schema));
    }

    private PassengerApiDescription() {}
}
