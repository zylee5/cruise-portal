package com.cruiseportal.passenger.portal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** OpenAPI 3.1 description generated from the passenger route catalog (TDD §5). */
final class PassengerApiDescription {
    private static final Map<String, Object> UUID_SCHEMA = Map.of("type", "string", "format", "uuid");
    private static final Map<String, Object> BOOLEAN = Map.of("type", "boolean");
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
                case ITINERARY -> object(Map.of("today", Map.of("type", "string", "format", "date"),
                        "viewer", object(Map.of("passengerId", UUID_SCHEMA, "adult", BOOLEAN)), "items", array(planItem(true))));
                case MANAGED_RESERVATIONS -> object(Map.of("items", array(planItem(false))));
                case DINING_MENU -> object(Map.of("session", object(Map.of("id", UUID_SCHEMA, "restaurantName", STRING,
                        "sessionDate", STRING, "mealPeriod", STRING, "localStart", STRING, "localEnd", STRING)), "menu", nullable(menu())));
                case DINING_SESSIONS -> diningWindow();
                case DINING_GROUP -> object(Map.of("items", array(object(Map.of("passengerId", UUID_SCHEMA,
                        "givenName", STRING, "surname", STRING, "minor", BOOLEAN, "onboard", BOOLEAN, "viewer", BOOLEAN)))));
                case DINING_RESERVE, DINING_RESERVATION, DINING_TRANSFER -> reservation();
                case DINING_ADD, DINING_REMOVE, DINING_CANCEL -> object(Map.of("reservation", nullable(reservation())));
                default -> null;
            };
            if (route == PassengerApi.Route.DINING_FILE) {
                success.put("content", Map.of("application/pdf", Map.of("schema", Map.of("type", "string", "format", "binary")),
                        "image/png", Map.of("schema", Map.of("type", "string", "format", "binary")),
                        "image/jpeg", Map.of("schema", Map.of("type", "string", "format", "binary"))));
            }
            if (body != null) {
                success.put("content", json(body));
            }
            var responses = new LinkedHashMap<String, Object>();
            responses.put(route.success, success);
            responses.put("default", ERROR);
            if (route == PassengerApi.Route.DINING_TRANSFER || changesReservation(route)) {
                responses.put("409", Map.of("description",
                        "REVISION_CONFLICT includes the current reservation as the actor can read it, or null. "
                                + "MANAGER_NOT_ELIGIBLE includes the current reservation. Other conflicts include RESERVATION_CANCELLED, "
                                + "CHANGE_CLOSED, ADD_CLOSED, ATTENDEE_NOT_ELIGIBLE, DINING_LIMIT, NOT_ENOUGH_SEATS, and REQUEST_ID_REUSED.",
                        "content", json(Map.of("type", "object", "required", List.of("code", "message", "requestId"),
                                "properties", Map.of("code", STRING, "message", STRING, "requestId", UUID_SCHEMA,
                                        "reservation", nullable(reservation()))))));
            }
            operation.put("responses", responses);
            var parameters = new ArrayList<Map<String, Object>>();
            if (route == PassengerApi.Route.DINING_MENU || route == PassengerApi.Route.DINING_FILE) {
                parameters.add(Map.of("name", route == PassengerApi.Route.DINING_MENU ? "sessionId" : "fileId",
                        "in", "path", "required", true, "schema", UUID_SCHEMA));
            }
            if (route.method.equals("POST")) {
                parameters.add(Map.of("name", "X-CSRF-TOKEN", "in", "header", "required", true, "schema", STRING));
            }
            if (route == PassengerApi.Route.DINING_RESERVATION || route == PassengerApi.Route.DINING_TRANSFER || changesReservation(route)) {
                parameters.add(Map.of("name", "reservationId", "in", "path", "required", true, "schema", UUID_SCHEMA));
            }
            if (route == PassengerApi.Route.DINING_REMOVE) {
                parameters.add(Map.of("name", "passengerId", "in", "path", "required", true, "schema", UUID_SCHEMA));
            }
            if (!parameters.isEmpty()) {
                operation.put("parameters", parameters);
            }
            if (route == PassengerApi.Route.DINING_TRANSFER) {
                operation.put("requestBody", Map.of("required", true, "content", json(object(Map.of(
                        "mutationId", UUID_SCHEMA, "expectedRevision", Map.of("type", "integer", "minimum", 0),
                        "newManagerId", UUID_SCHEMA)))));
            }
            if (changesReservation(route)) {
                var fields = new LinkedHashMap<String, Object>();
                fields.put("mutationId", UUID_SCHEMA);
                fields.put("expectedRevision", Map.of("type", "integer", "minimum", 0));
                if (route == PassengerApi.Route.DINING_ADD) {
                    fields.put("attendeeIds", Map.of("type", "array", "minItems", 1, "maxItems", 20,
                            "uniqueItems", true, "items", UUID_SCHEMA));
                }
                operation.put("requestBody", Map.of("required", true, "content", json(object(fields))));
            }
            if (route == PassengerApi.Route.DINING_RESERVE) {
                operation.put("requestBody", Map.of("required", true, "content", json(object(Map.of(
                        "mutationId", UUID_SCHEMA, "sessionId", UUID_SCHEMA,
                        "attendeeIds", Map.of("type", "array", "minItems", 1, "maxItems", 20, "uniqueItems", true, "items", UUID_SCHEMA))))));
            }
            if (route == PassengerApi.Route.LOGIN) {
                operation.put("requestBody", Map.of("required", true, "content", json(Map.of("type", "object",
                        "required", List.of("bookingReference", "pin"), "additionalProperties", false, "properties", Map.of(
                                "bookingReference", Map.of("type", "string", "maxLength", 64,
                                        "description", "Letters, digits, and hyphens. Lower-case letters are accepted."),
                                "pin", Map.of("type", "string", "format", "password", "pattern", "^[0-9]{6}$"))))));
            }
            if (route == PassengerApi.Route.SESSION || route == PassengerApi.Route.LOGOUT || route == PassengerApi.Route.VOYAGE
                    || route == PassengerApi.Route.DINING_MENU || route == PassengerApi.Route.DINING_FILE
                    || route == PassengerApi.Route.DINING_SESSIONS || route == PassengerApi.Route.DINING_RESERVE
                    || route == PassengerApi.Route.DINING_RESERVATION || route == PassengerApi.Route.DINING_GROUP
                    || route == PassengerApi.Route.DINING_TRANSFER || route == PassengerApi.Route.ITINERARY
                    || route == PassengerApi.Route.MANAGED_RESERVATIONS || changesReservation(route)) {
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

    private static Map<String, Object> menu() {
        var section = object(Map.of("name", STRING, "dishes", array(object(Map.of("name", STRING, "description", nullable(STRING))))));
        return object(Map.of("name", nullable(STRING), "notes", array(STRING), "format", Map.of("enum", List.of("DISHES", "FILE")),
                "sections", array(section), "everyDay", array(section), "file", nullable(object(Map.of("id", UUID_SCHEMA,
                        "detectedType", Map.of("enum", List.of("PDF", "PNG", "JPEG")), "sizeBytes", Map.of("type", "integer"),
                        "pages", Map.of("type", List.of("integer", "null")))))));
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

    private static Map<String, Object> diningSession() {
        var properties = new LinkedHashMap<String, Object>();
        for (String field : List.of("id", "restaurantId")) {
            properties.put(field, Map.of("type", "string", "format", "uuid"));
        }
        for (String field : List.of("restaurantName", "timezone")) {
            properties.put(field, STRING);
        }
        properties.put("priceType", Map.of("type", "string", "enum", List.of("COMPLIMENTARY", "PAID")));
        properties.put("sessionDate", Map.of("type", "string", "format", "date"));
        properties.put("mealPeriod", Map.of("type", "string", "enum", List.of("BREAKFAST", "LUNCH", "DINNER")));
        for (String field : List.of("localStart", "localEnd")) {
            properties.put(field, Map.of("type", "string", "pattern", "^[0-9]{2}:[0-9]{2}$"));
        }
        for (String field : List.of("startsAt", "endsAt")) {
            properties.put(field, Map.of("type", "string", "format", "date-time"));
        }
        properties.put("admissionType", Map.of("type", "string",
                "enum", List.of("RESERVATION_ONLY", "RESERVATION_AND_WALK_IN", "WALK_IN_ONLY")));
        properties.put("seats", Map.of("type", "integer", "minimum", 1, "maximum", 1000));
        properties.put("seatsLeft", Map.of("type", "integer", "minimum", 0));
        for (String field : List.of("bookingOpensLocal", "bookingClosesLocal")) {
            properties.put(field, Map.of("type", List.of("string", "null"),
                    "pattern", "^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}$"));
        }
        properties.put("availability", Map.of("type", "string",
                "enum", List.of("WALK_IN_ONLY", "NOT_YET_OPEN", "CLOSED", "FULL", "OPEN")));
        properties.put("mine", Map.of("anyOf", List.of(Map.of("type", "null"), object(Map.of(
                "reservationId", UUID_SCHEMA, "manager", BOOLEAN, "attending", BOOLEAN,
                "attendeeNames", array(STRING), "managerGivenName", STRING)))));
        properties.put("ownConflict", Map.of("anyOf", List.of(Map.of("type", "null"), object(Map.of(
                "reason", Map.of("type", "string", "enum", List.of("OVERLAP", "MEAL_LIMIT")),
                "restaurantName", STRING, "mealPeriod", STRING, "localStart", STRING, "sessionDate", STRING)))));
        return object(properties);
    }

    private static Map<String, Object> diningWindow() {
        return object(Map.of("timezone", STRING, "today", Map.of("type", "string", "format", "date"),
                "dates", array(Map.of("type", "string", "format", "date")), "items", array(diningSession()),
                "viewer", object(Map.of("passengerId", UUID_SCHEMA, "adult", BOOLEAN, "eligible", BOOLEAN))));
    }

    private static Map<String, Object> planItem(boolean itinerary) {
        var person = object(Map.of("passengerId", UUID_SCHEMA, "givenName", STRING, "surname", STRING, "minor", BOOLEAN));
        var fields = new LinkedHashMap<String, Object>();
        fields.put("reservationId", UUID_SCHEMA);
        fields.put("sessionDate", Map.of("type", "string", "format", "date"));
        for (String field : List.of("mealPeriod", "localStart", "localEnd", "restaurantName")) {
            fields.put(field, STRING);
        }
        var attendee = new LinkedHashMap<String, Object>(Map.of("passengerId", UUID_SCHEMA, "givenName", STRING, "surname", STRING, "minor", BOOLEAN));
        releasedFields(attendee);
        fields.put("attendees", array(object(attendee)));
        if (itinerary) {
            for (String field : List.of("startsAt", "endsAt")) {
                fields.put(field, Map.of("type", "string", "format", "date-time"));
            }
            fields.put("ended", BOOLEAN);
            fields.put("manager", person);
            fields.put("viewerManages", BOOLEAN);
        } else {
            fields.put("viewerAttends", BOOLEAN);
        }
        return object(fields);
    }

    private static Map<String, Object> reservation() {
        var person = Map.<String, Object>of("passengerId", UUID_SCHEMA, "givenName", STRING, "surname", STRING);
        var attendee = new LinkedHashMap<>(person);
        attendee.put("minor", BOOLEAN);
        attendee.put("canManage", BOOLEAN);
        releasedFields(attendee);
        var fields = new LinkedHashMap<String, Object>();
        fields.put("id", UUID_SCHEMA);
        fields.put("status", Map.of("type", "string", "enum", List.of("ACTIVE", "CANCELLED")));
        fields.put("revision", Map.of("type", "integer", "minimum", 0));
        fields.put("session", diningSession());
        fields.put("createdBy", object(person));
        fields.put("manager", object(person));
        fields.put("attendees", array(object(attendee)));
        fields.put("viewer", object(Map.of("passengerId", UUID_SCHEMA, "manager", BOOLEAN, "attendee", BOOLEAN)));
        fields.put("addUntilLocal", Map.of("type", List.of("string", "null")));
        fields.put("changeUntilLocal", STRING);
        var required = List.copyOf(fields.keySet());
        fields.put("leavePreview", object(Map.of("successor", nullable(object(person)), "cancels", BOOLEAN, "losing", array(object(person)))));
        return Map.of("type", "object", "required", required, "properties", fields);
    }

    private static void releasedFields(Map<String, Object> attendee) {
        attendee.put("status", Map.of("type", "string", "enum", List.of("ACTIVE", "RELEASED")));
        attendee.put("releasedAt", Map.of("type", List.of("string", "null"), "pattern", "^[0-9]{2}:[0-9]{2}$"));
    }

    private static boolean changesReservation(PassengerApi.Route route) {
        return route == PassengerApi.Route.DINING_ADD || route == PassengerApi.Route.DINING_REMOVE || route == PassengerApi.Route.DINING_CANCEL;
    }

    private static Map<String, Object> nullable(Map<String, Object> schema) {
        return Map.of("anyOf", List.of(Map.of("type", "null"), schema));
    }

    private static Map<String, Object> object(Map<String, Object> properties) {
        return Map.of("type", "object", "required", List.copyOf(properties.keySet()), "properties", properties);
    }

    private static Map<String, Object> array(Map<String, Object> items) {
        return Map.of("type", "array", "items", items);
    }

    private static Map<String, Object> json(Map<String, Object> schema) {
        return Map.of("application/json", Map.of("schema", schema));
    }

    private PassengerApiDescription() {}
}
