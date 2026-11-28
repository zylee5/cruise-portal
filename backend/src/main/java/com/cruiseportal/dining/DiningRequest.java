package com.cruiseportal.dining;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Dining request fields. Public for the dining capability packages. */
public record DiningRequest(JsonNode body) {
    static final Set<String> ADMISSION_TYPES = Set.of("RESERVATION_ONLY", "RESERVATION_AND_WALK_IN", "WALK_IN_ONLY");

    String text(String field) {
        var value = body.path(field);
        DiningProblem.require(value.isString(), field);
        return value.asString();
    }

    String choice(String field, Set<String> allowed) {
        String value = text(field);
        DiningProblem.require(allowed.contains(value), field);
        return value;
    }

    int seats(String field) {
        var value = body.path(field);
        DiningProblem.require(value.isIntegralNumber() && value.canConvertToInt()
                && value.intValue() >= 1 && value.intValue() <= 1000, field);
        return value.intValue();
    }

    public UUID uuid(String field) {
        return uuid(text(field), field);
    }

    public static UUID uuid(String value, String field) {
        DiningProblem.require(value != null && value.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"), field);
        return UUID.fromString(value);
    }

    public long revision() {
        var value = body.path("expectedRevision");
        DiningProblem.require(value.isIntegralNumber() && value.canConvertToLong() && value.longValue() >= 0, "expectedRevision");
        return value.longValue();
    }

    LocalDate date(String field) {
        String value = text(field);
        DiningProblem.require(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") && !value.startsWith("0000"), field);
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException invalid) {
            throw DiningProblem.field(field);
        }
    }

    LocalTime time(String field) {
        String value = text(field);
        DiningProblem.require(value.matches("[0-9]{2}:[0-9]{2}"), field);
        try {
            return LocalTime.parse(value);
        } catch (DateTimeException invalid) {
            throw DiningProblem.field(field);
        }
    }

    LocalDateTime optionalDateTime(String field) {
        if (!body.hasNonNull(field)) {
            return null;
        }
        String value = text(field);
        DiningProblem.require(value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}") && !value.startsWith("0000"), field);
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeException invalid) {
            throw DiningProblem.field(field);
        }
    }
}
