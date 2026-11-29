package com.cruiseportal.staffaccess.portal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class StaffMenuSchemas {
    private static final Map<String, Object> UUID_SCHEMA = Map.of("type", "string", "format", "uuid");
    private static final Map<String, Object> REVISION = Map.of("type", "integer", "minimum", 0);
    private static final Map<String, Object> MEAL = Map.of("enum", List.of("BREAKFAST", "LUNCH", "DINNER"));

    static Map<String, Object> request(StaffApiRoutes.Route route) {
        var fields = new LinkedHashMap<String, Object>();
        String path = route.path();
        if (!path.endsWith("/rotation-preview")) {
            fields.put("mutationId", UUID_SCHEMA);
        }
        if (route.method().equals("PUT") || path.endsWith("/delete") || path.endsWith("/remove")) {
            fields.put("expectedRevision", path.contains("/cells") ? Map.of("type", List.of("integer", "null"), "minimum", 1) : REVISION);
        }
        if (path.contains("/rotation")) {
            fields.put("voyageId", UUID_SCHEMA);
            fields.put("mealPeriod", MEAL);
            fields.put("startDate", Map.of("type", "string", "format", "date"));
            fields.put("menuIds", Map.of("type", "array", "minItems", 1, "maxItems", 14, "items", UUID_SCHEMA));
        } else if (path.contains("/cells")) {
            fields.put("voyageId", UUID_SCHEMA);
            fields.put("date", Map.of("type", "string", "format", "date"));
            fields.put("mealPeriod", MEAL);
            if (!path.endsWith("/remove")) {
                fields.put("menuId", UUID_SCHEMA);
                fields.put("note", text(0, 300, true));
            }
        } else if (path.endsWith("/permanent-menu")) {
            fields.put("sections", sections(true));
        } else if (path.endsWith("/menu")) {
            fields.put("mode", Map.of("enum", List.of("PLANNED", "CHANGED", "DIFFERENT")));
            fields.put("menuId", Map.of("type", List.of("string", "null"), "format", "uuid"));
            fields.put("changes", Map.of("type", "array", "maxItems", 400, "items", Map.of("type", "object", "properties", Map.of(
                    "type", Map.of("enum", List.of("ADD", "REPLACE", "REMOVE")), "dishId", UUID_SCHEMA, "sectionId", UUID_SCHEMA,
                    "name", text(1, 80, false), "description", text(0, 200, true)))));
            fields.put("note", text(0, 300, true));
        } else if (path.endsWith("/menus") || path.endsWith("/{menuId}")) {
            fields.put("name", text(1, 80, false));
            fields.put("mealPeriod", MEAL);
            if (route.method().equals("POST")) {
                fields.put("format", Map.of("enum", List.of("DISHES", "FILE")));
            }
            fields.put("sections", sections(false));
            // The checked file: needed to save a new file menu, and optional to publish a ready replacement.
            fields.put("fileId", UUID_SCHEMA);
            fields.put("note", text(0, 300, true));
        }
        var required = fields.keySet().stream().filter(key -> !List.of("note", "sections", "menuId", "fileId").contains(key)).toList();
        return Map.of("type", "object", "properties", fields, "required", required);
    }

    private static Map<String, Object> sections(boolean permanent) {
        var section = new LinkedHashMap<String, Object>();
        section.put("id", UUID_SCHEMA);
        section.put("name", text(1, 60, false));
        if (permanent) {
            section.put("meals", Map.of("type", "array", "minItems", 1, "maxItems", 3, "uniqueItems", true, "items", MEAL));
        }
        section.put("dishes", Map.of("type", "array", "minItems", 1, "maxItems", 40, "items", Map.of("type", "object",
                "required", List.of("name"), "properties", Map.of("id", UUID_SCHEMA, "name", text(1, 80, false), "description", text(0, 200, true)))));
        return Map.of("type", "array", "minItems", permanent ? 0 : 1, "maxItems", 20, "items", Map.of("type", "object",
                "required", permanent ? List.of("name", "meals", "dishes") : List.of("name", "dishes"), "properties", section));
    }

    private static Map<String, Object> text(int min, int max, boolean nullable) {
        return Map.of("type", nullable ? List.of("string", "null") : "string", "minLength", min, "maxLength", max);
    }

    private StaffMenuSchemas() {}
}
