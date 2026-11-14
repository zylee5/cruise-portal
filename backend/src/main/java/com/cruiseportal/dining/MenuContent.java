package com.cruiseportal.dining;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Validation and projection of versioned menu content. */
final class MenuContent {
    static final Set<String> MEALS = Set.of("BREAKFAST", "LUNCH", "DINNER");

    static Map<String, Object> map(Object... pairs) {
        var result = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }

    static String text(JsonNode node, String field, int min, int max) {
        var value = node.path(field);
        DiningProblem.require(value.isString() || min == 0 && (value.isMissingNode() || value.isNull()), field);
        String raw = value.isString() ? value.asString() : "";
        String clean = raw.strip();
        DiningProblem.require(clean.codePointCount(0, clean.length()) >= min
                && clean.codePointCount(0, clean.length()) <= max, field);
        return clean;
    }

    static String menuName(JsonNode node) {
        String name = text(node, "name", 1, 80);
        DiningProblem.require(node.path("name").asString().codePoints().noneMatch(Character::isISOControl), "name");
        return name;
    }

    static String note(JsonNode node) {
        String result = text(node, "note", 0, 300);
        return result.isEmpty() ? null : result;
    }

    static String id(JsonNode node, Set<String> ids) {
        String id = node.hasNonNull("id") ? DiningRequest.uuid(node.path("id").asString(), "id").toString() : UUID.randomUUID().toString();
        DiningProblem.require(ids.add(id), "id");
        return id;
    }

    static List<Map<String, Object>> sections(JsonNode input, boolean permanent) {
        DiningProblem.require(input.isArray() && input.size() <= 20 && (permanent || !input.isEmpty()), "sections");
        var sections = new ArrayList<Map<String, Object>>();
        var ids = new HashSet<String>();
        int count = 0;
        for (var section : input) {
            var dishes = section.path("dishes");
            DiningProblem.require(dishes.isArray() && dishes.size() >= 1 && dishes.size() <= 40, "sections");
            var saved = new ArrayList<Map<String, Object>>();
            for (var dish : dishes) {
                saved.add(map("id", id(dish, ids), "name", text(dish, "name", 1, 80),
                        "description", text(dish, "description", 0, 200)));
            }
            count += saved.size();
            var result = map("id", id(section, ids), "name", text(section, "name", 1, 60), "dishes", saved);
            if (permanent) {
                var meals = section.path("meals");
                DiningProblem.require(meals.isArray() && meals.size() >= 1 && meals.size() <= 3, "meals");
                var values = new HashSet<String>();
                for (var meal : meals) {
                    DiningProblem.require(meal.isString() && MEALS.contains(meal.asString()) && values.add(meal.asString()), "meals");
                }
                result.put("meals", values.stream().sorted().toList());
            }
            sections.add(result);
        }
        DiningProblem.require(count <= 200, "sections");
        return sections;
    }

    static List<Map<String, Object>> changes(JsonNode input) {
        DiningProblem.require(input.isArray() && input.size() <= 400, "changes");
        var result = new ArrayList<Map<String, Object>>();
        var dishes = new HashSet<String>();
        for (var item : input) {
            String type = new DiningRequest(item).choice("type", Set.of("REPLACE", "REMOVE", "ADD"));
            String field = type.equals("ADD") ? "sectionId" : "dishId";
            String id = new DiningRequest(item).uuid(field).toString();
            DiningProblem.require(type.equals("ADD") || dishes.add(id), "changes");
            var change = map("type", type, field, id);
            if (!type.equals("REMOVE")) {
                change.put("name", text(item, "name", 1, 80));
                change.put("description", text(item, "description", 0, 200));
            }
            result.add(change);
        }
        return result;
    }

    static List<Map<String, Object>> project(JsonNode sections, JsonNode changes, String meal, boolean permanent, boolean publicView) {
        var result = new ArrayList<Map<String, Object>>();
        for (var section : sections) {
            if (permanent && !contains(section.path("meals"), meal)) {
                continue;
            }
            var dishes = new ArrayList<Map<String, Object>>();
            for (var dish : section.path("dishes")) {
                JsonNode replacement = dish;
                boolean removed = false;
                for (var change : changes) {
                    if (change.path("dishId").asString("").equals(dish.path("id").asString())) {
                        removed = change.path("type").asString().equals("REMOVE");
                        replacement = change;
                    }
                }
                if (!removed) {
                    var value = map("name", replacement.path("name").asString(), "description", replacement.path("description").asString(""));
                    if (!publicView) {
                        value.put("id", dish.path("id").asString());
                    }
                    dishes.add(value);
                }
            }
            for (var change : changes) {
                if (change.path("type").asString().equals("ADD") && change.path("sectionId").asString("").equals(section.path("id").asString())) {
                    dishes.add(map("name", change.path("name").asString(), "description", change.path("description").asString("")));
                }
            }
            var value = map("name", section.path("name").asString(), "dishes", dishes);
            if (!publicView) {
                value.put("id", section.path("id").asString());
            }
            result.add(value);
        }
        return result;
    }

    private static boolean contains(JsonNode values, String value) {
        for (var item : values) {
            if (item.asString().equals(value)) {
                return true;
            }
        }
        return false;
    }

    private MenuContent() {}
}
