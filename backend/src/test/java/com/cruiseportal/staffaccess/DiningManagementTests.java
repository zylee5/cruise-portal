package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class DiningManagementTests extends StaffManagementTestSupport {
    @Test
    void diningRestaurantChangesEnforceAdminPermissionNameAndDefaults() {
        String staff = permanent(false);
        String ordinary = login(staff, PASSWORD);
        String admin = diningAdmin();
        String name = "Fictional " + UUID.randomUUID();
        var request = restaurantRequest(" " + name + " ", 250);
        assertThat(write("POST", "/dining/restaurants", ordinary, request).status()).isEqualTo(403);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND action='DINING_RESTAURANT_CREATE'
                    AND outcome='DENIED' AND reason_code='ACCESS_DENIED'
                """, Integer.class, staff)).isEqualTo(1);
        assertThat(request("POST", "/dining/restaurants", admin, null, request).body().path("code").asString())
                .isEqualTo("CSRF_INVALID");
        var created = write("POST", "/dining/restaurants", admin, request);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.body().path("name").asString()).isEqualTo(name);
        assertThat(write("POST", "/dining/restaurants", admin, request).body()).isEqualTo(created.body());

        var taken = write("POST", "/dining/restaurants", admin, restaurantRequest(name.toUpperCase(java.util.Locale.ROOT), 100));
        assertThat(taken.status()).isEqualTo(409);
        assertThat(taken.body().path("code").asString()).isEqualTo("RESTAURANT_NAME_TAKEN");
        var invalid = restaurantRequest(name, 1001);
        assertThat(write("POST", "/dining/restaurants", admin, invalid).body().path("fields").get(0).asString())
                .isEqualTo("defaultSeats");
        invalid.put("defaultSeats", 1000);
        invalid.put("priceType", "PAID");
        assertThat(write("POST", "/dining/restaurants", admin, invalid).body().path("fields").get(0).asString())
                .isEqualTo("priceType");

        var change = restaurantRequest(name, 175);
        change.put("expectedRevision", 0);
        String id = created.body().path("id").asString();
        var saved = write("PUT", "/dining/restaurants/" + id, admin, change);
        assertThat(saved.status()).isEqualTo(200);
        assertThat(saved.body().path("defaultSeats").asInt()).isEqualTo(175);
        assertThat(saved.body().path("revision").asLong()).isEqualTo(1);
        change.put("mutationId", UUID.randomUUID());
        assertThat(write("PUT", "/dining/restaurants/" + id, admin, change).body().path("code").asString())
                .isEqualTo("REVISION_CONFLICT");
        assertThat(jdbc.queryForList("SELECT (snapshot->>'default_seats')::int FROM dining_restaurant_version "
                + "WHERE restaurant_id=?::uuid ORDER BY revision", Integer.class, id)).containsExactly(250, 175);
    }

    @Test
    void diningSessionWritesKeepScopeTimeHistoryAndReceipts() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String unassigned = restaurant();
        String restaurant = restaurant();
        var role = role(admin, "dining.sessions.manage");
        assertThat(assign(admin, staff, restaurant, role.path("id").asString(), 0).status()).isEqualTo(200);
        var visible = read("/dining/restaurants", manager).body().path("items");
        assertThat(visible.size()).isEqualTo(1);
        assertThat(visible.get(0).path("id").asString()).isEqualTo(restaurant);
        assertThat(visible.get(0).propertyNames()).containsExactlyInAnyOrder("id", "name", "priceType", "defaultAdmissionType",
                "defaultSeats", "revision", "sessionsManage", "reservationsAccess", "menusManage", "attendanceScan");
        assertThat(visible.get(0).path("sessionsManage").asBoolean()).isTrue();
        assertThat(visible.get(0).path("reservationsAccess").asBoolean()).isFalse();

        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            var session = diningSessionRequest(voyage, day, "12:00", "13:00");
            String sessions = "/dining/restaurants/" + restaurant + "/sessions";
            assertThat(write("POST", sessions, admin, session).status()).isEqualTo(403);
            assertThat(write("POST", "/dining/restaurants/" + unassigned + "/sessions", manager, session).status()).isEqualTo(403);
            var created = write("POST", sessions, manager, session);
            assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
            assertThat(created.body().path("startsAt").asString()).isEqualTo(day + "T04:00:00Z");
            assertThat(created.body().path("localStart").asString()).isEqualTo("12:00");
            assertThat(created.body().path("effectiveBookingOpensLocal").asString()).isEqualTo(day.minusDays(2) + "T00:00");
            assertThat(created.body().path("effectiveBookingClosesLocal").asString()).isEqualTo(day + "T11:30");
            assertThat(write("POST", sessions, manager, session).body()).isEqualTo(created.body());
            session.put("seats", 70);
            assertThat(write("POST", sessions, manager, session).body().path("code").asString()).isEqualTo("REQUEST_ID_REUSED");

            var changeRestaurant = restaurantRequest("Fictional renamed " + UUID.randomUUID(), 400);
            changeRestaurant.put("expectedRevision", 0);
            changeRestaurant.put("defaultAdmissionType", "WALK_IN_ONLY");
            assertThat(write("PUT", "/dining/restaurants/" + restaurant, admin, changeRestaurant).status()).isEqualTo(200);
            assertThat(request("GET", sessions, manager, null, Map.of("voyageId", voyage)).body().path("items").get(0))
                    .isEqualTo(created.body());

            var edit = diningSessionRequest(voyage, day, "12:00", "13:00");
            edit.remove("voyageId");
            edit.put("seats", 200);
            edit.put("expectedRevision", 0);
            edit.put("bookingClosesLocal", day + "T11:55");
            String id = created.body().path("id").asString();
            String path = "/dining/sessions/" + id;
            var edited = write("PUT", path, manager, edit);
            assertThat(edited.status()).isEqualTo(200);
            assertThat(edited.body().path("effectiveBookingClosesLocal").asString()).isEqualTo(day + "T11:55");

            var delete = Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 1, "confirmed", true);
            assertThat(write("POST", path + "/delete", manager, delete).status()).isEqualTo(204);
            assertThat(write("POST", path + "/delete", manager, delete).status()).isEqualTo(204);
            assertThat(jdbc.queryForList("SELECT deleted FROM dining_session_version WHERE session_id=?::uuid ORDER BY revision",
                    Boolean.class, id)).containsExactly(false, false, true);
            assertThat(jdbc.queryForList("""
                    SELECT action FROM audit_event WHERE target_id=? AND outcome='SUCCESS' ORDER BY target_revision
                    """, String.class, id)).containsExactly("DINING_SESSION_CREATE", "DINING_SESSION_CHANGE", "DINING_SESSION_DELETE");
        });
    }

    @Test
    void diningScheduleRejectsOverlapsAndInvalidFieldsAndRollsBackWhenAuditFails() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String restaurant = restaurant();
        String secondRestaurant = restaurant();
        String role = role(admin, "dining.sessions.manage").path("id").asString();
        assertThat(assign(admin, staff, restaurant, role, 0).status()).isEqualTo(200);
        assertThat(assign(admin, staff, secondRestaurant, role, 1).status()).isEqualTo(200);
        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            String sessions = "/dining/restaurants/" + restaurant + "/sessions";
            String otherSessions = "/dining/restaurants/" + secondRestaurant + "/sessions";
            try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var start = new java.util.concurrent.CountDownLatch(1);
                var create = (java.util.concurrent.Callable<Response>) () -> {
                    start.await();
                    return write("POST", sessions, manager, diningSessionRequest(voyage, day, "12:00", "13:00"));
                };
                var first = executor.submit(create);
                var second = executor.submit(create);
                start.countDown();
                var outcomes = List.of(first.get(30, java.util.concurrent.TimeUnit.SECONDS), second.get(30, java.util.concurrent.TimeUnit.SECONDS));
                assertThat(outcomes).extracting(Response::status).containsExactlyInAnyOrder(201, 409);
                assertThat(outcomes.stream().filter(result -> result.status() == 409).findFirst().orElseThrow().body().path("code").asString())
                        .isEqualTo("SESSION_OVERLAP");
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
            assertThat(write("POST", sessions, manager, diningSessionRequest(voyage, day, "13:00", "14:00")).status()).isEqualTo(201);
            assertThat(write("POST", otherSessions, manager, diningSessionRequest(voyage, day, "12:30", "13:30")).status()).isEqualTo(201);

            assertDiningField(sessions, manager, diningSessionRequest(voyage, day, "12:00", "11:00"), "localEnd");
            assertDiningField(sessions, manager, diningSessionRequest(voyage, day.plusDays(7), "15:00", "16:00"), "sessionDate");
            var invalid = diningSessionRequest(voyage, day, "15:00", "16:00");
            invalid.put("seats", 0);
            assertDiningField(sessions, manager, invalid, "seats");
            invalid.put("seats", 1);
            invalid.put("bookingClosesLocal", day + "T15:01");
            assertDiningField(sessions, manager, invalid, "bookingClosesLocal");
            invalid.put("bookingClosesLocal", null);
            invalid.put("bookingOpensLocal", day.minusDays(3) + "T00:00");
            assertDiningField(sessions, manager, invalid, "bookingOpensLocal");
            assertThat(write("POST", sessions, manager, diningSessionRequest(voyage, day.minusDays(4), "15:00", "16:00"))
                    .body().path("code").asString()).isEqualTo("SESSION_STARTED");

            var pending = diningSessionRequest(voyage, day, "15:00", "16:00");
            jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT r01_test_audit_failure CHECK(action <> 'DINING_SESSION_CREATE') NOT VALID");
            try {
                assertThat(write("POST", sessions, manager, pending).status()).isEqualTo(503);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_session WHERE restaurant_id=?::uuid", Integer.class, restaurant))
                        .isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_mutation_receipt WHERE client_request_id=?",
                        Integer.class, pending.get("mutationId"))).isZero();
            } finally {
                jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT r01_test_audit_failure");
            }
            assertThat(write("POST", sessions, manager, pending).status()).isEqualTo(201);
            jdbc.update("UPDATE voyage_voyage SET status='COMPLETED' WHERE id=?", voyage);
            assertThat(write("POST", sessions, manager, diningSessionRequest(voyage, day, "17:00", "18:00")).body().path("code").asString())
                    .isEqualTo("VOYAGE_NOT_SCHEDULABLE");
            assertThat(request("GET", sessions, manager, null, Map.of("voyageId", voyage)).body().path("items").get(0).path("editable").asBoolean())
                    .isFalse();
        });
    }

    @Test
    void diningBatchPreviewsAndCreatesInRequestOrderAndReplaysTheFullResult() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String restaurant = restaurant();
        assertThat(assign(admin, staff, restaurant, role(admin, "dining.sessions.manage").path("id").asString(), 0).status())
                .isEqualTo(200);
        String sessions = "/dining/restaurants/" + restaurant + "/sessions";
        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            var first = diningBatchItem(day, "12:00", "13:00");
            first.put("bookingOpensLocal", day.minusDays(1) + "T10:00");
            first.put("bookingClosesLocal", day + "T11:30");
            var repeat = diningBatchItem(day.plusDays(1), "12:00", "13:00");
            repeat.put("bookingOpensLocal", day + "T10:00");
            repeat.put("bookingClosesLocal", day.plusDays(1) + "T11:30");
            var items = List.of(first, diningBatchItem(day, "12:30", "13:30"), repeat,
                    diningBatchItem(day.plusDays(2), "12:00", "13:00"), diningBatchItem(day.minusDays(4), "12:00", "13:00"));
            var previewInput = Map.of("voyageId", voyage, "items", items);
            assertThat(request("POST", sessions + "/batch-preview", manager, null, previewInput).status()).isEqualTo(403);
            var preview = write("POST", sessions + "/batch-preview", manager, previewInput);
            assertThat(preview.status()).isEqualTo(200);
            var reviewed = preview.body().path("items");
            assertThat(reviewed).extracting(item -> item.path("outcome").asString())
                    .containsExactly("ADD", "SKIPPED", "ADD", "ADD", "SKIPPED");
            assertThat(reviewed.get(1).path("conflict").path("localStart").asString()).isEqualTo("12:00");
            assertThat(reviewed.get(4).path("reason").asString()).isEqualTo("SESSION_STARTED");
            assertThat(readDiningCount(restaurant)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND action='DINING_SESSION_CREATE'",
                    Integer.class, staff)).isZero();

            var late = write("POST", sessions, manager, diningSessionRequest(voyage, day.plusDays(2), "11:30", "12:30"));
            assertThat(late.status()).isEqualTo(201);
            UUID mutation = UUID.randomUUID();
            var input = Map.of("voyageId", voyage, "items", items, "mutationId", mutation);
            var saved = write("POST", sessions + "/batch", manager, input);
            assertThat(saved.status()).as(saved.body().toString()).isEqualTo(200);
            var results = saved.body().path("items");
            assertThat(results).extracting(item -> item.path("index").intValue()).containsExactly(0, 1, 2, 3, 4);
            assertThat(results).extracting(item -> item.path("outcome").asString())
                    .containsExactly("ADDED", "SKIPPED", "ADDED", "SKIPPED", "SKIPPED");
            assertThat(results.get(1)).isEqualTo(reviewed.get(1));
            assertThat(results.get(3).path("reason").asString()).isEqualTo("SESSION_OVERLAP");
            assertThat(results.get(3).path("conflict").path("localStart").asString()).isEqualTo("11:30");
            assertThat(results.get(4)).isEqualTo(reviewed.get(4));
            assertThat(results.get(2).path("session").path("bookingOpensLocal").asString()).isEqualTo(day + "T10:00");
            assertThat(results.get(2).path("session").path("bookingClosesLocal").asString())
                    .isEqualTo(day.plusDays(1) + "T11:30");
            for (int index : List.of(0, 2)) {
                var session = results.get(index).path("session");
                String id = session.path("id").asString();
                assertThat(session.path("revision").intValue()).isEqualTo(1);
                assertThat(jdbc.queryForList("SELECT revision FROM dining_session_version WHERE session_id=?::uuid",
                        Integer.class, id)).containsExactly(1);
                assertThat(jdbc.queryForList("SELECT target_revision FROM audit_event WHERE target_id=? AND action='DINING_SESSION_CREATE'",
                        Integer.class, id)).containsExactly(1);
            }
            assertThat(write("POST", sessions + "/batch", manager, input).body()).isEqualTo(saved.body());
            assertThat(write("POST", sessions + "/batch", manager, Map.of("voyageId", voyage, "items", List.of(first),
                    "mutationId", mutation)).body().path("code").asString()).isEqualTo("REQUEST_ID_REUSED");
            assertThat(readDiningCount(restaurant)).isEqualTo(3);
        });
    }

    @Test
    void diningBatchRejectsInvalidRequestsAndSkipsInvalidShipLocalTimes() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String restaurant = restaurant();
        assertThat(assign(admin, staff, restaurant, role(admin, "dining.sessions.manage").path("id").asString(), 0).status())
                .isEqualTo(200);
        String batch = "/dining/restaurants/" + restaurant + "/sessions/batch";
        String timezone = "America/New_York";
        withDiningVoyage(timezone, (voyage, day) -> {
            var item = diningBatchItem(day, "12:00", "13:00");
            var invalid = diningBatchItem(day, "14:00", "13:00");
            UUID mutation = UUID.randomUUID();
            var input = Map.of("voyageId", voyage, "items", List.of(item, invalid), "mutationId", mutation);
            assertDiningField(batch, manager, input, "items[1].localEnd");
            assertDiningField(batch, manager, Map.of("voyageId", voyage, "items", List.of(item, item), "mutationId", mutation),
                    "items[1]");
            assertThat(readDiningCount(restaurant)).isZero();
            assertThat(write("POST", batch + "-preview", admin, Map.of("voyageId", voyage, "items", List.of(item))).status())
                    .isEqualTo(403);
            assertThat(write("POST", batch, admin, input).status()).isEqualTo(403);
            assertThat(jdbc.queryForObject("""
                    SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND action='DINING_SESSION_CREATE'
                    AND outcome='DENIED' AND target_id IS NULL
                    """, Integer.class, read("/auth/session", admin).body().path("staffId").asString())).isEqualTo(1);

            var rules = ZoneId.of(timezone).getRules();
            var transition = rules.nextTransition(day.plusDays(1).atStartOfDay(ZoneId.of(timezone)).toInstant());
            if (transition.isOverlap()) {
                transition = rules.nextTransition(transition.getInstant());
            }
            LocalDate gapDay = transition.getDateTimeBefore().toLocalDate();
            String gapTime = transition.getDateTimeBefore().toLocalTime().toString();
            jdbc.update("UPDATE voyage_voyage SET end_date=? WHERE id=?", gapDay, voyage);
            var gap = diningBatchItem(gapDay, gapTime, "04:00");
            var badBooking = diningBatchItem(gapDay, "12:00", "13:00");
            badBooking.put("bookingOpensLocal", gapDay + "T" + gapTime);
            var items = List.of(gap, badBooking);
            var skip = Map.of("voyageId", voyage, "items", items, "mutationId", mutation);
            var skipped = write("POST", batch, manager, skip);
            assertThat(skipped.status()).isEqualTo(200);
            assertThat(skipped.body().path("items")).extracting(result -> result.path("reason").asString())
                    .containsExactly("INVALID_TIME", "INVALID_BOOKING_TIME");
            assertThat(write("POST", batch, manager, skip).body()).isEqualTo(skipped.body());
            assertThat(readDiningCount(restaurant)).isZero();

            jdbc.update("UPDATE voyage_voyage SET status='COMPLETED' WHERE id=?", voyage);
            var completed = write("POST", batch, manager, Map.of("voyageId", voyage, "items", items,
                    "mutationId", UUID.randomUUID()));
            assertThat(completed.status()).isEqualTo(409);
            assertThat(completed.body().path("code").asString()).isEqualTo("VOYAGE_NOT_SCHEDULABLE");
        });
    }

    @Test
    void diningBatchAcceptsTheFullItemLimitAndRollsBackUnexpectedDatabaseFailures() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String manager = login(staff, PASSWORD);
        String restaurant = restaurant();
        assertThat(assign(admin, staff, restaurant, role(admin, "dining.sessions.manage").path("id").asString(), 0).status())
                .isEqualTo(200);
        String batch = "/dining/restaurants/" + restaurant + "/sessions/batch";
        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            var past = java.util.stream.IntStream.range(0, 201)
                    .mapToObj(minute -> diningBatchItem(day.minusDays(4), LocalTime.MIDNIGHT.plusMinutes(minute).toString(), "05:00"))
                    .toList();
            UUID mutation = UUID.randomUUID();
            var full = write("POST", batch, manager, Map.of("voyageId", voyage, "items", past.subList(0, 200), "mutationId", mutation));
            assertThat(full.status()).isEqualTo(200);
            assertThat(full.body().path("items").size()).isEqualTo(200);
            assertThat(full.body().path("items")).allSatisfy(result ->
                    assertThat(result.path("reason").asString()).isEqualTo("SESSION_STARTED"));
            assertDiningField(batch, manager, Map.of("voyageId", voyage, "items", past, "mutationId", UUID.randomUUID()), "items");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_mutation_receipt WHERE client_request_id=?",
                    Integer.class, mutation)).isEqualTo(1);

            var second = diningBatchItem(day, "13:00", "14:00");
            second.put("seats", 777);
            UUID failedMutation = UUID.randomUUID();
            var input = Map.of("voyageId", voyage, "items", List.of(diningBatchItem(day, "12:00", "13:00"), second),
                    "mutationId", failedMutation);
            jdbc.execute("""
                    ALTER TABLE dining_session_version ADD CONSTRAINT r011_test_version_failure
                    CHECK ((snapshot->>'seats')::int <> 777) NOT VALID
                    """);
            try {
                assertThat(write("POST", batch, manager, input).status()).isEqualTo(503);
                assertThat(readDiningCount(restaurant)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_mutation_receipt WHERE client_request_id=?",
                        Integer.class, failedMutation)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_session_version WHERE snapshot->>'restaurant_id'=?",
                        Integer.class, restaurant)).isZero();
                assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE actor_staff_id=? AND action='DINING_SESSION_CREATE'",
                        Integer.class, staff)).isZero();
            } finally {
                jdbc.execute("ALTER TABLE dining_session_version DROP CONSTRAINT r011_test_version_failure");
            }
            assertThat(write("POST", batch, manager, input).status()).isEqualTo(200);
            assertThat(readDiningCount(restaurant)).isEqualTo(2);
        });
    }

    @Test
    void reservedSessionsExposeCountsAndRejectSeatScheduleAndDeleteChanges() {
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(status -> {
            try {
                String admin = diningAdmin();
                String staff = permanent(false);
                String managerCookie = login(staff, PASSWORD);
                String restaurant = restaurant();
                assertThat(assign(admin, staff, restaurant, role(admin, "dining.sessions.manage").path("id").asString(), 0).status()).isEqualTo(200);
                jdbc.update("INSERT INTO voyage_ship(name) VALUES ('Dining reserved test ship') ON CONFLICT (singleton) DO NOTHING");
                UUID ship = jdbc.queryForObject("SELECT id FROM voyage_ship", UUID.class);
                LocalDate day = jdbc.queryForObject("SELECT (clock_timestamp() AT TIME ZONE 'Asia/Kuala_Lumpur')::date + 1", LocalDate.class);
                UUID voyage = jdbc.queryForObject("""
                        INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone)
                        VALUES (?,'Reserved session test',?,?,'ACTIVE','Asia/Kuala_Lumpur') RETURNING id
                        """, UUID.class, ship, day.minusDays(1), day.plusDays(2));
                String sessions = "/dining/restaurants/" + restaurant + "/sessions";
                var created = write("POST", sessions, managerCookie, diningSessionRequest(voyage, day, "18:00", "20:00"));
                assertThat(created.status()).isEqualTo(201);
                String session = created.body().path("id").asString();
                assertThat(created.body().path("activePlaces").asInt()).isZero();
                assertThat(created.body().path("hadReservations").asBoolean()).isFalse();
                UUID primary = UUID.randomUUID();
                UUID group = jdbc.queryForObject("""
                        INSERT INTO passenger_booking_group(voyage_id,booking_reference,primary_passenger_id)
                        VALUES (?,?,?) RETURNING id
                        """, UUID.class, voyage, "R03-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), primary);
                jdbc.update("""
                        INSERT INTO passenger_passenger(id,booking_group_id,given_name,surname,birth_date,participation_active,onboard)
                        VALUES (?,?,'Reserved','Fictional','1990-01-01',true,true)
                        """, primary, group);
                UUID second = jdbc.queryForObject("""
                        INSERT INTO passenger_passenger(booking_group_id,given_name,surname,birth_date,participation_active,onboard)
                        VALUES (?,'Second','Fictional','1990-01-01',true,false) RETURNING id
                        """, UUID.class, group);
                UUID reservation = jdbc.queryForObject("""
                        INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?::uuid,?,?) RETURNING id
                        """, UUID.class, session, primary, primary);
                for (UUID passenger : List.of(primary, second)) {
                    jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?::uuid,?)",
                            reservation, session, passenger);
                }
                var view = request("GET", sessions, managerCookie, null, Map.of("voyageId", voyage)).body().path("items").get(0);
                assertThat(view.path("activePlaces").asInt()).isEqualTo(2);
                assertThat(view.path("hadReservations").asBoolean()).isTrue();
                String path = "/dining/sessions/" + session;
                var edit = diningSessionRequest(voyage, day, "18:00", "20:00");
                edit.put("expectedRevision", 0);
                edit.put("seats", 1);
                var below = write("PUT", path, managerCookie, edit);
                assertThat(below.status()).isEqualTo(409);
                assertThat(below.body().path("code").asString()).isEqualTo("SEATS_BELOW_RESERVED");
                assertThat(below.body().path("fields").get(0).asString()).isEqualTo("seats");
                edit.put("seats", 2);
                for (var field : Map.of("sessionDate", day.plusDays(1).toString(), "mealPeriod", "DINNER",
                        "localStart", "18:15", "localEnd", "20:15").entrySet()) {
                    var changed = new LinkedHashMap<>(edit);
                    changed.put("mutationId", UUID.randomUUID());
                    changed.put(field.getKey(), field.getValue());
                    var rejected = write("PUT", path, managerCookie, changed);
                    assertThat(rejected.status()).isEqualTo(409);
                    assertThat(rejected.body().path("code").asString()).isEqualTo("SESSION_HAS_RESERVATIONS");
                }
                var deleted = write("POST", path + "/delete", managerCookie,
                        Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 0, "confirmed", true));
                assertThat(deleted.status()).isEqualTo(409);
                assertThat(deleted.body().path("code").asString()).isEqualTo("SESSION_HAS_RESERVATIONS");
                edit.put("bookingClosesLocal", day + "T17:45");
                var changed = write("PUT", path, managerCookie, edit);
                assertThat(changed.status()).isEqualTo(200);
                assertThat(changed.body().path("activePlaces").asInt()).isEqualTo(2);
                // Copy/batch inserts a new session and copies no reservation places or history.
                var copy = write("POST", sessions + "/batch", managerCookie, Map.of("mutationId", UUID.randomUUID(), "voyageId", voyage,
                        "items", List.of(diningBatchItem(day.plusDays(1), "18:00", "20:00"))));
                assertThat(copy.status()).isEqualTo(200);
                var copied = copy.body().path("items").get(0).path("session");
                assertThat(copied.path("activePlaces").asInt()).isZero();
                assertThat(copied.path("hadReservations").asBoolean()).isFalse();
                jdbc.update("UPDATE dining_reservation SET status='CANCELLED',cancelled_at=clock_timestamp() WHERE id=?", reservation);
                // Even inconsistent legacy ACTIVE attendee rows cannot hold seats for a cancelled header.
                view = request("GET", sessions, managerCookie, null, Map.of("voyageId", voyage)).body().path("items").get(0);
                assertThat(view.path("activePlaces").asInt()).isZero();
                assertThat(view.path("hadReservations").asBoolean()).isTrue();
                var afterCancel = write("POST", path + "/delete", managerCookie,
                        Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 1, "confirmed", true));
                assertThat(afterCancel.status()).isEqualTo(409);
                assertThat(afterCancel.body().path("code").asString()).isEqualTo("SESSION_HAS_RESERVATIONS");
                edit.put("mutationId", UUID.randomUUID());
                edit.put("expectedRevision", 1);
                edit.put("localEnd", "20:15");
                assertThat(write("PUT", path, managerCookie, edit).status()).isEqualTo(200);
            } finally {
                status.setRollbackOnly();
            }
        });
    }

    private int readDiningCount(String restaurant) {
        return jdbc.queryForObject("SELECT count(*) FROM dining_session WHERE restaurant_id=?::uuid", Integer.class, restaurant);
    }

    private static Map<String, Object> diningBatchItem(LocalDate day, String start, String end) {
        return new LinkedHashMap<>(Map.of("sessionDate", day.toString(), "mealPeriod", "LUNCH", "localStart", start,
                "localEnd", end, "seats", 150, "admissionType", "RESERVATION_ONLY"));
    }

    private String diningAdmin() {
        String admin = venueAdmin();
        String actor = read("/auth/session", admin).body().path("staffId").asString();
        jdbc.update("""
                INSERT INTO staff_admin_permission(staff_account_id,permission)
                SELECT id,'dining.restaurants.manage' FROM staff_account WHERE staff_id=?
                """, actor);
        return admin;
    }

    private static Map<String, Object> restaurantRequest(String name, int seats) {
        return new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID(), "name", name, "defaultSeats", seats,
                "priceType", "COMPLIMENTARY", "defaultAdmissionType", "RESERVATION_ONLY"));
    }

    @Test
    void reservationOnlyStaffCanReadTheirRestaurantButCannotWriteSessions() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String cookie = login(staff, PASSWORD);
        String restaurant = restaurant();
        String otherRestaurant = restaurant();
        var reservationRole = role(admin, "dining.reservations.access");
        assertThat(read("/dining/restaurants", cookie).body().path("items")).isEmpty();
        assertThat(read("/dining/voyages", cookie).status()).isEqualTo(403);
        assertThat(assign(admin, staff, restaurant, reservationRole.path("id").asString(), 0).status()).isEqualTo(200);
        var visible = read("/dining/restaurants", cookie).body().path("items");
        assertThat(visible).hasSize(1);
        assertThat(visible.get(0).path("id").asString()).isEqualTo(restaurant);
        assertThat(visible.get(0).path("sessionsManage").asBoolean()).isFalse();
        assertThat(visible.get(0).path("reservationsAccess").asBoolean()).isTrue();

        String sessionStaff = permanent(false);
        String sessionCookie = login(sessionStaff, PASSWORD);
        assertThat(assign(admin, sessionStaff, restaurant, role(admin, "dining.sessions.manage").path("id").asString(), 0).status())
                .isEqualTo(200);
        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            String sessions = "/dining/restaurants/" + restaurant + "/sessions";
            var created = write("POST", sessions, sessionCookie, diningSessionRequest(voyage, day, "12:00", "13:00"));
            assertThat(created.status()).isEqualTo(201);
            String session = created.body().path("id").asString();
            String path = "/dining/sessions/" + session;
            long auditBefore = jdbc.queryForObject("SELECT count(*) FROM audit_event", Long.class);
            var voyages = read("/dining/voyages", cookie);
            assertThat(voyages.status()).isEqualTo(200);
            assertThat(voyages.body().path("items")).extracting(item -> item.path("id").asString()).contains(voyage.toString());
            var listed = request("GET", sessions, cookie, null, Map.of("voyageId", voyage));
            assertThat(listed.status()).isEqualTo(200);
            assertThat(listed.body().path("items")).containsExactly(created.body());
            assertThat(read(path + "/reservations", cookie).status()).isEqualTo(200);
            assertThat(read(path + "/reservations", sessionCookie).status()).isEqualTo(403);
            assertThat(request("GET", "/dining/restaurants/" + otherRestaurant + "/sessions", cookie, null,
                    Map.of("voyageId", voyage)).status()).isEqualTo(403);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event", Long.class)).isEqualTo(auditBefore);

            var create = write("POST", sessions, cookie, diningSessionRequest(voyage, day, "14:00", "15:00"));
            assertThat(create.status()).isEqualTo(403);
            assertThat(create.body().path("code").asString()).isEqualTo("ACCESS_DENIED");
            var edit = diningSessionRequest(voyage, day, "12:00", "13:00");
            edit.put("expectedRevision", 0);
            edit.put("seats", 200);
            assertThat(write("PUT", path, cookie, edit).status()).isEqualTo(403);
            assertThat(write("POST", path + "/delete", cookie,
                    Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 0, "confirmed", true)).status()).isEqualTo(403);
            var copy = Map.of("voyageId", voyage, "items", List.of(diningBatchItem(day.plusDays(1), "12:00", "13:00")),
                    "mutationId", UUID.randomUUID());
            assertThat(write("POST", sessions + "/batch-preview", cookie, copy).status()).isEqualTo(403);
            assertThat(write("POST", sessions + "/batch", cookie, copy).status()).isEqualTo(403);
            assertThat(jdbc.queryForList("""
                    SELECT action FROM audit_event WHERE actor_staff_id=? AND outcome='DENIED' AND reason_code='ACCESS_DENIED'
                    """, String.class, staff)).containsExactlyInAnyOrder("DINING_SESSION_CREATE", "DINING_SESSION_CREATE",
                            "DINING_SESSION_CHANGE", "DINING_SESSION_DELETE");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event", Long.class)).isEqualTo(auditBefore + 4);
            assertThat(readDiningCount(restaurant)).isEqualTo(1);
            assertThat(request("GET", sessions, cookie, null, Map.of("voyageId", voyage)).body().path("items"))
                    .containsExactly(created.body());

            jdbc.update("DELETE FROM staff_role_permission WHERE role_id=?::uuid AND permission='dining.reservations.access'",
                    reservationRole.path("id").asString());
            assertThat(read("/dining/restaurants", cookie).body().path("items")).isEmpty();
            assertThat(read("/dining/voyages", cookie).status()).isEqualTo(403);
            assertThat(request("GET", sessions, cookie, null, Map.of("voyageId", voyage)).status()).isEqualTo(403);
            assertThat(read(path + "/reservations", cookie).status()).isEqualTo(403);
        });
    }

    @Test
    void sessionReservationsRequireTheCurrentPermissionAtTheSessionsRestaurant() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String cookie = login(staff, PASSWORD);
        String restaurant = restaurant();
        String otherRestaurant = restaurant();
        var sessionRole = role(admin, "dining.sessions.manage");
        var reservationRole = role(admin, "dining.reservations.access");
        assertThat(assign(admin, staff, restaurant, sessionRole.path("id").asString(), 0).status()).isEqualTo(200);
        assertThat(assign(admin, staff, otherRestaurant, reservationRole.path("id").asString(), 1).status()).isEqualTo(200);
        var visible = read("/dining/restaurants", cookie).body().path("items");
        assertThat(visible).extracting(item -> item.path("id").asString()).containsExactlyInAnyOrder(restaurant, otherRestaurant);
        assertThat(visible).allSatisfy(item -> {
            boolean sessionsManage = item.path("id").asString().equals(restaurant);
            assertThat(item.path("sessionsManage").asBoolean()).isEqualTo(sessionsManage);
            assertThat(item.path("reservationsAccess").asBoolean()).isEqualTo(!sessionsManage);
        });
        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            String session = write("POST", "/dining/restaurants/" + restaurant + "/sessions", cookie,
                    diningSessionRequest(voyage, day, "12:00", "13:00")).body().path("id").asString();
            String path = "/dining/sessions/" + session + "/reservations";
            assertThat(read(path, null).status()).isEqualTo(401);
            assertThat(read(path, cookie).body().path("code").asString()).isEqualTo("ACCESS_DENIED");
            assertThat(read(path, cookie).status()).isEqualTo(403);
            assertThat(read(path, admin).status()).isEqualTo(403);
            assertThat(assign(admin, staff, restaurant, reservationRole.path("id").asString(), 2).status()).isEqualTo(200);
            long auditBefore = jdbc.queryForObject("SELECT count(*) FROM audit_event", Long.class);
            var result = read(path, cookie);
            assertThat(result.status()).as(result.body().toString()).isEqualTo(200);
            assertThat(result.body().propertyNames()).containsExactlyInAnyOrder("session", "activePlaces", "seatsLeft", "items");
            assertThat(result.body().path("session").path("id").asString()).isEqualTo(session);
            assertThat(result.body().path("items")).isEmpty();
            assertThat(result.body().path("activePlaces").asInt()).isZero();
            assertThat(result.body().path("seatsLeft").asInt()).isEqualTo(150);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event", Long.class)).isEqualTo(auditBefore);
            assertThat(read("/dining/restaurants", cookie).body().path("items")).hasSize(2).allSatisfy(item -> {
                assertThat(item.path("sessionsManage").asBoolean()).isFalse();
                assertThat(item.path("reservationsAccess").asBoolean()).isTrue();
            });
            assertThat(assign(admin, staff, restaurant, sessionRole.path("id").asString(), 3).status()).isEqualTo(200);
            assertThat(read(path, cookie).status()).isEqualTo(403);
            assertThat(read("/dining/sessions/" + UUID.randomUUID() + "/reservations", cookie).status()).isEqualTo(404);
            assertThat(read("/dining/sessions/invalid/reservations", cookie).status()).isEqualTo(400);
            var api = read("/openapi", null).body().path("paths").path("/api/v1/staff/dining/sessions/{sessionId}/reservations").path("get");
            assertThat(api.path("security").get(0).has("staffSession")).isTrue();
            assertThat(api.path("parameters")).extracting(item -> item.path("name").asString()).containsExactly("sessionId");
        });
    }

    @Test
    void staffReservationsExposeOnlyNamesAndCountOnlyActivePlacesWithoutWrites() {
        String admin = diningAdmin();
        String staff = permanent(false);
        String cookie = login(staff, PASSWORD);
        String restaurant = restaurant();
        var sessionRole = role(admin, "dining.sessions.manage");
        assertThat(assign(admin, staff, restaurant, sessionRole.path("id").asString(), 0).status()).isEqualTo(200);
        jdbc.update("INSERT INTO staff_role_permission(role_id,venue_type,permission) VALUES (?::uuid,'RESTAURANT','dining.reservations.access')",
                sessionRole.path("id").asString());
        assertThat(read("/dining/restaurants", cookie).body().path("items").get(0).path("sessionsManage").asBoolean()).isTrue();
        assertThat(read("/dining/restaurants", cookie).body().path("items").get(0).path("reservationsAccess").asBoolean()).isTrue();
        assertThat(read("/dining/restaurants", admin).body().path("items")).allSatisfy(item -> {
            assertThat(item.path("sessionsManage").asBoolean()).isFalse();
            assertThat(item.path("reservationsAccess").asBoolean()).isFalse();
        });
        withDiningVoyage("Asia/Kuala_Lumpur", (voyage, day) -> {
            var created = write("POST", "/dining/restaurants/" + restaurant + "/sessions", cookie,
                    diningSessionRequest(voyage, day, "12:00", "13:00"));
            UUID session = UUID.fromString(created.body().path("id").asString());
            new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(status -> {
                status.setRollbackOnly();
                UUID ada = UUID.randomUUID();
                UUID group = jdbc.queryForObject("""
                        INSERT INTO passenger_booking_group(voyage_id,booking_reference,primary_passenger_id) VALUES (?,?,?) RETURNING id
                        """, UUID.class, voyage, "R07-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), ada);
                jdbc.update("""
                        INSERT INTO passenger_passenger(id,booking_group_id,given_name,surname,birth_date,participation_active,onboard)
                        VALUES (?,?,'Ada','Fictional','1980-01-01',true,true)
                        """, ada, group);
                UUID faye = staffReservationPerson(group, "Faye", day.minusYears(30));
                UUID gus = staffReservationPerson(group, "Gus", day.minusYears(10));
                UUID removed = staffReservationPerson(group, "Removed", day.minusYears(30));
                UUID cancelled = staffReservationPerson(group, "Cancelled", day.minusYears(30));
                UUID reservation = jdbc.queryForObject("""
                        INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id
                        """, UUID.class, session, ada, faye);
                for (UUID person : List.of(faye, gus, removed)) {
                    jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                            reservation, session, person);
                }
                jdbc.update("UPDATE dining_reservation_attendee SET status='REMOVED',removed_at=clock_timestamp() WHERE passenger_id=?", removed);
                UUID other = jdbc.queryForObject("""
                        INSERT INTO dining_reservation(session_id,created_by,manager_id,status,cancelled_at)
                        VALUES (?,?,?,'CANCELLED',clock_timestamp()) RETURNING id
                        """, UUID.class, session, ada, ada);
                jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id,status) VALUES (?,?,?,'CANCELLED')",
                        other, session, cancelled);
                long auditBefore = jdbc.queryForObject("SELECT count(*) FROM audit_event", Long.class);
                long historyBefore = jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history", Long.class);
                var result = read("/dining/sessions/" + session + "/reservations", cookie);
                assertThat(result.status()).as(result.body().toString()).isEqualTo(200);
                assertThat(result.body().path("session").propertyNames()).containsExactlyInAnyOrder(created.body().propertyNames().toArray(String[]::new));
                assertThat(result.body().path("activePlaces").asInt()).isEqualTo(2);
                assertThat(result.body().path("session").path("activePlaces").asInt()).isEqualTo(2);
                assertThat(result.body().path("session").path("hadReservations").asBoolean()).isTrue();
                assertThat(result.body().path("seatsLeft").asInt()).isEqualTo(148);
                assertThat(result.body().path("items")).hasSize(1);
                var item = result.body().path("items").get(0);
                assertThat(item.propertyNames()).containsExactlyInAnyOrder("id", "createdBy", "manager", "attendees", "seats");
                assertThat(item.path("id").asString()).isEqualTo(reservation.toString());
                assertThat(item.path("createdBy")).isEqualTo(mapper.valueToTree(Map.of("givenName", "Ada", "surname", "Fictional")));
                assertThat(item.path("manager")).isEqualTo(mapper.valueToTree(Map.of("givenName", "Faye", "surname", "Fictional")));
                assertThat(item.path("attendees")).isEqualTo(mapper.valueToTree(List.of(
                        Map.of("givenName", "Faye", "surname", "Fictional", "minor", false),
                        Map.of("givenName", "Gus", "surname", "Fictional", "minor", true))));
                assertThat(item.path("seats").asInt()).isEqualTo(2);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event", Long.class)).isEqualTo(auditBefore);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history", Long.class)).isEqualTo(historyBefore);
                assertThat(jdbc.queryForObject("SELECT revision FROM dining_reservation WHERE id=?", Long.class, reservation)).isZero();
                assertThat(read("/dining/sessions/" + session + "/reservations", cookie).body()).isEqualTo(result.body());
            });
        });
    }

    private UUID staffReservationPerson(UUID group, String name, LocalDate birthDate) {
        return jdbc.queryForObject("""
                INSERT INTO passenger_passenger(booking_group_id,given_name,surname,birth_date,participation_active,onboard)
                VALUES (?,?,'Fictional',?,true,true) RETURNING id
                """, UUID.class, group, name, birthDate);
    }

    private static Map<String, Object> diningSessionRequest(UUID voyage, LocalDate day, String start, String end) {
        return new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID(), "voyageId", voyage, "sessionDate", day.toString(),
                "mealPeriod", "LUNCH", "localStart", start, "localEnd", end, "seats", 150, "admissionType", "RESERVATION_ONLY"));
    }

    private void assertDiningField(String sessions, String manager, Map<String, ?> input, String field) {
        var rejected = write("POST", sessions, manager, input);
        assertThat(rejected.status()).isEqualTo(400);
        assertThat(rejected.body().path("fields").get(0).asString()).isEqualTo(field);
    }

    private void withDiningVoyage(String timezone, java.util.function.BiConsumer<UUID, LocalDate> test) {
        var addedShips = jdbc.queryForList("INSERT INTO voyage_ship(name) VALUES ('Dining test ship') "
                + "ON CONFLICT (singleton) DO NOTHING RETURNING id", UUID.class);
        UUID ship = jdbc.queryForObject("SELECT id FROM voyage_ship", UUID.class);
        LocalDate day = jdbc.queryForObject("SELECT (now() AT TIME ZONE ?)::date + 2", LocalDate.class, timezone);
        UUID voyage = jdbc.queryForObject("""
                INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone)
                VALUES (?,'Dining test voyage',?,?,'ACTIVE',?) RETURNING id
                """, UUID.class, ship, day.minusDays(4), day.plusDays(2), timezone);
        try {
            test.accept(voyage, day);
        } finally {
            jdbc.update("DELETE FROM dining_session WHERE voyage_id=?", voyage);
            jdbc.update("DELETE FROM voyage_voyage WHERE id=?", voyage);
            if (!addedShips.isEmpty()) {
                jdbc.update("DELETE FROM voyage_ship WHERE id=?", ship);
            }
        }
    }
}
