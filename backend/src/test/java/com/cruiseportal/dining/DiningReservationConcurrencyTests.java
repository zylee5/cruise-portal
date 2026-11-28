package com.cruiseportal.dining;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cruiseportal.dining.reservation.ReservationCommandService;
import com.cruiseportal.dining.reservation.ReservationServices;
import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerRouteHandler.Response;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

class DiningReservationConcurrencyTests {
    private final String adminUrl = System.getenv("SPRING_DATASOURCE_URL");
    private final String username = System.getenv("SPRING_DATASOURCE_USERNAME");
    private final String password = System.getenv("SPRING_DATASOURCE_PASSWORD");
    private final ObjectMapper mapper = new ObjectMapper();
    private String database;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private DataSourceTransactionManager transactionManager;
    private DiningStore store;
    private UUID voyage;
    private UUID ada;
    private UUID ben;
    private UUID group;
    private LocalDate day;

    @BeforeEach
    void createDisposableDatabase() throws Exception {
        assertThat(adminUrl).endsWith("/cruise_portal_test");
        database = "dining_reservation_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var db = DriverManager.getConnection(adminUrl, username, password); var statement = db.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        String url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database;
        Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration").load().migrate();
        var source = new DriverManagerDataSource(url, username, password);
        jdbc = new JdbcTemplate(source);
        transactionManager = new DataSourceTransactionManager(source);
        transactions = new TransactionTemplate(transactionManager);
        store = new DiningStore(jdbc);
        String fixtures = new ClassPathResource("fixtures/F04__fictional_foundation.sql").getContentAsString(StandardCharsets.UTF_8);
        transactions.executeWithoutResult(status -> jdbc.execute(fixtures));
        ada = passenger("Ada");
        ben = passenger("Ben");
        group = jdbc.queryForObject("SELECT booking_group_id FROM passenger_passenger WHERE id=?", UUID.class, ada);
        voyage = jdbc.queryForObject("SELECT voyage_id FROM passenger_booking_group WHERE id=?", UUID.class, group);
        day = jdbc.queryForObject("SELECT (clock_timestamp() AT TIME ZONE 'Asia/Kuala_Lumpur')::date + 1", LocalDate.class);
    }

    @AfterEach
    void dropDisposableDatabase() throws Exception {
        if (database != null) {
            try (var db = DriverManager.getConnection(adminUrl, username, password); var statement = db.createStatement()) {
                statement.execute("DROP DATABASE " + database + " WITH (FORCE)");
            }
        }
    }

    @Test
    void twoPassengersCompetingForTheLastSeatCannotOverbook() throws Exception {
        UUID session = session("18:00", "20:00", 1);
        var results = race(ada, session, ben, session);
        assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(201, 409);
        assertThat(code(failure(results))).isEqualTo("NOT_ENOUGH_SEATS");
        assertThat(mapper.valueToTree(failure(results).body()).path("seatsLeft").asInt()).isZero();
        assertThat(store.activePlaces(session)).isEqualTo(1);
        assertOneSuccessfulWrite();
    }

    @Test
    void onePassengerCompetingForOverlappingSessionsCannotHoldBothPlaces() throws Exception {
        UUID first = session("18:00", "20:00", 5);
        UUID second = session("19:00", "21:00", 5);
        var results = race(ada, first, ada, second);
        assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(201, 409);
        assertThat(code(failure(results))).isEqualTo("DINING_LIMIT");
        assertThat(mapper.valueToTree(failure(results).body()).path("attendees").get(0).path("reason").asString()).isEqualTo("OVERLAP");
        assertThat(store.activePlaces(first) + store.activePlaces(second)).isEqualTo(1);
        assertOneSuccessfulWrite();
    }

    @Test
    void simultaneousRetriesReturnOneSavedResponse() throws Exception {
        UUID session = session("18:00", "20:00", 5);
        UUID mutation = UUID.randomUUID();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var one = executor.submit(() -> reserve(start, ada, session, mutation));
            var two = executor.submit(() -> reserve(start, ada, session, mutation));
            start.countDown();
            var first = one.get(30, TimeUnit.SECONDS);
            var second = two.get(30, TimeUnit.SECONDS);
            assertThat(first.status()).isEqualTo(201);
            assertThat(second.status()).isEqualTo(201);
            assertThat((Object) mapper.valueToTree(first.body())).isEqualTo(mapper.valueToTree(second.body()));
            assertThat(mapper.writeValueAsString(first.body())).isEqualTo(mapper.writeValueAsString(second.body()));
            String saved = jdbc.queryForObject("SELECT result_body FROM dining_passenger_receipt WHERE passenger_id=? AND mutation_id=?",
                    String.class, ada, mutation);
            assertThat((Object) mapper.valueToTree(first.body())).isEqualTo(mapper.readTree(saved));
        }
        assertOneSuccessfulWrite();
    }

    @Test
    void overlappingGroupRequestsWithReversedAttendeeOrderCannotDeadlockOrReserveTwice() throws Exception {
        UUID firstSession = session("18:00", "20:00", 5);
        UUID secondSession = session("19:00", "21:00", 5);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var one = executor.submit(() -> reserve(start, ada, firstSession, UUID.randomUUID(), List.of(ada, ben)));
            var two = executor.submit(() -> reserve(start, ben, secondSession, UUID.randomUUID(), List.of(ben, ada)));
            start.countDown();
            var results = List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(201, 409);
            assertThat(code(failure(results))).isEqualTo("DINING_LIMIT");
            assertThat(mapper.valueToTree(failure(results).body()).path("attendees").size()).isEqualTo(2);
        }
        assertThat(store.activePlaces(firstSession) + store.activePlaces(secondSession)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt", Integer.class)).isEqualTo(1);
    }

    @Test
    void simultaneousRetriesForANonAttendingManagerReturnOneSavedReservation() throws Exception {
        UUID session = session("18:00", "20:00", 5);
        UUID mutation = UUID.randomUUID();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var one = executor.submit(() -> reserve(start, ada, session, mutation, List.of(ben)));
            var two = executor.submit(() -> reserve(start, ada, session, mutation, List.of(ben)));
            start.countDown();
            var first = one.get(30, TimeUnit.SECONDS);
            var second = two.get(30, TimeUnit.SECONDS);
            assertThat(first.status()).isEqualTo(201);
            assertThat(second.status()).isEqualTo(201);
            assertThat((Object) mapper.valueToTree(first.body())).isEqualTo(mapper.valueToTree(second.body()));
            assertThat(mapper.valueToTree(first.body()).path("viewer").path("attendee").asBoolean()).isFalse();
        }
        assertOneSuccessfulWrite();
    }

    @Test
    void databaseGuardsRejectDuplicatePlacesMismatchedSessionsAndHistoryMutations() {
        UUID first = session("18:00", "20:00", 5);
        UUID second = session("20:00", "21:00", 5);
        var saved = transactions.execute(status -> service(ada).create(input(first, ada, UUID.randomUUID())));
        UUID reservation = UUID.fromString(mapper.valueToTree(saved.body()).path("id").asString());
        UUID other = jdbc.queryForObject("INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id",
                UUID.class, first, ada, ada);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                other, first, ada)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("dining_attendee_active_session_passenger");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                other, second, ben)).isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("dining_attendee_session_consistent");
        assertThatThrownBy(() -> jdbc.update("UPDATE dining_reservation SET session_id=? WHERE id=?", second, reservation))
                .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("dining_attendee_session_consistent");
        for (String sql : List.of("UPDATE dining_reservation_history SET action='CHANGE'", "DELETE FROM dining_reservation_history",
                "TRUNCATE dining_reservation_history")) {
            assertThatThrownBy(() -> jdbc.execute(sql)).hasMessageContaining("Dining history is immutable");
        }
        jdbc.update("UPDATE dining_reservation_attendee SET status='REMOVED' WHERE reservation_id=?", reservation);
        jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)", other, first, ada);
        assertThat(jdbc.queryForList("SELECT added_order FROM dining_reservation_attendee ORDER BY added_order", Long.class))
                .hasSize(2).isSorted().doesNotHaveDuplicates();
    }

    @Test
    void simultaneousTransferRetriesReturnOneSavedResultAfterNonAttendingManagerLosesAccess() throws Exception {
        UUID session = session("18:00", "20:00", 5);
        var created = transactions.execute(status -> service(ada).create(mapper.writeValueAsString(
                Map.of("mutationId", UUID.randomUUID(), "sessionId", session, "attendeeIds", List.of(ben)))));
        UUID reservation = UUID.fromString(mapper.valueToTree(created.body()).path("id").asString());
        UUID mutation = UUID.randomUUID();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var one = executor.submit(() -> transfer(start, reservation, mutation));
            var two = executor.submit(() -> transfer(start, reservation, mutation));
            start.countDown();
            var first = one.get(30, TimeUnit.SECONDS);
            var second = two.get(30, TimeUnit.SECONDS);
            assertThat(first.status()).isEqualTo(200);
            assertThat(second.status()).isEqualTo(200);
            assertThat(mapper.writeValueAsString(first.body())).isEqualTo(mapper.writeValueAsString(second.body()));
            var result = mapper.valueToTree(first.body());
            assertThat(result.path("viewer").path("manager").asBoolean()).isFalse();
            assertThat(result.path("viewer").path("attendee").asBoolean()).isFalse();
        }
        assertThat(jdbc.queryForObject("SELECT revision FROM dining_reservation WHERE id=?", Long.class, reservation)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?", Integer.class, reservation)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt", Integer.class)).isEqualTo(2);
        assertThat(store.activePlaces(session)).isEqualTo(1);
        assertThatThrownBy(() -> queries(ada).read(reservation, ada, queries(ada).now()))
                .isInstanceOfSatisfying(DiningProblem.class, problem -> assertThat(problem.code()).isEqualTo("RESERVATION_NOT_FOUND"));
    }

    @Test
    void transferChecksRevisionAfterWaitingForTheReservationLock() throws Exception {
        UUID session = session("18:00", "20:00", 5);
        var created = transactions.execute(status -> service(ada).create(mapper.writeValueAsString(
                Map.of("mutationId", UUID.randomUUID(), "sessionId", session, "attendeeIds", List.of(ada, ben)))));
        UUID reservation = UUID.fromString(mapper.valueToTree(created.body()).path("id").asString());
        UUID mutation = UUID.randomUUID();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var locked = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var started = new CountDownLatch(1);
            var holder = executor.submit(() -> transactions.executeWithoutResult(status -> {
                jdbc.queryForList("SELECT id FROM dining_reservation WHERE id=? FOR UPDATE", reservation);
                jdbc.update("UPDATE dining_reservation SET revision=revision+1 WHERE id=?", reservation);
                locked.countDown();
                try {
                    assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
            }));
            try {
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                var pending = executor.submit(() -> {
                    started.countDown();
                    return transfer(new CountDownLatch(0), reservation, mutation);
                });
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> pending.get(200, TimeUnit.MILLISECONDS)).isInstanceOf(java.util.concurrent.TimeoutException.class);
                release.countDown();
                holder.get(10, TimeUnit.SECONDS);
                var result = pending.get(10, TimeUnit.SECONDS);
                assertThat(result.status()).isEqualTo(409);
                assertThat(code(result)).isEqualTo("REVISION_CONFLICT");
                assertThat(mapper.valueToTree(result.body()).path("reservation").path("revision").asLong()).isEqualTo(1);
            } finally {
                release.countDown();
            }
        }
        assertThat(jdbc.queryForObject("SELECT manager_id FROM dining_reservation WHERE id=?", UUID.class, reservation)).isEqualTo(ada);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?", Integer.class, reservation)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?", Integer.class, mutation)).isZero();
    }

    @Test
    void twoAddsCompetingForTheLastSeatCannotOverbook() throws Exception {
        UUID slot = session("18:00", "20:00", 3);
        UUID firstId = createReservation(ada, slot, List.of(ada));
        UUID secondId = createReservation(ben, slot, List.of(ben));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var one = executor.submit(() -> add(start, ada, firstId, passenger("Faye")));
            var two = executor.submit(() -> add(start, ben, secondId, passenger("Gus")));
            start.countDown();
            var results = List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(200, 409);
            assertThat(code(failure(results))).isEqualTo("NOT_ENOUGH_SEATS");
            assertThat(mapper.valueToTree(failure(results).body()).path("seatsLeft").asInt()).isZero();
        }
        assertThat(store.activePlaces(slot)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE action='ADD'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt", Integer.class)).isEqualTo(3);
    }

    @Test
    void twoAddsToOneReservationCheckRevisionAfterTheSessionAndReservationLocks() throws Exception {
        UUID slot = session("18:00", "20:00", 5);
        UUID id = createReservation(ada, slot, List.of(ada));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var one = executor.submit(() -> add(start, ada, id, ben));
            var two = executor.submit(() -> add(start, ada, id, passenger("Faye")));
            start.countDown();
            var results = List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(200, 409);
            assertThat(code(failure(results))).isEqualTo("REVISION_CONFLICT");
            assertThat(mapper.valueToTree(failure(results).body()).path("reservation").path("revision").asLong()).isEqualTo(1);
        }
        assertThat(store.activePlaces(slot)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?", Integer.class, id)).isEqualTo(2);
    }

    @Test
    void concurrentAddsOfOnePassengerToOverlappingSessionsCannotBothSucceed() throws Exception {
        UUID first = session("18:00", "20:00", 5);
        UUID second = session("19:00", "21:00", 5);
        UUID firstId = createReservation(ada, first, List.of(ada));
        UUID secondId = createReservation(ben, second, List.of(ben));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var one = executor.submit(() -> add(start, ada, firstId, passenger("Faye")));
            var two = executor.submit(() -> add(start, ben, secondId, passenger("Faye")));
            start.countDown();
            var results = List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(200, 409);
            assertThat(code(failure(results))).isEqualTo("DINING_LIMIT");
            assertThat(mapper.valueToTree(failure(results).body()).path("attendees").get(0).path("reason").asString()).isEqualTo("OVERLAP");
        }
        assertThat(store.activePlaces(first) + store.activePlaces(second)).isEqualTo(3);
    }

    @Test
    void simultaneousLeaveRetriesReplayTheNullReservationAfterTheAttendeeLosesAccess() throws Exception {
        UUID slot = session("18:00", "20:00", 5);
        UUID id = createReservation(ada, slot, List.of(ada, ben));
        UUID mutation = UUID.randomUUID();
        String input = mapper.writeValueAsString(Map.of("mutationId", mutation, "expectedRevision", 0));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var one = executor.submit(() -> remove(start, ben, id, ben, input));
            var two = executor.submit(() -> remove(start, ben, id, ben, input));
            start.countDown();
            var first = one.get(30, TimeUnit.SECONDS);
            var second = two.get(30, TimeUnit.SECONDS);
            assertThat(first.status()).isEqualTo(200);
            assertThat(second.status()).isEqualTo(200);
            assertThat(mapper.valueToTree(first.body()).path("reservation").isNull()).isTrue();
            assertThat(mapper.writeValueAsString(first.body())).isEqualTo(mapper.writeValueAsString(second.body()));
        }
        assertThat(store.activePlaces(slot)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE action='LEAVE'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?", Integer.class, mutation)).isEqualTo(1);
    }

    @Test
    void receiptFailureRollsBackAddRemovalSuccessionAndCancellation() {
        UUID slot = session("18:00", "20:00", 5);
        UUID id = createReservation(ada, slot, List.of(ada, ben));
        var original = mapper.valueToTree(queries(ada).read(id, ada, queries(ada).now()));
        jdbc.execute("ALTER TABLE dining_passenger_receipt ADD CONSTRAINT r06_test_failure CHECK (result_status <> 200) NOT VALID");
        try {
            for (String action : List.of("ADD", "REMOVE", "LEAVE", "CANCEL")) {
                UUID mutation = UUID.randomUUID();
                String input = mapper.writeValueAsString(Map.of("mutationId", mutation, "expectedRevision", 0,
                        "attendeeIds", List.of(passenger("Faye"))));
                assertThatThrownBy(() -> transactions.execute(status -> switch (action) {
                    case "ADD" -> service(ada).add(id, input);
                    case "REMOVE" -> service(ada).remove(id, ben, input);
                    case "LEAVE" -> service(ada).remove(id, ada, input);
                    default -> service(ada).cancel(id, input);
                })).isInstanceOf(DataIntegrityViolationException.class);
                assertThat((Object) mapper.valueToTree(queries(ada).read(id, ada, queries(ada).now()))).isEqualTo(original);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?", Integer.class, id)).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?", Integer.class, mutation)).isZero();
                assertThat(store.activePlaces(slot)).isEqualTo(2);
            }
        } finally {
            jdbc.execute("ALTER TABLE dining_passenger_receipt DROP CONSTRAINT r06_test_failure");
        }
    }

    @Test
    void anInsertRejectedAfterTheFirstWriteRollsBackToTheSavepointAndTheRequestStillCommits() {
        UUID slot = session("18:00", "20:00", 5);
        UUID faye = passenger("Faye");
        // A stale active place under a cancelled header. The limit check ignores it, so only the unique index rejects Ben.
        UUID stale = jdbc.queryForObject("INSERT INTO dining_reservation(session_id,created_by,manager_id,status,cancelled_at) VALUES (?,?,?,'CANCELLED',clock_timestamp()) RETURNING id",
                UUID.class, slot, ben, ben);
        jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)", stale, slot, ben);

        assertThat(rejectedInCommittedRequest("create", () -> service(ada).create(mapper.writeValueAsString(
                Map.of("mutationId", UUID.randomUUID(), "sessionId", slot, "attendeeIds", List.of(ada, ben)))))).isEqualTo("DINING_LIMIT");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation WHERE id<>?", Integer.class, stale)).isZero();

        UUID id = createReservation(ada, slot, List.of(ada));
        assertThat(rejectedInCommittedRequest("add", () -> service(ada).add(id, mapper.writeValueAsString(
                Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 0, "attendeeIds", List.of(faye, ben)))))).isEqualTo("DINING_LIMIT");
        assertThat(jdbc.queryForList("SELECT passenger_id FROM dining_reservation_attendee WHERE reservation_id=?", UUID.class, id))
                .containsExactly(ada);
        assertThat(jdbc.queryForObject("SELECT revision FROM dining_reservation WHERE id=?", Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT name FROM restaurant WHERE name LIKE 'Fictional committed request %'", String.class))
                .containsExactlyInAnyOrder("Fictional committed request create", "Fictional committed request add");
    }

    /** Runs a write that must be rejected, then commits a marker row in the same request transaction. */
    private String rejectedInCommittedRequest(String label, java.util.function.Supplier<Response> write) {
        return transactions.execute(status -> {
            String code;
            try {
                write.get();
                code = null;
            } catch (DiningProblem problem) {
                code = problem.code();
            }
            jdbc.update("INSERT INTO restaurant(name) VALUES (?)", "Fictional committed request " + label);
            return code;
        });
    }

    private UUID createReservation(UUID actor, UUID slot, List<UUID> attendees) {
        var result = transactions.execute(status -> service(actor).create(mapper.writeValueAsString(
                Map.of("mutationId", UUID.randomUUID(), "sessionId", slot, "attendeeIds", attendees))));
        return UUID.fromString(mapper.valueToTree(result.body()).path("id").asString());
    }

    private Response add(CountDownLatch start, UUID actor, UUID id, UUID person) throws InterruptedException {
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            return transactions.execute(status -> service(actor).add(id, mapper.writeValueAsString(
                    Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 0, "attendeeIds", List.of(person)))));
        } catch (DiningProblem problem) {
            var response = problem.response(UUID.randomUUID());
            return new Response(response.status(), response.body());
        }
    }

    private Response remove(CountDownLatch start, UUID actor, UUID id, UUID person, String input) throws InterruptedException {
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            return transactions.execute(status -> service(actor).remove(id, person, input));
        } catch (DiningProblem problem) {
            var response = problem.response(UUID.randomUUID());
            return new Response(response.status(), response.body());
        }
    }

    private Response transfer(CountDownLatch start, UUID reservation, UUID mutation) throws InterruptedException {
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            return transactions.execute(status -> service(ada).transfer(reservation, mapper.writeValueAsString(
                    Map.of("mutationId", mutation, "expectedRevision", 0, "newManagerId", ben))));
        } catch (DiningProblem problem) {
            var response = problem.response(UUID.randomUUID());
            return new Response(response.status(), response.body());
        }
    }

    private List<Response> race(UUID firstActor, UUID firstSession, UUID secondActor, UUID secondSession) throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var first = executor.submit(() -> reserve(start, firstActor, firstSession, UUID.randomUUID()));
            var second = executor.submit(() -> reserve(start, secondActor, secondSession, UUID.randomUUID()));
            start.countDown();
            return List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
        }
    }

    private Response reserve(CountDownLatch start, UUID actor, UUID session, UUID mutation) throws InterruptedException {
        return reserve(start, actor, session, mutation, List.of(actor));
    }

    private Response reserve(CountDownLatch start, UUID actor, UUID session, UUID mutation, List<UUID> attendees) throws InterruptedException {
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            return transactions.execute(status -> service(actor).create(mapper.writeValueAsString(
                    Map.of("mutationId", mutation, "sessionId", session, "attendeeIds", attendees))));
        } catch (DiningProblem problem) {
            var response = problem.response(UUID.randomUUID());
            return new Response(response.status(), response.body());
        }
    }

    private ReservationCommandService service(UUID actor) {
        return services(actor).commands();
    }

    private ReservationQueryService queries(UUID actor) {
        return services(actor).queries();
    }

    private ReservationServices.Services services(UUID actor) {
        // Authentication and eligibility are covered through the HTTP chain in PassengerAuthenticationTests.
        // These tests isolate the production write transaction and real PostgreSQL locks and constraints.
        var access = mock(PassengerAccess.class);
        when(access.currentPassengerId()).thenReturn(Optional.of(actor));
        var people = List.of(new PassengerAccess.Eligibility(ada, group, voyage, "Ada", "Fictional", true, true),
                new PassengerAccess.Eligibility(ben, group, voyage, "Ben", "Fictional", true, true),
                new PassengerAccess.Eligibility(passenger("Faye"), group, voyage, "Faye", "Fictional", true, true),
                new PassengerAccess.Eligibility(passenger("Gus"), group, voyage, "Gus", "Fictional", false, true));
        when(access.eligibility(org.mockito.ArgumentMatchers.anyList())).thenAnswer(invocation -> {
            List<UUID> ids = invocation.getArgument(0);
            return people.stream().filter(person -> ids.contains(person.passengerId())).toList();
        });
        return ReservationServices.create(jdbc, store, new DiningLocks(jdbc), new DiningSavepoint(transactionManager), access,
                mock(com.cruiseportal.voyage.api.VoyageDirectory.class), mock(com.cruiseportal.staffaccess.api.StaffAccess.class), mapper);
    }

    private UUID session(String start, String end, int seats) {
        UUID restaurant = jdbc.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "Fictional " + UUID.randomUUID());
        return jdbc.queryForObject("""
                INSERT INTO dining_session(restaurant_id,voyage_id,session_date,local_start,local_end,timezone,meal_period,seats,admission_type)
                VALUES (?,?,?,?::time,?::time,'Asia/Kuala_Lumpur','DINNER',?,'RESERVATION_ONLY') RETURNING id
                """, UUID.class, restaurant, voyage, day, start, end, seats);
    }

    private UUID passenger(String name) {
        return jdbc.queryForObject("SELECT id FROM passenger_passenger WHERE given_name=?", UUID.class, name);
    }

    private String input(UUID session, UUID actor, UUID mutation) {
        return mapper.writeValueAsString(Map.of("mutationId", mutation, "sessionId", session, "attendeeIds", List.of(actor)));
    }

    private static Response failure(List<Response> results) {
        return results.stream().filter(result -> result.status() == 409).findFirst().orElseThrow();
    }

    private String code(Response response) {
        return mapper.valueToTree(response.body()).path("code").asString();
    }

    private void assertOneSuccessfulWrite() {
        for (String table : List.of("dining_reservation", "dining_reservation_attendee", "dining_reservation_history", "dining_passenger_receipt")) {
            assertThat(jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class)).as(table).isEqualTo(1);
        }
    }
}
