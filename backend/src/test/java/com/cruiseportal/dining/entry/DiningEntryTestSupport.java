package com.cruiseportal.dining.entry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningLocks;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.dining.reservation.ReservationServices;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

abstract class DiningEntryTestSupport {
    final ObjectMapper mapper = new ObjectMapper();
    final ThreadLocal<UUID> viewer = new ThreadLocal<>();
    final Map<String, UUID> cards = new HashMap<>();
    JdbcTemplate jdbc;
    DataSourceTransactionManager manager;
    DiningSessionRepository store;
    RestaurantRepository restaurants;
    ReservationServices.Commands reservations;
    ReservationQueryService queries;
    DiningEntryService service;
    PassengerAccess passengers;
    StaffAccess staff;
    AuditTrail audit;
    UUID voyage;
    UUID group;
    UUID actor;
    String timezone;
    String database;
    String databaseUrl;

    @BeforeEach
    void setupDatabase() throws Exception {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        assertThat(url).endsWith("/cruise_portal_test");
        database = "entry_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var db = DriverManager.getConnection(url, username(), password()); var statement = db.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        databaseUrl = url.substring(0, url.lastIndexOf('/') + 1) + database;
        Flyway.configure().dataSource(databaseUrl, username(), password()).locations("classpath:db/migration").load().migrate();
        var source = new DriverManagerDataSource(databaseUrl, username(), password());
        jdbc = new JdbcTemplate(source);
        manager = new DataSourceTransactionManager(source);
        store = new DiningSessionRepository(jdbc, mapper);
        restaurants = new RestaurantRepository(jdbc);
        staff = mock(StaffAccess.class);
        actor = staffAccount();
        var identity = new StaffActor(actor, jdbc.queryForObject("SELECT staff_id FROM staff_account WHERE id=?", String.class, actor));
        when(staff.currentActor()).thenReturn(identity);
        when(staff.requireVenuePermission(any(), any())).thenReturn(identity);
        when(staff.displayName(any())).thenReturn("Sam Lee");
        audit = mock(AuditTrail.class);
        doAnswer(call -> {
            AuditEventDetails event = call.getArgument(0);
            jdbc.update("""
                    INSERT INTO audit_event(occurred_at,actor_account_id,actor_staff_id,action,target_type,target_id,outcome,request_id,reason_code,target_revision)
                    VALUES (?,?,?,?,?,?,?,?,?,?)
                    """, Timestamp.from(event.occurredAt()), event.actorAccountId(), event.actorStaffId(), event.action(), event.targetType(),
                    event.targetId(), event.outcome(), event.requestId(), event.reasonCode(), event.targetRevision());
            return null;
        }).when(audit).append(any());
        // Keep every relative test session within one local date, independently of the test runner's clock.
        int offset = 12 - Instant.now().atZone(ZoneId.of("UTC")).getHour();
        timezone = "Etc/GMT" + (offset == 0 ? "" : offset > 0 ? "-" + offset : "+" + -offset);
        jdbc.update("INSERT INTO voyage_ship(name) VALUES ('Fictional entry ship')");
        var today = now().atZone(ZoneId.of(timezone)).toLocalDate();
        voyage = jdbc.queryForObject("""
                INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone)
                SELECT id,'Fictional entry voyage',?,?,'ACTIVE',? FROM voyage_ship RETURNING id
                """, UUID.class, today.minusDays(2), today.plusDays(5), timezone);
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            UUID primary = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            group = jdbc.queryForObject("INSERT INTO passenger_booking_group(voyage_id,booking_reference,primary_passenger_id) VALUES (?,'ENTRY-TEST',?) RETURNING id", UUID.class, voyage, primary);
            jdbc.update("INSERT INTO passenger_passenger(id,booking_group_id,given_name,surname,birth_date,participation_active,onboard) VALUES (?,?,'Fixture','Manager','1990-01-01',true,true)", primary, group);
        });
        passengers = mock(PassengerAccess.class);
        when(passengers.currentPassengerId()).thenAnswer(call -> Optional.ofNullable(viewer.get()));
        when(passengers.eligibility(anyList())).thenAnswer(call -> {
            List<UUID> ids = call.getArgument(0);
            return ids.stream().distinct().flatMap(id -> jdbc.query("SELECT * FROM passenger_passenger WHERE id=?", (rs, n) ->
                    new PassengerAccess.Eligibility(id, group, voyage, rs.getString("given_name"), rs.getString("surname"),
                            rs.getObject("birth_date", LocalDate.class).isBefore(today.minusYears(18)), rs.getBoolean("participation_active")), id).stream()).toList();
        });
        when(passengers.findByCard(any(), any())).thenAnswer(call -> {
            UUID id = cards.get(call.getArgument(0));
            if (id == null || !voyage.equals(call.getArgument(1))) {
                return Optional.empty();
            }
            var person = passengers.eligibility(List.of(id)).getFirst();
            return Optional.of(new PassengerAccess.CardHolder(id, person.givenName(), person.surname(), !person.adult(), person.eligible()));
        });
        when(passengers.cardHolder(any(), any())).thenAnswer(call -> {
            var people = passengers.eligibility(List.of(call.<UUID>getArgument(0)));
            if (people.isEmpty() || !voyage.equals(call.getArgument(1))) {
                return Optional.empty();
            }
            var person = people.getFirst();
            return Optional.of(new PassengerAccess.CardHolder(person.passengerId(), person.givenName(), person.surname(), !person.adult(), person.eligible()));
        });
        var locks = new DiningLocks(jdbc);
        var savepoint = new DiningSavepoint(manager);
        var services = ReservationServices.create(jdbc, store, restaurants, locks, savepoint, passengers,
                mock(com.cruiseportal.voyage.api.VoyageDirectory.class), staff, mapper);
        reservations = services.commands();
        queries = services.queries();
        service = new DiningEntryService(new DiningEntryRepository(jdbc), store, restaurants, locks, savepoint,
                passengers, staff, audit, mapper);
    }

    @AfterEach
    void dropDatabase() throws Exception {
        viewer.remove();
        if (database != null) {
            try (var db = DriverManager.getConnection(System.getenv("SPRING_DATASOURCE_URL"), username(), password()); var statement = db.createStatement()) {
                statement.execute("DROP DATABASE " + database + " WITH (FORCE)");
            }
        }
    }

    UUID staffAccount() {
        return new TransactionTemplate(manager).execute(status -> {
            var created = jdbc.queryForMap("INSERT INTO staff_account(state) VALUES ('ACTIVE') RETURNING id,staff_id");
            UUID id = (UUID) created.get("id");
            jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) db -> {
                com.cruiseportal.staffaccess.StaffFixtureSupport.completeNamed(db, id, created.get("staff_id").toString(), "Fictional Entry Staff", false);
                return null;
            });
            return id;
        });
    }

    UUID passenger(String name) {
        UUID id = jdbc.queryForObject("""
                INSERT INTO passenger_passenger(booking_group_id,given_name,surname,birth_date,participation_active,onboard)
                VALUES (?,?,'Example','1990-01-01',true,true) RETURNING id
                """, UUID.class, group, name);
        cards.put(name, id);
        return id;
    }

    UUID session(int offsetMinutes, int seats, String admission) {
        UUID restaurant = jdbc.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "Fictional " + UUID.randomUUID());
        var start = LocalDateTime.ofInstant(now().plusSeconds(offsetMinutes * 60L), ZoneId.of(timezone));
        var end = start.plusMinutes(105);
        return jdbc.queryForObject("""
                INSERT INTO dining_session(restaurant_id,voyage_id,session_date,meal_period,local_start,local_end,timezone,seats,admission_type,booking_closes_local)
                VALUES (?,?,?,'DINNER',?,?,?,?,?,?) RETURNING id
                """, UUID.class, restaurant, voyage, start.toLocalDate(), start.toLocalTime(), end.toLocalTime(), timezone, seats, admission,
                "WALK_IN_ONLY".equals(admission) ? null : start);
    }

    UUID reserve(UUID session, UUID... people) {
        UUID id = jdbc.queryForObject("INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id", UUID.class, session, people[0], people[0]);
        for (UUID person : people) {
            jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)", id, session, person);
        }
        return id;
    }

    UUID attendee(UUID session, UUID passenger) {
        return jdbc.queryForObject("SELECT id FROM dining_reservation_attendee WHERE session_id=? AND passenger_id=?", UUID.class, session, passenger);
    }

    JsonNode scan(UUID session, String card) {
        return call(session, "scan", Map.of("credential", card));
    }

    JsonNode admit(UUID session, JsonNode scan) {
        return call(session, "admit", Map.of("scanId", scan.path("scanId").asString()));
    }

    JsonNode release(UUID session, UUID attendee, UUID mutation) {
        return call(session, "release", Map.of("attendeeId", attendee, "mutationId", mutation));
    }

    JsonNode page(UUID session) {
        return call(session, "", null);
    }

    JsonNode call(UUID session, String action, Map<String, ?> body) {
        return new TransactionTemplate(manager).execute(status -> {
            try {
                Object result = switch (action) {
                    case "" -> DiningEntryController.toPageResponse(service.page(session));
                    case "scan" -> DiningEntryController.toOutcomeResponse(service.scan(
                            session, body.get("credential") instanceof String value ? value : null, UUID.randomUUID()));
                    case "admit" -> DiningEntryController.toOutcomeResponse(service.admit(
                            session, toUuid(body.get("scanId")),
                            body.get("reason") instanceof String value ? value : null, UUID.randomUUID()));
                    case "release" -> DiningEntryController.toReleaseResponse(service.release(
                            session, toUuid(body.get("mutationId")), toUuid(body.get("attendeeId")), UUID.randomUUID()));
                    default -> throw new IllegalArgumentException("Unknown action: " + action);
                };
                return mapper.valueToTree(result);
            } catch (DiningProblem failure) {
                return mapper.valueToTree(failure.response(UUID.randomUUID()).body());
            }
        });
    }

    private static UUID toUuid(Object value) {
        if (value instanceof UUID id) {
            return id;
        }
        return value instanceof String text ? UUID.fromString(text) : null;
    }

    JsonNode reservation(UUID session, UUID person) {
        viewer.set(person);
        return new TransactionTemplate(manager).execute(status -> {
            try {
                return mapper.valueToTree(reservations.create(UUID.randomUUID(), session, List.of(person)));
            } catch (DiningProblem failure) {
                return mapper.valueToTree(failure.response(UUID.randomUUID()).body());
            }
        });
    }

    List<JsonNode> race(Callable<JsonNode> first, Callable<JsonNode> second) throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            var one = executor.submit(() -> {
                gate.await();
                return first.call();
            });
            var two = executor.submit(() -> {
                gate.await();
                return second.call();
            });
            gate.countDown();
            return List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
        }
    }

    Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    private static String username() {
        return System.getenv("SPRING_DATASOURCE_USERNAME");
    }

    private static String password() {
        return System.getenv("SPRING_DATASOURCE_PASSWORD");
    }
}
