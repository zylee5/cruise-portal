package com.cruiseportal.dining;

import static com.cruiseportal.dining.MenuContent.map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.api.StaffRouteHandler.Response;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Base64;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@Transactional
class DiningMenusTests {
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired PlatformTransactionManager manager;
    @Autowired VoyageDirectory voyages;
    @Autowired AuditTrail audit;
    @Autowired DiningStore store;
    @TempDir Path samples;
    StaffAccess access;
    DiningMenus menus;
    MenuFiles files;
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
        MenuStorage storage = new MenuStorage() {
            public void put(String key, byte[] data) { objects.put(key, data); }
            public byte[] get(String key) { return objects.get(key); }
            public void delete(String key) {
                if (deleteFails) {
                    throw new IllegalStateException("test storage unavailable");
                }
                objects.remove(key);
            }
        };
        files = new MenuFiles(jdbc, mapper, access, audit, storage, bytes -> scan.get(), manager);
        menus = new DiningMenus(jdbc, mapper, access, voyages, store, audit, files, manager);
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
        assertThatThrownBy(() -> menus.handle("GET", library(), Map.of(), UUID.randomUUID()))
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
        var file = json(call("POST", library(), map("mutationId", UUID.randomUUID(), "name", "Missing file", "format", "FILE", "mealPeriod", "DINNER")));
        var skipped = json(call("POST", plan() + "/rotation-preview", map("voyageId", voyage, "mealPeriod", "DINNER", "startDate", today.toString(), "menuIds", List.of(file.path("id").asString()))));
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
        var effective = mapper.valueToTree(menus.passengerMenu(menus.session(session)));
        assertThat(effective.path("name").asString()).isEqualTo("Updated lunch");
        assertThat(effective.path("sections").get(0).path("dishes").get(0).path("name").asString()).isEqualTo("Session soup");
        assertThat(effective.path("notes").valueStream().map(JsonNode::asString).toList()).containsExactly("Session note", "Date note", "Library note");
        UUID otherSession = session(today.plusDays(1), "LUNCH", "15:00", "17:00");
        assertThat(mapper.valueToTree(menus.passengerMenu(menus.session(otherSession))).path("sections").get(0).path("dishes").get(0).path("name").asString()).isEqualTo("Soup");
        // Removing the referenced dish leaves its session edit stored, with no effect.
        update.put("mutationId", UUID.randomUUID());
        update.put("expectedRevision", 1);
        update.put("sections", List.of(map("name", "New dishes", "dishes", List.of(map("name", "New base", "description", "")))));
        assertThat(call("PUT", "/dining/menus/" + id, update).status()).isEqualTo(200);
        assertThat(mapper.valueToTree(menus.passengerMenu(menus.session(session))).path("sections").get(0).path("dishes").get(0).path("name").asString()).isEqualTo("New base");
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
        assertThat(mapper.valueToTree(menus.passengerMenu(menus.session(past))).path("name").asString()).isEqualTo("As served");
        UUID lastSitting = session(today.minusDays(1), "LUNCH", "16:00", "18:00");
        jdbc.update("""
                INSERT INTO dining_menu_version(menu_id,revision,content,name,meal_period,deleted,created_at)
                SELECT ?,100,?::jsonb,'Between sittings','LUNCH',false,ends_at+interval '1 minute' FROM dining_session WHERE id=?
                """, id, mapper.writeValueAsString(map("sections", original.path("sections"))), past);
        assertThat(mapper.valueToTree(menus.passengerMenu(menus.session(past))).path("name").asString()).isEqualTo("Between sittings");
        assertThat(mapper.valueToTree(menus.passengerMenu(menus.session(lastSitting))).path("name").asString()).isEqualTo("Between sittings");
        request.put("mutationId", UUID.randomUUID());
        assertCode(call("PUT", "/dining/sessions/" + past + "/menu", request), "SESSION_ENDED");
        assertThatThrownBy(() -> jdbc.update("UPDATE dining_menu_version SET name='illegal' WHERE menu_id=?", id))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    void permanentFallbackAndPassengerWindowDoNotExposeOtherVoyagesOrDates() {
        UUID session = session(today.plusDays(1), "LUNCH", "12:00", "14:00");
        assertThat(menus.passengerMenu(menus.session(session))).isNull();
        var permanent = map("mutationId", UUID.randomUUID(), "expectedRevision", 0, "sections", List.of(map("name", "Every lunch", "meals", List.of("LUNCH"), "dishes", List.of(map("name", "Daily soup", "description", "Garden vegetables")))));
        assertThat(call("PUT", "/dining/restaurants/" + restaurant + "/permanent-menu", permanent).status()).isEqualTo(200);
        var fallback = mapper.valueToTree(menus.passengerMenu(menus.session(session)));
        assertThat(fallback.path("name").isNull()).isTrue();
        assertThat(fallback.path("everyDay").isEmpty()).isTrue();
        assertThat(fallback.path("sections").size()).isEqualTo(1);
        var menuId = UUID.fromString(json(call("POST", library(), create("Lunch", "LUNCH"))).path("id").asString());
        setCell(menuId, today.plusDays(1), "LUNCH", null);
        assertThat(mapper.valueToTree(menus.passengerMenu(menus.session(session))).path("everyDay").size()).isEqualTo(1);
        var passenger = mock(PassengerAccess.class);
        when(passenger.currentVoyageId()).thenReturn(java.util.Optional.of(voyage));
        var api = new PassengerDiningApi(passenger, voyages, store, jdbc, null, menus, files, manager);
        assertThat(api.handle("GET", "/dining/sessions/" + session + "/menu", "{}", UUID.randomUUID()).status()).isEqualTo(200);
        UUID later = session(today.plusDays(3), "DINNER", "18:00", "20:00");
        assertThat(mapper.valueToTree(api.handle("GET", "/dining/sessions/" + later + "/menu", "{}", UUID.randomUUID()).body()).path("code").asString()).isEqualTo("SESSION_NOT_FOUND");
        UUID edge = session(today.plusDays(2), "LUNCH", "12:00", "14:00");
        assertThat(api.handle("GET", "/dining/sessions/" + edge + "/menu", "{}", UUID.randomUUID()).status()).isEqualTo(200);
        jdbc.update("UPDATE voyage_voyage SET end_date=? WHERE id=?", today.plusDays(1), voyage);
        assertThat(api.handle("GET", "/dining/sessions/" + edge + "/menu", "{}", UUID.randomUUID()).status()).isEqualTo(404);
        UUID other = jdbc.queryForObject("INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone) SELECT ship_id,'Other menu voyage',start_date,end_date,status,ship_timezone FROM voyage_voyage WHERE id=? RETURNING id", UUID.class, voyage);
        when(passenger.currentVoyageId()).thenReturn(java.util.Optional.of(other));
        assertThat(api.handle("GET", "/dining/menu-files/" + UUID.randomUUID(), "{}", UUID.randomUUID()).status()).isEqualTo(404);
    }

    @Test
    void filePublicationReplacementCancellationCleanupAndReceipts() throws Exception {
        MenuSampleWriter.main(new String[] {samples.toString()});
        UUID menu = UUID.fromString(json(call("POST", library(), map("mutationId", UUID.randomUUID(), "name", "File menu", "format", "FILE", "mealPeriod", "LUNCH"))).path("id").asString());
        byte[] good = Files.readAllBytes(samples.resolve("menu.png"));
        var upload = Map.of("_body", mapper.writeValueAsString(map("mutationId", UUID.randomUUID())), "_file", Base64.getEncoder().encodeToString(good), "_filename", "../../menu.png");
        var first = menus.handle("POST", "/dining/menus/" + menu + "/file", upload, UUID.randomUUID());
        assertThat(first.status()).isEqualTo(202);
        assertThat(json(first).path("status").asString()).isEqualTo("CHECKING");
        assertThat(json(menus.handle("POST", "/dining/menus/" + menu + "/file", upload, UUID.randomUUID()))).isEqualTo(json(first));
        assertCode(upload(menu, good), "FILE_CHECK_RUNNING");
        UUID file = UUID.fromString(json(first).path("id").asString());
        files.check(files.row(file));
        assertThat(mapper.valueToTree(files.summary(file)).path("status").asString()).isEqualTo("PASSED");
        assertThat(files.download(file).headers()).containsEntry("Cache-Control", "private, no-store")
                .containsEntry("Content-Type", "image/png").containsEntry("Content-Disposition", "inline; filename=\"file-menu.png\"")
                .containsEntry("Content-Security-Policy", "sandbox; default-src 'none'").containsEntry("X-Content-Type-Options", "nosniff");
        for (String failure : List.of("MALWARE_FOUND", "SCAN_UNAVAILABLE")) {
            scan.set(failure);
            UUID replacement = UUID.fromString(json(upload(menu, good)).path("id").asString());
            files.check(files.row(replacement));
            assertThat(mapper.valueToTree(files.summary(replacement)).path("failureReason").asString()).isEqualTo(failure);
            assertThat(json(call("GET", "/dining/menus/" + menu, null)).path("file").path("id").asString()).isEqualTo(file.toString());
        }
        UUID cancelled = UUID.fromString(json(upload(menu, good)).path("id").asString());
        call("POST", "/dining/menu-files/" + cancelled + "/cancel", map("mutationId", UUID.randomUUID()));
        files.check(files.row(cancelled));
        assertThat(files.row(cancelled).get("status")).isEqualTo("CANCELLED");
        deleteFails = true;
        files.cleanup();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_file_deletion WHERE last_error='OBJECT_DELETE_UNAVAILABLE'", Integer.class)).isGreaterThanOrEqualTo(3);
        deleteFails = false;
        files.cleanup();
        assertThat(objects).containsKey(files.row(file).get("object_key").toString());
        assertThat(files.row(cancelled).get("object_deleted_at")).isNotNull();
        assertThat(files.download(file).bytes()).isEqualTo(good);
        setCell(menu, today.plusDays(1), "LUNCH", null);
        session(today.plusDays(1), "LUNCH", "12:00", "14:00");
        var passenger = mock(PassengerAccess.class);
        when(passenger.currentVoyageId()).thenReturn(java.util.Optional.of(voyage));
        var api = new PassengerDiningApi(passenger, voyages, store, jdbc, null, menus, files, manager);
        assertThat(api.handle("GET", "/dining/menu-files/" + file, "{}", UUID.randomUUID()).status()).isEqualTo(200);
        assertThat(api.handle("GET", "/dining/menu-files/" + cancelled, "{}", UUID.randomUUID()).status()).isEqualTo(404);
        UUID timedOut = UUID.fromString(json(upload(menu, good)).path("id").asString());
        jdbc.update("UPDATE dining_menu_file SET created_at=clock_timestamp()-interval '3 minutes' WHERE id=?", timedOut);
        scan.set(null);
        files.check(files.row(timedOut));
        assertThat(files.row(timedOut).get("failure_reason")).isEqualTo("SCAN_UNAVAILABLE");
    }

    private Response upload(UUID menu, byte[] bytes) {
        try {
            return menus.handle("POST", "/dining/menus/" + menu + "/file", Map.of("_body", mapper.writeValueAsString(map("mutationId", UUID.randomUUID())),
                    "_file", Base64.getEncoder().encodeToString(bytes), "_filename", "test.png"), UUID.randomUUID());
        } catch (DiningProblem problem) {
            return problem.response(UUID.randomUUID());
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

    private String library() { return "/dining/restaurants/" + restaurant + "/menus"; }
    private String plan() { return "/dining/restaurants/" + restaurant + "/menu-plan"; }

    private Response call(String method, String path, Map<String, Object> body) {
        try {
            return menus.handle(method, path, body == null ? Map.of() : Map.of("_body", mapper.writeValueAsString(body)), UUID.randomUUID());
        } catch (DiningProblem problem) {
            return problem.response(UUID.randomUUID());
        }
    }

    private JsonNode json(Response response) { return mapper.readTree(mapper.writeValueAsBytes(response.body())); }
    private void assertCode(Response response, String code) { assertThat(json(response).path("code").asString()).as(json(response).toString()).isEqualTo(code); }
}
