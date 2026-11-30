package com.cruiseportal.dining.menu;

import com.cruiseportal.dining.DiningJson;
import com.cruiseportal.dining.DiningProblem;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Validation, projection, and JSONB mapping of versioned menu content (D-01-D-02). */
final class MenuContent {
    static final Set<String> MEALS = Set.of("BREAKFAST", "LUNCH", "DINNER");
    static final Set<String> FORMATS = Set.of("DISHES", "FILE");
    static final Set<String> SESSION_MODES = Set.of("PLANNED", "CHANGED", "DIFFERENT");
    static final Set<String> CHANGE_TYPES = Set.of("REPLACE", "REMOVE", "ADD");

    record DishInput(String id, String name, String description) {}

    record SectionInput(String id, String name, List<String> meals, List<DishInput> dishes) {}

    record ChangeInput(String type, String dishId, String sectionId, String name, String description) {}

    record Dish(String id, String name, String description) {}

    record Section(String id, String name, List<Dish> dishes) {}

    record PermanentSection(String id, String name, List<String> meals, List<Dish> dishes) {}

    record DishChange(String type, String dishId, String sectionId, String name, String description) {}

    record PublicDish(String name, String description) {}

    record PublicSection(String name, List<PublicDish> dishes) {}

    record MenuBody(List<Section> sections, UUID fileId) {
        int dishCount() {
            int count = 0;
            for (var section : sections) {
                count += section.dishes().size();
            }
            return count;
        }
    }

    static String text(String raw, String field, int min, int max) {
        if (raw == null) {
            DiningProblem.require(min == 0, field);
            return "";
        }
        String clean = raw.strip();
        int length = clean.codePointCount(0, clean.length());
        DiningProblem.require(length >= min && length <= max, field);
        return clean;
    }

    static String menuName(String raw) {
        String name = text(raw, "name", 1, 80);
        DiningProblem.require(raw.codePoints().noneMatch(Character::isISOControl), "name");
        return name;
    }

    static String note(String raw) {
        String result = text(raw, "note", 0, 300);
        return result.isEmpty() ? null : result;
    }

    static String id(String raw, Set<String> ids) {
        String value = raw != null ? parseUuid(raw, "id").toString() : UUID.randomUUID().toString();
        DiningProblem.require(ids.add(value), "id");
        return value;
    }

    static UUID parseUuid(String value, String field) {
        DiningProblem.require(value != null && value.matches(DiningJson.UUID_PATTERN), field);
        return UUID.fromString(value);
    }

    static LocalDate parseDate(String value, String field) {
        DiningProblem.require(value != null && value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") && !value.startsWith("0000"), field);
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException invalid) {
            throw DiningProblem.field(field);
        }
    }

    static String choice(String value, Set<String> allowed, String field) {
        DiningProblem.require(value != null && allowed.contains(value), field);
        return value;
    }

    static List<Section> librarySections(List<SectionInput> input) {
        DiningProblem.require(input != null && !input.isEmpty() && input.size() <= 20, "sections");
        var sections = new ArrayList<Section>(input.size());
        var ids = new HashSet<String>();
        int count = 0;
        for (var section : input) {
            DiningProblem.require(section != null && section.dishes() != null
                    && !section.dishes().isEmpty() && section.dishes().size() <= 40, "sections");
            var dishes = new ArrayList<Dish>(section.dishes().size());
            for (var dish : section.dishes()) {
                DiningProblem.require(dish != null, "sections");
                dishes.add(new Dish(id(dish.id(), ids), text(dish.name(), "name", 1, 80),
                        text(dish.description(), "description", 0, 200)));
            }
            count += dishes.size();
            sections.add(new Section(id(section.id(), ids), text(section.name(), "name", 1, 60), List.copyOf(dishes)));
        }
        DiningProblem.require(count <= 200, "sections");
        return List.copyOf(sections);
    }

    static List<PermanentSection> permanentSections(List<SectionInput> input) {
        DiningProblem.require(input != null && input.size() <= 20, "sections");
        var sections = new ArrayList<PermanentSection>(input.size());
        var ids = new HashSet<String>();
        int count = 0;
        for (var section : input) {
            DiningProblem.require(section != null && section.dishes() != null
                    && !section.dishes().isEmpty() && section.dishes().size() <= 40, "sections");
            var dishes = new ArrayList<Dish>(section.dishes().size());
            for (var dish : section.dishes()) {
                DiningProblem.require(dish != null, "sections");
                dishes.add(new Dish(id(dish.id(), ids), text(dish.name(), "name", 1, 80),
                        text(dish.description(), "description", 0, 200)));
            }
            count += dishes.size();
            String sectionId = id(section.id(), ids);
            String sectionName = text(section.name(), "name", 1, 60);
            var rawMeals = section.meals();
            DiningProblem.require(rawMeals != null && !rawMeals.isEmpty() && rawMeals.size() <= 3, "meals");
            var values = new HashSet<String>();
            for (var meal : rawMeals) {
                DiningProblem.require(meal != null && MEALS.contains(meal) && values.add(meal), "meals");
            }
            sections.add(new PermanentSection(sectionId, sectionName, values.stream().sorted().toList(), List.copyOf(dishes)));
        }
        DiningProblem.require(count <= 200, "sections");
        return List.copyOf(sections);
    }

    static List<DishChange> changes(List<ChangeInput> input) {
        DiningProblem.require(input != null && input.size() <= 400, "changes");
        var result = new ArrayList<DishChange>(input.size());
        var dishes = new HashSet<String>();
        for (var item : input) {
            DiningProblem.require(item != null, "changes");
            String type = choice(item.type(), CHANGE_TYPES, "type");
            if (type.equals("ADD")) {
                String sectionId = parseUuid(item.sectionId(), "sectionId").toString();
                result.add(new DishChange(type, null, sectionId,
                        text(item.name(), "name", 1, 80), text(item.description(), "description", 0, 200)));
            } else if (type.equals("REMOVE")) {
                String dishId = parseUuid(item.dishId(), "dishId").toString();
                DiningProblem.require(dishes.add(dishId), "changes");
                result.add(new DishChange(type, dishId, null, null, null));
            } else {
                String dishId = parseUuid(item.dishId(), "dishId").toString();
                DiningProblem.require(dishes.add(dishId), "changes");
                result.add(new DishChange(type, dishId, null,
                        text(item.name(), "name", 1, 80), text(item.description(), "description", 0, 200)));
            }
        }
        return List.copyOf(result);
    }

    static List<Section> filterPermanentForMeal(List<PermanentSection> permanent, String meal) {
        var result = new ArrayList<Section>();
        for (var section : permanent) {
            if (!section.meals().contains(meal)) {
                continue;
            }
            result.add(new Section(section.id(), section.name(), section.dishes()));
        }
        return List.copyOf(result);
    }

    static List<PublicSection> projectSections(List<Section> sections, List<DishChange> changes) {
        var result = new ArrayList<PublicSection>(sections.size());
        for (var section : sections) {
            var dishes = new ArrayList<PublicDish>();
            for (var dish : section.dishes()) {
                String name = dish.name();
                String description = dish.description() == null ? "" : dish.description();
                boolean removed = false;
                for (var change : changes) {
                    if (dish.id().equals(change.dishId())) {
                        removed = "REMOVE".equals(change.type());
                        if (!removed) {
                            name = change.name();
                            description = change.description() == null ? "" : change.description();
                        }
                    }
                }
                if (!removed) {
                    dishes.add(new PublicDish(name, description));
                }
            }
            for (var change : changes) {
                if ("ADD".equals(change.type()) && section.id().equals(change.sectionId())) {
                    dishes.add(new PublicDish(change.name(), change.description() == null ? "" : change.description()));
                }
            }
            result.add(new PublicSection(section.name(), List.copyOf(dishes)));
        }
        return List.copyOf(result);
    }

    static List<PublicSection> projectPermanent(List<PermanentSection> permanent, List<DishChange> changes, String meal) {
        return projectSections(filterPermanentForMeal(permanent, meal), changes);
    }

    static String originalName(String name) {
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        return base.codePoints().filter(c -> !Character.isISOControl(c)).limit(120)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
    }

    static MenuBody readMenuBody(ObjectMapper mapper, String json) {
        JsonNode root = mapper.readTree(json);
        UUID fileId = root.hasNonNull("fileId") ? UUID.fromString(root.path("fileId").asString()) : null;
        var sections = new ArrayList<Section>();
        JsonNode sectionNodes = root.path("sections");
        if (sectionNodes.isArray()) {
            for (var section : sectionNodes) {
                sections.add(new Section(section.path("id").asString(), section.path("name").asString(), readDishes(section.path("dishes"))));
            }
        }
        return new MenuBody(List.copyOf(sections), fileId);
    }

    static String writeLibraryContent(ObjectMapper mapper, List<Section> sections) {
        return mapper.writeValueAsString(Map.of("sections", sections));
    }

    static String writeFileContent(ObjectMapper mapper, UUID fileId) {
        return mapper.writeValueAsString(Map.of("fileId", fileId.toString()));
    }

    static List<PermanentSection> readPermanentSections(ObjectMapper mapper, String json) {
        if (json == null) {
            return List.of();
        }
        JsonNode nodes = mapper.readTree(json).path("sections");
        if (!nodes.isArray()) {
            return List.of();
        }
        var sections = new ArrayList<PermanentSection>(nodes.size());
        for (var section : nodes) {
            var meals = new ArrayList<String>();
            for (var meal : section.path("meals")) {
                meals.add(meal.asString());
            }
            sections.add(new PermanentSection(section.path("id").asString(), section.path("name").asString(),
                    List.copyOf(meals), readDishes(section.path("dishes"))));
        }
        return List.copyOf(sections);
    }

    static String writePermanentContent(ObjectMapper mapper, List<PermanentSection> sections) {
        var list = sections.stream().map(section -> {
            var map = new LinkedHashMap<String, Object>();
            map.put("id", section.id());
            map.put("name", section.name());
            map.put("dishes", section.dishes());
            map.put("meals", section.meals());
            return map;
        }).toList();
        return mapper.writeValueAsString(Map.of("sections", list));
    }

    static List<DishChange> readChanges(ObjectMapper mapper, String json) {
        if (json == null) {
            return List.of();
        }
        JsonNode nodes = mapper.readTree(json);
        if (!nodes.isArray()) {
            return List.of();
        }
        var result = new ArrayList<DishChange>(nodes.size());
        for (var item : nodes) {
            result.add(new DishChange(
                    item.path("type").asString(),
                    item.hasNonNull("dishId") ? item.path("dishId").asString() : null,
                    item.hasNonNull("sectionId") ? item.path("sectionId").asString() : null,
                    item.hasNonNull("name") ? item.path("name").asString() : null,
                    item.hasNonNull("description") ? item.path("description").asString() : null));
        }
        return List.copyOf(result);
    }

    static String writeChanges(ObjectMapper mapper, List<DishChange> changes) {
        var list = changes.stream().map(change -> {
            var map = new LinkedHashMap<String, Object>();
            map.put("type", change.type());
            if ("ADD".equals(change.type())) {
                map.put("sectionId", change.sectionId());
            } else {
                map.put("dishId", change.dishId());
            }
            if (!"REMOVE".equals(change.type())) {
                map.put("name", change.name());
                map.put("description", change.description() == null ? "" : change.description());
            }
            return map;
        }).toList();
        return mapper.writeValueAsString(list);
    }

    private static List<Dish> readDishes(JsonNode dishesNode) {
        var dishes = new ArrayList<Dish>();
        if (dishesNode.isArray()) {
            for (var dish : dishesNode) {
                dishes.add(new Dish(dish.path("id").asString(), dish.path("name").asString(),
                        dish.path("description").asString("")));
            }
        }
        return List.copyOf(dishes);
    }

    private MenuContent() {}
}
