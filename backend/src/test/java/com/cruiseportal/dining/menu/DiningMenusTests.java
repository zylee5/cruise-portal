package com.cruiseportal.dining.menu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.MenuSampleWriter;
import com.cruiseportal.dining.menu.MenuFileService.UploadCommand;
import com.cruiseportal.dining.menu.file.MenuScannerConfiguration;
import com.cruiseportal.dining.menu.file.MenuStorage;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.dining.window.PassengerDiningService;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@Transactional
class DiningMenusTests {
    private record Response(int status, Object body) {}

    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired PlatformTransactionManager manager;
    @Autowired VoyageDirectory voyages;
    @Autowired AuditTrail audit;
    @Autowired RestaurantRepository restaurants;
    @Autowired DiningSessionRepository sessions;
    @TempDir Path samples;
    StaffAccess access;
    MenuRepository menuRepo;
    MenuFileRepository fileRepo;
    MenuFileService files;
    MenuFileWorker worker;
    MenuPlanService plans;
    MenuService menus;
    StaffMenuController controller;
    MenuStorage storage;
    UUID restaurant;
    UUID voyage;
    LocalDate today;
    final AtomicReference<String> scan = new AtomicReference<>();
    final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    boolean deleteFails;

    @BeforeEach
    void setup() {
        var actor = jdbc.queryForMap("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING id,staff_id");
        access = mock(StaffAccess.class);
        var identity = new StaffActor((UUID) actor.get("id"), (String) actor.get("staff_id"));
        when(access.currentActor()).thenReturn(identity);
        when(access.requireVenuePermission(any(), anyString())).thenReturn(identity);
        when(access.displayName(any())).thenReturn("Fictional Menu Manager");
        restaurant = jdbc.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "Menu test " + UUID.randomUUID());
        jdbc.update("INSERT INTO voyage_ship(name) VALUES ('Menu test ship') ON CONFLICT(singleton) DO NOTHING");
        today = jdbc.queryForObject("SELECT (clock_timestamp() AT TIME ZONE 'Asia/Kuala_Lumpur')::date", LocalDate.class);
        voyage = jdbc.queryForObject("""
                INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone)
                SELECT id,'Menu test voyage',?,?,'PLANNED','Asia/Kuala_Lumpur' FROM voyage_ship RETURNING id
                """, UUID.class, today.minusDays(1), today.plusDays(5));
        storage = new MenuStorage() {
            public void put(String key, byte[] data) {
                objects.put(key, data);
            }

            public byte[] get(String key) {
                return objects.get(key);
            }

            public void delete(String key) {
                if (deleteFails) {
                    throw new IllegalStateException("test storage unavailable");
                }
                objects.remove(key);
            }
        };
        var savepoint = new DiningSavepoint(manager);
        menuRepo = new MenuRepository(jdbc, mapper);
        fileRepo = new MenuFileRepository(jdbc);
        files = new MenuFileService(fileRepo, menuRepo, restaurants, storage, access, audit, savepoint, mapper, manager);
        worker = new MenuFileWorker(fileRepo, access, audit, storage, bytes -> scan.get(), manager);
        plans = new MenuPlanService(menuRepo, files, restaurants, voyages, access, audit, savepoint, mapper);
        menus = new MenuService(menuRepo, plans, files, restaurants, sessions, access, audit, savepoint, mapper);
        controller = new StaffMenuController(menus, plans, files);
    }

    @Test
    void libraryLimitsPermissionsReceiptsAndSoftDelete() {
        var body = create("Lunch", "LUNCH");
        var created = call("POST", library(), body);
        assertThat(created.status()).isEqualTo(201);
        var menu = json(created);
        UUID id = UUID.fromString(menu.path("id").asString());
        assertThat(menu.path("updatedByName").asString()).isEqualTo("Fictional Menu Manager");
        assertThat(json(call("POST", library(), body))).isEqualTo(menu);
        body.put("name", "Different payload");
        assertCode(call("POST", library(), body), "REQUEST_ID_REUSED");
        assertCode(call("POST", library(), create("lunch", "LUNCH")), "MENU_NAME_TAKEN");
        // The permanent menu's name is reserved, in any letter case and spacing.
        assertCode(call("POST", library(), create(" permanent  MENU ", "LUNCH")), "MENU_NAME_RESERVED");
        var saved = call("PUT", "/dining/menus/" + id, map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "name", "Renamed", "mealPeriod", "LUNCH",
                "sections", menu.path("sections"), "note", "Library note"));
        assertThat(json(saved).path("revision").asInt()).isEqualTo(1);
        var deletion = map("mutationId", UUID.randomUUID(), "expectedRevision", 1);
        assertThat(call("POST", "/dining/menus/" + id + "/delete", deletion).status()).isEqualTo(204);
        assertThat(call("POST", "/dining/menus/" + id + "/delete", deletion).status()).isEqualTo(204);
        assertCode(call("GET", "/dining/menus/" + id, null), "MENU_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_version WHERE menu_id=?", Integer.class, id)).isEqualTo(3);
        org.mockito.Mockito.doThrow(new org.springframework.security.access.AccessDeniedException("denied"))
                .when(access).requireVenuePermission(any(), anyString());
        assertThatThrownBy(() -> controller.listMenus(restaurant, null))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
    }

    @Test
    void planEnforcesServedMealsPeriodRevisionUsageAndRemoval() {
        var menu = json(call("POST", library(), create("Lunch", "LUNCH")));
        var id = UUID.fromString(menu.path("id").asString());
        assertThat(json(setCell(id, today.plusDays(1), "LUNCH", null)).path("revision").asInt()).isEqualTo(1);
        assertCode(setCell(id, today.plusDays(1), "LUNCH", null), "REVISION_CONFLICT");
        assertCode(setCell(id, today.plusDays(1), "DINNER", null), "MENU_MEAL_MISMATCH");
        assertCode(setCell(id, today.minusDays(1), "LUNCH", null), "MEAL_SERVED");
        assertCode(call("POST", "/dining/menus/" + id + "/delete", map("mutationId", UUID.randomUUID(), "expectedRevision", 0)), "MENU_IN_USE");
        var usage = json(call("GET", "/dining/menus/" + id, null));
        assertThat(usage.path("usage").size()).isEqualTo(1);
        assertThat(usage.path("plannedDates").isEmpty()).isTrue();
        assertThat(usage.path("otherVoyageDateCount").asInt()).isEqualTo(1);
        var changed = map("mutationId", UUID.randomUUID(), "expectedRevision", 1, "voyageId", voyage, "date", today.plusDays(1).toString(), "mealPeriod", "LUNCH");
        var removed = call("POST", plan() + "/cells/remove", changed);
        assertThat(json(removed).path("menu").isNull()).isTrue();
        assertThat(json(removed).path("revision").isNull()).isTrue();
        assertThat(json(setCell(id, today.plusDays(1), "LUNCH", null)).path("revision").asInt()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_plan_history WHERE restaurant_id=?", Integer.class, restaurant)).isEqualTo(3);
    }

    @Test
    void rotationRepeatsSkipsAndReplaysWithoutAdditionalHistory() {
        var first = UUID.fromString(json(call("POST", library(), create("A lunch", "LUNCH"))).path("id").asString());
        var second = UUID.fromString(json(call("POST", library(), create("B lunch", "LUNCH"))).path("id").asString());
        setCell(first, today.plusDays(1), "LUNCH", null);
        var body = map("voyageId", voyage, "mealPeriod", "LUNCH", "startDate", today.minusDays(1).toString(), "menuIds", List.of(first, second));
        var preview = json(call("POST", plan() + "/rotation-preview", body));
        assertThat(preview.path("items").get(0).path("reason").asString()).isEqualTo("The date has passed.");
        assertThat(preview.path("items").get(2).path("reason").asString()).isEqualTo("A lunch is already set.");
        assertThat(preview.path("items").get(1).path("menuId").asString()).isEqualTo(second.toString());
        body.put("mutationId", UUID.randomUUID());
        assertThat(json(call("POST", plan() + "/rotation", body))).isEqualTo(preview);
        assertThat(json(call("POST", plan() + "/rotation", body))).isEqualTo(preview);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_plan_history WHERE restaurant_id=?", Integer.class, restaurant)).isEqualTo(6);
        // Only a file menu from before 23 November 2026 can have no file.
        UUID file = legacyFileMenu("Missing file");
        var skipped = json(call("POST", plan() + "/rotation-preview", map("voyageId", voyage, "mealPeriod", "DINNER", "startDate", today.toString(), "menuIds", List.of(file.toString()))));
        assertThat(skipped.path("items").get(0).path("reason").asString()).isEqualTo("Missing file has no published file.");
    }

    @Test
    void servedVersionsFreezeWhileSessionChangesSurviveLibraryEdits() {
        var original = json(call("POST", library(), create("Lunch", "LUNCH")));
        UUID id = UUID.fromString(original.path("id").asString());
        UUID session = session(today.plusDays(1), "LUNCH", "12:00", "14:00");
        setCell(id, today.plusDays(1), "LUNCH", null);
        var changes = List.of(map("type", "REPLACE", "dishId", original.path("sections").get(0).path("dishes").get(0).path("id").asString(), "name", "Session soup", "description", "Fresh herbs"));
        var request = map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "mode", "CHANGED", "menuId", null, "changes", changes, "note", "Session note");
        assertThat(call("PUT", "/dining/sessions/" + session + "/menu", request).status()).isEqualTo(200);
        var update = map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "name", "Updated lunch", "mealPeriod", "LUNCH", "sections", original.path("sections"), "note", "Library note");
        assertThat(call("PUT", "/dining/menus/" + id, update).status()).isEqualTo(200);
        var effective = mapper.valueToTree(menus.effectivePassengerMenu(loadSession(session)));
        assertThat(effective.path("name").asString()).isEqualTo("Updated lunch");
        assertThat(effective.path("sections").get(0).path("dishes").get(0).path("name").asString()).isEqualTo("Session soup");
        assertThat(effective.path("notes").valueStream().map(JsonNode::asString).toList()).containsExactly("Session note", "Date note", "Library note");
        UUID otherSession = session(today.plusDays(1), "LUNCH", "15:00", "17:00");
        assertThat(mapper.valueToTree(menus.effectivePassengerMenu(loadSession(otherSession))).path("sections").get(0).path("dishes").get(0).path("name").asString()).isEqualTo("Soup");
        // Removing the referenced dish leaves its session edit stored, with no effect.
        update.put("mutationId", UUID.randomUUID());
        update.put("expectedRevision", 1);
        update.put("sections", List.of(map("name", "New dishes", "dishes", List.of(map("name", "New base", "description", "")))));
        assertThat(call("PUT", "/dining/menus/" + id, update).status()).isEqualTo(200);
        assertThat(mapper.valueToTree(menus.effectivePassengerMenu(loadSession(session))).path("sections").get(0).path("dishes").get(0).path("name").asString()).isEqualTo("New base");
        // Create a past session whose original version predates its final end, then edit the current menu.
        UUID past = session(today.minusDays(1), "LUNCH", "12:00", "14:00");
        jdbc.update("INSERT INTO dining_menu_plan(restaurant_id,voyage_id,plan_date,meal_period,menu_id,revision) VALUES (?,?,?,'LUNCH',?,1)", restaurant, voyage, today.minusDays(1), id);
        jdbc.update("""
                INSERT INTO dining_menu_plan_history(restaurant_id,voyage_id,plan_date,meal_period,menu_id,revision,created_at)
                VALUES (?,?,?,'LUNCH',?,1,clock_timestamp()-interval '3 days')
                """, restaurant, voyage, today.minusDays(1), id);
        // Immutable source rows are created at the historical time, never updated.
        jdbc.update("""
                INSERT INTO dining_menu_version(menu_id,revision,content,name,meal_period,deleted,created_at)
                VALUES (?,99,?::jsonb,'As served','LUNCH',false,clock_timestamp()-interval '3 days')
                """, id, mapper.writeValueAsString(map("sections", original.path("sections"))));
        assertThat(mapper.valueToTree(menus.effectivePassengerMenu(loadSession(past))).path("name").asString()).isEqualTo("As served");
        UUID lastSitting = session(today.minusDays(1), "LUNCH", "16:00", "18:00");
        jdbc.update("""
                INSERT INTO dining_menu_version(menu_id,revision,content,name,meal_period,deleted,created_at)
                SELECT ?,100,?::jsonb,'Between sittings','LUNCH',false,ends_at+interval '1 minute' FROM dining_session WHERE id=?
                """, id, mapper.writeValueAsString(map("sections", original.path("sections"))), past);
        assertThat(mapper.valueToTree(menus.effectivePassengerMenu(loadSession(past))).path("name").asString()).isEqualTo("Between sittings");
        assertThat(mapper.valueToTree(menus.effectivePassengerMenu(loadSession(lastSitting))).path("name").asString()).isEqualTo("Between sittings");
        request.put("mutationId", UUID.randomUUID());
        assertCode(call("PUT", "/dining/sessions/" + past + "/menu", request), "SESSION_ENDED");
        assertThatThrownBy(() -> jdbc.update("UPDATE dining_menu_version SET name='illegal' WHERE menu_id=?", id))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    void permanentFallbackAndPassengerWindowDoNotExposeOtherVoyagesOrDates() {
        UUID session = session(today.plusDays(1), "LUNCH", "12:00", "14:00");
        assertThat(menus.effectivePassengerMenu(loadSession(session))).isNull();
        var permanent = map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "sections", List.of(map("name", "Every lunch", "meals", List.of("LUNCH"), "dishes", List.of(map("name", "Daily soup", "description", "Garden vegetables")))));
        assertThat(call("PUT", "/dining/restaurants/" + restaurant + "/permanent-menu", permanent).status()).isEqualTo(200);
        var fallback = mapper.valueToTree(menus.effectivePassengerMenu(loadSession(session)));
        assertThat(fallback.path("name").isNull()).isTrue();
        assertThat(fallback.path("everyDay").isEmpty()).isTrue();
        assertThat(fallback.path("sections").size()).isEqualTo(1);
        var menuId = UUID.fromString(json(call("POST", library(), create("Lunch", "LUNCH"))).path("id").asString());
        setCell(menuId, today.plusDays(1), "LUNCH", null);
        assertThat(mapper.valueToTree(menus.effectivePassengerMenu(loadSession(session))).path("everyDay").size()).isEqualTo(1);
        var passenger = mock(PassengerAccess.class);
        when(passenger.currentVoyageId()).thenReturn(java.util.Optional.of(voyage));
        var passengerMenus = MenuQueries.create(new PassengerDiningService(passenger, voyages, sessions, null), sessions, menus, files);
        assertThat(passengerMenus.sessionMenuSessionId(session)).isEqualTo(session);
        UUID later = session(today.plusDays(3), "DINNER", "18:00", "20:00");
        assertThatThrownBy(() -> passengerMenus.sessionMenuSessionId(later))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> assertThat(problem.code()).isEqualTo("SESSION_NOT_FOUND"));
        UUID edge = session(today.plusDays(2), "LUNCH", "12:00", "14:00");
        assertThat(passengerMenus.sessionMenuSessionId(edge)).isEqualTo(edge);
        jdbc.update("UPDATE voyage_voyage SET end_date=? WHERE id=?", today.plusDays(1), voyage);
        assertThatThrownBy(() -> passengerMenus.sessionMenuSessionId(edge))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> assertThat(problem.status()).isEqualTo(404));
        UUID other = jdbc.queryForObject("INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone) SELECT ship_id,'Other menu voyage',start_date,end_date,status,ship_timezone FROM voyage_voyage WHERE id=? RETURNING id", UUID.class, voyage);
        when(passenger.currentVoyageId()).thenReturn(java.util.Optional.of(other));
        assertThatThrownBy(() -> passengerMenus.menuFileBytes(UUID.randomUUID()))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> assertThat(problem.status()).isEqualTo(404));
    }

    @Test
    void planCellNamesWhatEachSessionWithItsOwnMenuUses() {
        LocalDate date = today.plusDays(1);
        var permanent = map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "sections", List.of(map("name", "Every evening", "meals", List.of("DINNER"),
                "dishes", List.of(map("name", "Sirloin steak", "description", "Peppercorn sauce")))));
        assertThat(call("PUT", "/dining/restaurants/" + restaurant + "/permanent-menu", permanent).status()).isEqualTo(200);
        String dish = json(call("GET", "/dining/restaurants/" + restaurant + "/permanent-menu", null)).path("sections").get(0).path("dishes").get(0).path("id").asString();
        UUID changed = session(date, "DINNER", "18:00", "19:00");
        UUID different = session(date, "DINNER", "19:00", "20:00");
        UUID noted = session(date, "DINNER", "20:00", "21:00");
        String asian = json(call("POST", library(), create("Asian-inspired", "DINNER"))).path("id").asString();
        assertThat(call("PUT", "/dining/sessions/" + changed + "/menu", map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "mode", "CHANGED", "menuId", null,
                "changes", List.of(map("type", "REMOVE", "dishId", dish)), "note", null)).status()).isEqualTo(200);
        assertThat(call("PUT", "/dining/sessions/" + different + "/menu", map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "mode", "DIFFERENT", "menuId", asian,
                "changes", List.of(), "note", null)).status()).isEqualTo(200);
        assertThat(call("PUT", "/dining/sessions/" + noted + "/menu", map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "mode", "PLANNED", "menuId", null,
                "changes", List.of(), "note", "Chef's table at 20:30")).status()).isEqualTo(200);
        JsonNode row = null;
        var planned = mapper.valueToTree(controller.getMenuPlan(restaurant, voyage.toString()));
        for (var item : planned.path("rows")) {
            if (item.path("date").asString().equals(date.toString())) {
                row = item;
            }
        }
        var items = row.path("meals").path("DINNER").path("sessionsWithChanges");
        assertThat(items.size()).isEqualTo(3);
        var byStart = new java.util.HashMap<String, JsonNode>();
        items.forEach(item -> byStart.put(item.path("localStart").asString(), item));
        assertThat(byStart.get("18:00").path("mode").asString()).isEqualTo("CHANGED");
        assertThat(byStart.get("18:00").path("menuName").isNull()).isTrue();
        assertThat(byStart.get("19:00").path("mode").asString()).isEqualTo("DIFFERENT");
        assertThat(byStart.get("19:00").path("menuName").asString()).isEqualTo("Asian-inspired");
        assertThat(byStart.get("20:00").path("mode").asString()).isEqualTo("PLANNED");
        assertThat(byStart.get("20:00").path("hasNote").asBoolean()).isTrue();
    }

    @Test
    void anotherPlannedMenuRemovesSessionChangesButKeepsNotesAndDifferentMenus() {
        LocalDate date = today.plusDays(1);
        var brunch = json(call("POST", library(), create("Holiday brunch", "BREAKFAST")));
        UUID brunchId = UUID.fromString(brunch.path("id").asString());
        UUID continental = UUID.fromString(json(call("POST", library(), create("Continental breakfast", "BREAKFAST"))).path("id").asString());
        UUID bakery = UUID.fromString(json(call("POST", library(), create("Bakery breakfast", "BREAKFAST"))).path("id").asString());
        UUID changed = session(date, "BREAKFAST", "07:00", "08:00");
        UUID different = session(date, "BREAKFAST", "08:00", "09:00");
        UUID same = session(date, "BREAKFAST", "09:00", "10:00");
        setCell(brunchId, date, "BREAKFAST", null);
        String dish = brunch.path("sections").get(0).path("dishes").get(0).path("id").asString();
        assertThat(call("PUT", "/dining/sessions/" + changed + "/menu", map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "mode", "CHANGED", "menuId", null,
                "changes", List.of(map("type", "REMOVE", "dishId", dish)), "note", "Window tables")).status()).isEqualTo(200);
        assertThat(call("PUT", "/dining/sessions/" + different + "/menu", map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "mode", "DIFFERENT", "menuId", bakery,
                "changes", List.of(), "note", null)).status()).isEqualTo(200);
        assertThat(call("PUT", "/dining/sessions/" + same + "/menu", map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "mode", "DIFFERENT", "menuId", continental,
                "changes", List.of(), "note", "Toast station")).status()).isEqualTo(200);
        // The same menu with a new note keeps the changes.
        assertThat(setCell(brunchId, date, "BREAKFAST", 1).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT mode FROM dining_session_menu WHERE session_id=?", String.class, changed)).isEqualTo("CHANGED");
        // Another menu removes them. The note and another different menu stay.
        // A session whose different menu is the new plan menu follows the plan from then on, and keeps its note.
        var cell = json(setCell(continental, date, "BREAKFAST", 2));
        var state = jdbc.queryForMap("SELECT mode,changes::text AS changes,note,revision FROM dining_session_menu WHERE session_id=?", changed);
        assertThat(state.get("mode")).isEqualTo("PLANNED");
        assertThat(state.get("changes")).isEqualTo("[]");
        assertThat(state.get("note")).isEqualTo("Window tables");
        assertThat(((Number) state.get("revision")).longValue()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_session_menu_version WHERE session_id=?", Integer.class, changed)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT mode FROM dining_session_menu WHERE session_id=?", String.class, different)).isEqualTo("DIFFERENT");
        var followed = jdbc.queryForMap("SELECT mode,menu_id,note FROM dining_session_menu WHERE session_id=?", same);
        assertThat(followed.get("mode")).isEqualTo("PLANNED");
        assertThat(followed.get("menu_id")).isNull();
        assertThat(followed.get("note")).isEqualTo("Toast station");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='SESSION_MENU_CHANGE' AND target_id=?", Integer.class, same.toString())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='SESSION_MENU_CHANGE' AND target_id=?", Integer.class, changed.toString())).isEqualTo(2);
        var items = cell.path("sessionsWithChanges");
        assertThat(items.get(0).path("mode").asString()).isEqualTo("PLANNED");
        assertThat(items.get(0).path("hasNote").asBoolean()).isTrue();
        assertThat(items.get(1).path("mode").asString()).isEqualTo("DIFFERENT");
        assertThat(items.get(1).path("menuId").asString()).isEqualTo(bakery.toString());
        assertThat(items.get(2).path("mode").asString()).isEqualTo("PLANNED");
        assertThat(items.get(2).path("localStart").asString()).isEqualTo("09:00");
        assertThat(mapper.valueToTree(menus.effectivePassengerMenu(loadSession(changed))).path("name").asString()).isEqualTo("Continental breakfast");

        // Removing the menu also removes changes made on it.
        assertThat(call("PUT", "/dining/sessions/" + changed + "/menu", map("mutationId", UUID.randomUUID(), "expectedRevision", 2, "mode", "CHANGED", "menuId", null,
                "changes", List.of(map("type", "REPLACE", "dishId", json(call("GET", "/dining/menus/" + continental, null)).path("sections").get(0).path("dishes").get(0).path("id").asString(),
                        "name", "Granola", "description", "")), "note", "Window tables")).status()).isEqualTo(200);
        assertThat(call("POST", plan() + "/cells/remove", map("mutationId", UUID.randomUUID(), "voyageId", voyage, "date", date.toString(), "mealPeriod", "BREAKFAST",
                "expectedRevision", 3)).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT mode FROM dining_session_menu WHERE session_id=?", String.class, changed)).isEqualTo("PLANNED");
    }

    @Test
    void rotationReviewNamesAndRemovesChangesOnThePermanentMenu() {
        LocalDate date = today.plusDays(2);
        var permanent = map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "sections", List.of(map("name", "Every morning", "meals", List.of("BREAKFAST"),
                "dishes", List.of(map("name", "Toast", "description", "")))));
        assertThat(call("PUT", "/dining/restaurants/" + restaurant + "/permanent-menu", permanent).status()).isEqualTo(200);
        String dish = json(call("GET", "/dining/restaurants/" + restaurant + "/permanent-menu", null)).path("sections").get(0).path("dishes").get(0).path("id").asString();
        UUID changed = session(date, "BREAKFAST", "07:00", "08:00");
        assertThat(call("PUT", "/dining/sessions/" + changed + "/menu", map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "mode", "CHANGED", "menuId", null,
                "changes", List.of(map("type", "REMOVE", "dishId", dish)), "note", null)).status()).isEqualTo(200);
        UUID continental = UUID.fromString(json(call("POST", library(), create("Continental breakfast", "BREAKFAST"))).path("id").asString());
        UUID same = session(date, "BREAKFAST", "08:00", "09:00");
        assertThat(call("PUT", "/dining/sessions/" + same + "/menu", map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "mode", "DIFFERENT", "menuId", continental,
                "changes", List.of(), "note", null)).status()).isEqualTo(200);
        var body = map("voyageId", voyage, "mealPeriod", "BREAKFAST", "startDate", date.toString(), "menuIds", List.of(continental));
        var preview = json(call("POST", plan() + "/rotation-preview", body));
        assertThat(preview.path("items").get(0).path("removesChangesAt").valueStream().map(JsonNode::asString).toList()).containsExactly("07:00");
        // A session that already uses the rotation's menu follows the plan from then on.
        assertThat(preview.path("items").get(0).path("followsPlanAt").valueStream().map(JsonNode::asString).toList()).containsExactly("08:00");
        assertThat(preview.path("items").get(1).path("removesChangesAt").isEmpty()).isTrue();
        assertThat(jdbc.queryForObject("SELECT mode FROM dining_session_menu WHERE session_id=?", String.class, changed)).isEqualTo("CHANGED");
        body.put("mutationId", UUID.randomUUID());
        assertThat(json(call("POST", plan() + "/rotation", body))).isEqualTo(preview);
        assertThat(jdbc.queryForObject("SELECT mode FROM dining_session_menu WHERE session_id=?", String.class, changed)).isEqualTo("PLANNED");
        assertThat(jdbc.queryForObject("SELECT mode FROM dining_session_menu WHERE session_id=?", String.class, same)).isEqualTo("PLANNED");
    }

    @Test
    void filePublicationReplacementCancellationCleanupAndReceipts() throws Exception {
        MenuSampleWriter.main(new String[] {samples.toString()});
        byte[] good = Files.readAllBytes(samples.resolve("menu.png"));
        // A new menu's file is checked before the menu exists.
        String mutationId = UUID.randomUUID().toString();
        var first = uploadNew(mutationId, good, "../../menu.png");
        assertThat(first.status()).isEqualTo(202);
        assertThat(json(first).path("status").asString()).isEqualTo("CHECKING");
        assertThat(json(uploadNew(mutationId, good, "../../menu.png"))).isEqualTo(json(first));
        UUID file = UUID.fromString(json(first).path("id").asString());
        worker.check(fileRow(file));
        assertThat(json(call("GET", "/dining/menu-files/" + file + "/status", null)).path("status").asString()).isEqualTo("PASSED");
        assertThat(files.downloadForPassenger(file).headers()).containsEntry("Content-Disposition", "inline; filename=\"menu.png\"");
        UUID menu = UUID.fromString(json(call("POST", library(), map("mutationId", UUID.randomUUID(), "name", "File menu", "format", "FILE", "mealPeriod", "LUNCH",
                "fileId", file.toString()))).path("id").asString());
        UUID running = UUID.fromString(json(upload(menu, good)).path("id").asString());
        assertCode(upload(menu, good), "FILE_CHECK_RUNNING");
        worker.check(fileRow(running));
        assertThat(files.downloadForPassenger(file).headers()).containsEntry("Cache-Control", "private, no-store")
                .containsEntry("Content-Type", "image/png").containsEntry("Content-Disposition", "inline; filename=\"file-menu.png\"")
                .containsEntry("Content-Security-Policy", "sandbox; default-src 'none'").containsEntry("X-Content-Type-Options", "nosniff");
        for (String failure : List.of("MALWARE_FOUND", "SCAN_UNAVAILABLE")) {
            scan.set(failure);
            UUID replacement = UUID.fromString(json(upload(menu, good)).path("id").asString());
            worker.check(fileRow(replacement));
            assertThat(mapper.valueToTree(files.summary(replacement)).path("failureReason").asString()).isEqualTo(failure);
            assertThat(json(call("GET", "/dining/menus/" + menu, null)).path("file").path("id").asString()).isEqualTo(file.toString());
        }
        // A failed file cannot be dismissed: the page shows a failure only during the visit, so the server keeps it as it is.
        String lastFailed = json(call("GET", "/dining/menus/" + menu, null)).path("lastFailedFile").path("id").asString();
        assertThat(lastFailed).isNotEmpty();
        assertThat(call("POST", "/dining/menu-files/" + lastFailed + "/dismiss", map("mutationId", UUID.randomUUID())).status()).isEqualTo(200);
        assertThat(fileRow(UUID.fromString(lastFailed)).dismissedAt()).isNull();
        assertThat(json(call("GET", "/dining/menus/" + menu, null)).path("lastFailedFile").path("id").asString()).isEqualTo(lastFailed);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='MENU_FILE_DISMISS' AND target_id=?", Integer.class, lastFailed)).isZero();
        // The published file cannot be dismissed.
        call("POST", "/dining/menu-files/" + file + "/dismiss", map("mutationId", UUID.randomUUID()));
        assertThat(fileRow(file).dismissedAt()).isNull();
        UUID cancelled = UUID.fromString(json(upload(menu, good)).path("id").asString());
        call("POST", "/dining/menu-files/" + cancelled + "/cancel", map("mutationId", UUID.randomUUID()));
        worker.check(fileRow(cancelled));
        assertThat(fileRow(cancelled).status()).isEqualTo("CANCELLED");
        deleteFails = true;
        worker.cleanup();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_file_deletion WHERE last_error='OBJECT_DELETE_UNAVAILABLE'", Integer.class)).isGreaterThanOrEqualTo(3);
        deleteFails = false;
        worker.cleanup();
        assertThat(objects).containsKey(fileRow(file).objectKey().toString());
        assertThat(fileRow(cancelled).objectDeletedAt()).isNotNull();
        assertThat(files.downloadForPassenger(file).bytes()).isEqualTo(good);
        setCell(menu, today.plusDays(1), "LUNCH", null);
        session(today.plusDays(1), "LUNCH", "12:00", "14:00");
        var passenger = mock(PassengerAccess.class);
        when(passenger.currentVoyageId()).thenReturn(java.util.Optional.of(voyage));
        var passengerMenus = MenuQueries.create(new PassengerDiningService(passenger, voyages, sessions, null), sessions, menus, files);
        assertThat(passengerMenus.menuFileBytes(file)).isEqualTo(good);
        assertThatThrownBy(() -> passengerMenus.menuFileBytes(cancelled))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> assertThat(problem.status()).isEqualTo(404));
        UUID timedOut = UUID.fromString(json(upload(menu, good)).path("id").asString());
        jdbc.update("UPDATE dining_menu_file SET created_at=clock_timestamp()-interval '3 minutes' WHERE id=?", timedOut);
        scan.set(null);
        worker.check(fileRow(timedOut));
        assertThat(fileRow(timedOut).failureReason()).isEqualTo("SCAN_UNAVAILABLE");
    }

    @Test
    void unattachedMenuUploadEnforcesSingleCheckingAndFivePassedLimit() throws Exception {
        MenuSampleWriter.main(new String[] {samples.toString()});
        byte[] good = Files.readAllBytes(samples.resolve("menu.png"));
        // Concurrent second unattached CHECKING upload on the same restaurant returns 409 FILE_CHECK_RUNNING.
        var first = uploadNew(UUID.randomUUID().toString(), good, "one.png");
        assertThat(first.status()).isEqualTo(202);
        assertCode(uploadNew(UUID.randomUUID().toString(), good, "two.png"), "FILE_CHECK_RUNNING");
        worker.check(fileRow(UUID.fromString(json(first).path("id").asString())));

        // Fill up to 5 unattached PASSED files, then verify 6th returns 409 FILE_LIMIT_REACHED.
        UUID fifthId = null;
        for (int i = 2; i <= 5; i++) {
            var res = uploadNew(UUID.randomUUID().toString(), good, "file-" + i + ".png");
            assertThat(res.status()).isEqualTo(202);
            fifthId = UUID.fromString(json(res).path("id").asString());
            worker.check(fileRow(fifthId));
        }
        var sixth = uploadNew(UUID.randomUUID().toString(), good, "sixth.png");
        assertThat(sixth.status()).isEqualTo(409);
        assertCode(sixth, "FILE_LIMIT_REACHED");

        // Dismissing one unattached PASSED file frees a slot so another upload succeeds.
        assertThat(call("POST", "/dining/menu-files/" + fifthId + "/dismiss", map("mutationId", UUID.randomUUID())).status())
                .isEqualTo(200);
        var seventh = uploadNew(UUID.randomUUID().toString(), good, "seventh.png");
        assertThat(seventh.status()).isEqualTo(202);
    }

    @Test
    void aPassedReplacementWaitsForPublishChanges() throws Exception {
        MenuSampleWriter.main(new String[] {samples.toString()});
        byte[] good = Files.readAllBytes(samples.resolve("menu.png"));
        UUID first = checked(good);
        UUID menu = fileMenu("Grill file", first);
        // Save to library publishes the first file.
        assertThat(json(call("GET", "/dining/menus/" + menu, null)).path("file").path("id").asString()).isEqualTo(first.toString());
        UUID next = UUID.fromString(json(upload(menu, good)).path("id").asString());
        worker.check(fileRow(next));
        // A passed replacement is ready. Passengers still get the first file.
        var view = json(call("GET", "/dining/menus/" + menu, null));
        assertThat(view.path("file").path("id").asString()).isEqualTo(first.toString());
        assertThat(view.path("readyFile").path("id").asString()).isEqualTo(next.toString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='MENU_FILE_PUBLISH' AND target_id=?", Integer.class, next.toString())).isZero();
        long revision = view.path("revision").asLong();
        var publish = map("mutationId", UUID.randomUUID(), "expectedRevision", revision, "name", "Grill file", "mealPeriod", "DINNER", "note", null, "fileId", first.toString());
        assertCode(call("PUT", "/dining/menus/" + menu, publish), "FILE_NOT_READY");
        publish.put("mutationId", UUID.randomUUID());
        publish.put("fileId", next.toString());
        var saved = json(call("PUT", "/dining/menus/" + menu, publish));
        assertThat(saved.path("file").path("id").asString()).isEqualTo(next.toString());
        assertThat(saved.path("readyFile").isNull()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='MENU_FILE_PUBLISH' AND target_id=?", Integer.class, next.toString())).isEqualTo(1);
        // Remove a ready file: it no longer shows, the published file stays, and cleanup deletes its object.
        UUID unwanted = UUID.fromString(json(upload(menu, good)).path("id").asString());
        worker.check(fileRow(unwanted));
        assertThat(call("POST", "/dining/menu-files/" + unwanted + "/dismiss", map("mutationId", UUID.randomUUID())).status()).isEqualTo(200);
        view = json(call("GET", "/dining/menus/" + menu, null));
        assertThat(view.path("readyFile").isNull()).isTrue();
        assertThat(view.path("file").path("id").asString()).isEqualTo(next.toString());
        worker.cleanup();
        assertThat(fileRow(unwanted).objectDeletedAt()).isNotNull();
        assertThat(fileRow(next).objectDeletedAt()).isNull();
        assertThat(fileRow(first).objectDeletedAt()).isNull();
    }

    @Test
    void theCloudDemoGuardRefusesMenuFileUploadsBeforeStorage() throws Exception {
        MenuSampleWriter.main(new String[] {samples.toString()});
        byte[] good = Files.readAllBytes(samples.resolve("menu.png"));
        when(access.refuseDemoGuardedUpload(anyString(), any())).thenReturn(true);
        assertThatThrownBy(() -> stage(good)).isInstanceOfSatisfying(DiningProblem.class, problem -> {
            var error = problem.toApiError(UUID.randomUUID());
            assertThat(error.code()).isEqualTo("DEMO_ACCOUNT_PROTECTED");
            assertThat(error.message()).isEqualTo("File uploads are blocked in the public demo. The seeded menus stay available.");
        });
        assertThat(objects).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_file WHERE restaurant_id=?", Integer.class, restaurant)).isZero();
    }

    @Test
    void aPassedFileRecordsWhetherClamavScannedIt() throws Exception {
        MenuSampleWriter.main(new String[] {samples.toString()});
        byte[] good = Files.readAllBytes(samples.resolve("menu.png"));
        byte[] tooManyPages = Files.readAllBytes(samples.resolve("menu-eleven-pages.pdf"));
        // ClamAV scanned the file.
        UUID clean = checked(good);
        assertThat(fileRow(clean).scanResult()).isEqualTo("CLEAN");
        // A failed file records no scan result.
        scan.set("MALWARE_FOUND");
        UUID failed = checked(good);
        assertThat(fileRow(failed).scanResult()).isNull();
        scan.set(null);
        // The demo profile skips ClamAV only. The size, type, and parse checks still run (D-01-D-02 contract, Decision 9).
        var cloud = new MenuFileWorker(fileRepo, access, audit, storage,
                MenuScannerConfiguration.select("off", true, "clamav", 3310), manager);
        UUID skipped = stage(good);
        cloud.check(fileRow(skipped));
        assertThat(fileRow(skipped).status()).isEqualTo("PASSED");
        assertThat(fileRow(skipped).scanResult()).isEqualTo("SKIPPED");
        UUID rejected = stage(tooManyPages);
        cloud.check(fileRow(rejected));
        assertThat(fileRow(rejected).failureReason()).isEqualTo("TOO_MANY_PAGES");
        assertThat(fileRow(rejected).scanResult()).isNull();
        // Only a passed file can have a scan result.
        assertThatThrownBy(() -> jdbc.update("UPDATE dining_menu_file SET scan_result='CLEAN' WHERE id=?", failed))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void aNewFileMenuIsSavedOnlyWithAFileThatPassedItsCheck() throws Exception {
        MenuSampleWriter.main(new String[] {samples.toString()});
        byte[] good = Files.readAllBytes(samples.resolve("menu.png"));
        var body = map("mutationId", UUID.randomUUID(), "name", "Bakery file", "format", "FILE", "mealPeriod", "BREAKFAST");
        assertThat(call("POST", library(), body).status()).isEqualTo(400);
        // A failed file, or a file that is still checking, cannot be saved with a menu.
        scan.set("MALWARE_FOUND");
        UUID rejected = checked(good);
        assertThat(fileRow(rejected).status()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='MENU_FILE_REJECT' AND target_id=?", Integer.class, rejected.toString())).isEqualTo(1);
        assertCode(saveFileMenu("Bakery file", rejected), "FILE_NOT_READY");
        scan.set(null);
        UUID checking = stage(good);
        assertCode(saveFileMenu("Bakery file", checking), "FILE_NOT_READY");
        assertThat(json(call("GET", library(), null)).path("items").findValuesAsString("name")).doesNotContain("Bakery file");
        // A passed file saves the menu, publishes the file, and the menu is listed.
        worker.check(fileRow(checking));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='MENU_FILE_PUBLISH' AND target_id=?", Integer.class, checking.toString())).isZero();
        UUID saved = fileMenu("Bakery file", checking);
        assertThat(fileRow(checking).menuId()).isEqualTo(saved);
        assertThat(json(call("GET", "/dining/menus/" + saved, null)).path("file").path("id").asString()).isEqualTo(checking.toString());
        assertThat(json(call("GET", library(), null)).path("items").findValuesAsString("id")).contains(saved.toString());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE action='MENU_FILE_PUBLISH' AND target_id=?", Integer.class, checking.toString())).isEqualTo(1);
        // One file serves one menu. A removed file, a file older than 60 minutes, or a file of another restaurant is not ready.
        assertCode(saveFileMenu("Second bakery", checking), "FILE_NOT_READY");
        UUID removed = checked(good);
        call("POST", "/dining/menu-files/" + removed + "/dismiss", map("mutationId", UUID.randomUUID()));
        assertCode(saveFileMenu("Second bakery", removed), "FILE_NOT_READY");
        UUID old = checked(good);
        jdbc.update("UPDATE dining_menu_file SET created_at=clock_timestamp()-interval '61 minutes' WHERE id=?", old);
        assertCode(saveFileMenu("Second bakery", old), "FILE_NOT_READY");
        UUID elsewhere = checked(good);
        UUID other = jdbc.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "Other menu test " + UUID.randomUUID());
        jdbc.update("UPDATE dining_menu_file SET restaurant_id=? WHERE id=?", other, elsewhere);
        assertCode(saveFileMenu("Second bakery", elsewhere), "FILE_NOT_READY");
        // A cancelled check changes no menu.
        UUID cancelled = stage(good);
        call("POST", "/dining/menu-files/" + cancelled + "/cancel", map("mutationId", UUID.randomUUID()));
        assertThat(fileRow(cancelled).status()).isEqualTo("CANCELLED");
        // A failed replacement never deletes a menu that has a published file.
        scan.set("MALWARE_FOUND");
        worker.check(fileRow(UUID.fromString(json(upload(saved, good)).path("id").asString())));
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NULL FROM dining_menu WHERE id=?", Boolean.class, saved)).isTrue();
        scan.set(null);
        // The cleanup deletes a passed file that got no menu in 120 minutes, but not a newer one or a saved one.
        UUID unused = checked(good);
        UUID recent = checked(good);
        jdbc.update("UPDATE dining_menu_file SET created_at=clock_timestamp()-interval '121 minutes' WHERE id=?", unused);
        worker.cleanup();
        assertThat(fileRow(unused).objectDeletedAt()).isNotNull();
        assertThat(fileRow(recent).objectDeletedAt()).isNull();
        assertThat(fileRow(checking).objectDeletedAt()).isNull();
        // A deleted dish menu stays not found.
        UUID dishes = UUID.fromString(json(call("POST", library(), create("Old dishes", "LUNCH"))).path("id").asString());
        call("POST", "/dining/menus/" + dishes + "/delete", map("mutationId", UUID.randomUUID(), "expectedRevision", 0));
        assertCode(call("GET", "/dining/menus/" + dishes, null), "MENU_NOT_FOUND");
        // The cleanup removes a file menu from before 23 November 2026 that has had no file for 10 minutes, but not a newer one.
        String staffId = access.currentActor().staffId();
        when(access.staffId(any())).thenReturn(staffId);
        UUID stale = legacyFileMenu("Never uploaded");
        UUID fresh = legacyFileMenu("Upload pending");
        jdbc.update("UPDATE dining_menu SET updated_at=clock_timestamp()-interval '11 minutes' WHERE id=?", stale);
        worker.discardUnpublished();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM dining_menu WHERE id=?", Boolean.class, stale)).isTrue();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NULL FROM dining_menu WHERE id=?", Boolean.class, fresh)).isTrue();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NULL FROM dining_menu WHERE id=?", Boolean.class, saved)).isTrue();
    }

    @Test
    void resetQueuesOldObjectsOnlyAfterSuccessAndRetriesFailedDeletion() throws Exception {
        // This test runs the real reset, which validates all deferred fixture constraints.
        UUID actor = access.currentActor().accountId();
        UUID identity = jdbc.queryForObject("""
                INSERT INTO staff_identity_version(staff_account_id,version,ciphertext,nonce,key_version,normalization_version,
                    document_digest,name_birth_digest,changed_by)
                VALUES (?,1,decode('01','hex'),decode(repeat('00',12),'hex'),'v1',1,sha256(?::bytea),sha256(?::bytea),?) RETURNING id
                """, UUID.class, actor, actor.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                actor.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8), actor);
        jdbc.update("UPDATE staff_account SET current_identity_id=? WHERE id=?", identity, actor);
        UUID file = stage(new byte[] {1, 2, 3});
        String oldKey = fileRow(file).objectKey().toString();
        Path key = samples.resolve("pin.key");
        Files.writeString(key, Base64.getEncoder().encodeToString(new byte[32]));
        jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) db -> {
            var before = db.setSavepoint();
            assertThatThrownBy(() -> com.cruiseportal.demo.DemoSeeder.seed(db, samples.resolve("missing").toString()))
                    .isInstanceOf(Exception.class);
            db.rollback(before);
            assertThat(fileRow(file).objectKey().toString()).isEqualTo(oldKey);
            assertThat(objects).containsKey(oldKey);
            try {
                com.cruiseportal.demo.DemoSeeder.seed(db, key.toString());
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
            return null;
        });
        UUID newKey = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO dining_menu_file(restaurant_id,object_key,status,original_name,size_bytes,sha256,actor_staff_id)
                SELECT id,?,'CHECKING','menu',1,sha256('x'::bytea),'fixture' FROM restaurant LIMIT 1
                """, newKey);
        objects.put(newKey.toString(), new byte[] {1});
        deleteFails = true;
        worker.cleanup();
        assertThat(objects).containsKeys(oldKey, newKey.toString());
        deleteFails = false;
        worker.cleanup();
        assertThat(objects).doesNotContainKey(oldKey).containsKey(newKey.toString());
    }

    private MenuFileRepository.MenuFileRow fileRow(UUID id) {
        return fileRepo.findById(id).orElseThrow();
    }

    private DiningSession loadSession(UUID id) {
        return sessions.findById(id, false).orElseThrow();
    }

    /** Uploads a new menu's file. Its check has not run. */
    private UUID stage(byte[] bytes) {
        var result = files.completeUpload(new UploadCommand(restaurant, false, UUID.randomUUID().toString(),
                bytes, "test.png", null, UUID.randomUUID()));
        return result.file().id();
    }

    private Response uploadNew(String mutationId, byte[] bytes, String filename) {
        try {
            var res = files.completeUpload(new UploadCommand(restaurant, false, mutationId, bytes, filename, null, UUID.randomUUID()));
            return new Response(res.status(), res.file());
        } catch (DiningProblem problem) {
            return new Response(problem.status(), problem.toApiError(UUID.randomUUID()));
        }
    }

    private UUID checked(byte[] bytes) {
        UUID file = stage(bytes);
        worker.check(fileRow(file));
        return file;
    }

    private Response saveFileMenu(String name, UUID file) {
        return call("POST", library(), map("mutationId", UUID.randomUUID(), "name", name, "format", "FILE", "mealPeriod", "DINNER", "fileId", file.toString()));
    }

    private UUID fileMenu(String name, UUID file) {
        var saved = saveFileMenu(name, file);
        assertThat(saved.status()).isEqualTo(201);
        return UUID.fromString(json(saved).path("id").asString());
    }

    private UUID legacyFileMenu(String name) {
        return jdbc.queryForObject("INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,updated_by) VALUES (?,?,'DINNER','FILE','{\"fileId\":null}'::jsonb,?) RETURNING id",
                UUID.class, restaurant, name, access.currentActor().accountId());
    }

    private Response upload(UUID menu, byte[] bytes) {
        try {
            var res = files.completeUpload(new UploadCommand(menu, true, UUID.randomUUID().toString(),
                    bytes, "test.png", null, UUID.randomUUID()));
            return new Response(res.status(), res.file());
        } catch (DiningProblem problem) {
            return new Response(problem.status(), problem.toApiError(UUID.randomUUID()));
        }
    }

    private UUID session(LocalDate date, String meal, String start, String end) {
        return jdbc.queryForObject("""
                INSERT INTO dining_session(restaurant_id,voyage_id,session_date,meal_period,local_start,local_end,timezone,seats,admission_type)
                VALUES (?,?,?,?,?::time,?::time,'Asia/Kuala_Lumpur',100,'RESERVATION_ONLY') RETURNING id
                """, UUID.class, restaurant, voyage, date, meal, start, end);
    }

    private Response setCell(UUID menu, LocalDate date, String meal, Object revision) {
        return call("PUT", plan() + "/cells", map("mutationId", UUID.randomUUID(), "voyageId", voyage, "date", date.toString(), "mealPeriod", meal,
                "menuId", menu, "note", "Date note", "expectedRevision", revision));
    }

    private Map<String, Object> create(String name, String meal) {
        return map("mutationId", UUID.randomUUID(), "name", name, "mealPeriod", meal, "format", "DISHES", "note", null,
                "sections", List.of(map("name", "Starters", "dishes", List.of(map("name", "Soup", "description", "Garden vegetables")))));
    }

    private String library() {
        return "/dining/restaurants/" + restaurant + "/menus";
    }

    private String plan() {
        return "/dining/restaurants/" + restaurant + "/menu-plan";
    }

    private Response call(String method, String path, Map<String, Object> body) {
        try {
            var http = new MockHttpServletRequest();
            String json = body == null ? "{}" : mapper.writeValueAsString(body);
            String[] parts = path.split("/");
            UUID id = UUID.fromString(parts[3]);
            if (parts[2].equals("restaurants")) {
                return switch (parts[4]) {
                    case "menus" -> method.equals("GET")
                            ? new Response(200, controller.listMenus(id, null))
                            : toResponse(controller.createMenu(id, mapper.readValue(json, StaffMenuController.CreateMenuRequest.class), http));
                    case "permanent-menu" -> method.equals("GET")
                            ? new Response(200, controller.getPermanentMenu(id))
                            : new Response(200, controller.savePermanentMenu(id, mapper.readValue(json, StaffMenuController.SavePermanentMenuRequest.class), http));
                    case "menu-plan" -> {
                        if (path.endsWith("/rotation-preview")) {
                            yield new Response(200, controller.previewMenuRotation(id, mapper.readValue(json, StaffMenuController.PreviewMenuRotationRequest.class)));
                        }
                        if (path.endsWith("/rotation")) {
                            yield new Response(200, controller.applyMenuRotation(id, mapper.readValue(json, StaffMenuController.ApplyMenuRotationRequest.class), http));
                        }
                        if (path.endsWith("/remove")) {
                            yield new Response(200, controller.removeMenuPlanCell(id, mapper.readValue(json, StaffMenuController.RemovePlanCellRequest.class), http));
                        }
                        yield new Response(200, controller.setMenuPlanCell(id, mapper.readValue(json, StaffMenuController.SetPlanCellRequest.class), http));
                    }
                    default -> throw new IllegalArgumentException(path);
                };
            }
            if (parts[2].equals("menus")) {
                if (method.equals("GET")) {
                    return new Response(200, controller.getMenu(id, null));
                }
                if (path.endsWith("/delete")) {
                    return toResponse(controller.deleteMenu(id, mapper.readValue(json, StaffMenuController.DeleteMenuRequest.class), http));
                }
                return new Response(200, controller.changeMenu(id, mapper.readValue(json, StaffMenuController.ChangeMenuRequest.class), http));
            }
            if (parts[2].equals("menu-files")) {
                if (method.equals("GET")) {
                    return new Response(200, controller.menuFileStatus(id));
                }
                if (path.endsWith("/dismiss")) {
                    return new Response(200, controller.dismissMenuFile(id, mapper.readValue(json, StaffMenuController.MenuFileActionRequest.class), http));
                }
                return new Response(200, controller.cancelMenuFile(id, mapper.readValue(json, StaffMenuController.MenuFileActionRequest.class), http));
            }
            if (parts[2].equals("sessions")) {
                return method.equals("GET")
                        ? new Response(200, controller.getSessionMenu(id))
                        : new Response(200, controller.saveSessionMenu(id, mapper.readValue(json, StaffMenuController.SaveSessionMenuRequest.class), http));
            }
            throw new IllegalArgumentException(path);
        } catch (DiningProblem problem) {
            return new Response(problem.status(), problem.toApiError(UUID.randomUUID()));
        }
    }

    private static Response toResponse(org.springframework.http.ResponseEntity<?> entity) {
        return new Response(entity.getStatusCode().value(), entity.getBody());
    }

    private static Map<String, Object> map(Object... pairs) {
        var result = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put((String) pairs[i], pairs[i + 1]);
        }
        return result;
    }

    private JsonNode json(Response response) {
        return mapper.readTree(mapper.writeValueAsBytes(response.body()));
    }

    private void assertCode(Response response, String code) {
        assertThat(json(response).path("code").asString()).as(json(response).toString()).isEqualTo(code);
    }
}
