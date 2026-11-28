package com.cruiseportal.dining;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cruiseportal.dining.reservation.ReservationServices;
import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Counts the SQL statements of the passenger dining reads against the window and reservation size (ARC-04). */
class PassengerDiningReadQueryTests {
    private final String adminUrl = System.getenv("SPRING_DATASOURCE_URL");
    private final String username = System.getenv("SPRING_DATASOURCE_USERNAME");
    private final String password = System.getenv("SPRING_DATASOURCE_PASSWORD");
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger statements = new AtomicInteger();
    private final AtomicInteger eligibilityCalls = new AtomicInteger();
    private String database;
    private SingleConnectionDataSource plainSource;
    private SingleConnectionDataSource countedSource;
    private JdbcTemplate fixtures;
    private PassengerDiningApi api;
    private ReservationQueryService plans;
    private UUID voyage;
    private UUID ada;
    private LocalDate today;
    private int restaurants;
    private String timezone;

    @BeforeEach
    void createDisposableDatabase() throws Exception {
        assertThat(adminUrl).endsWith("/cruise_portal_test");
        database = "dining_read_query_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var db = DriverManager.getConnection(adminUrl, username, password); var statement = db.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        String url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database;
        Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration").load().migrate();
        plainSource = new SingleConnectionDataSource(url, username, password, true);
        countedSource = new SingleConnectionDataSource(url, username, password, true);
        fixtures = new JdbcTemplate(plainSource);
        String foundation = new ClassPathResource("fixtures/F04__fictional_foundation.sql").getContentAsString(StandardCharsets.UTF_8);
        new TransactionTemplate(new DataSourceTransactionManager(plainSource)).executeWithoutResult(status -> fixtures.execute(foundation));
        ada = fixtures.queryForObject("SELECT id FROM passenger_passenger WHERE given_name='Ada'", UUID.class);
        voyage = fixtures.queryForObject("""
                SELECT g.voyage_id FROM passenger_passenger p JOIN passenger_booking_group g ON g.id=p.booking_group_id WHERE p.id=?
                """, UUID.class, ada);
        var schedule = fixtures.queryForObject("SELECT * FROM voyage_voyage WHERE id=?", (rs, n) -> new VoyageDirectory.Schedule(voyage,
                rs.getString("name"), rs.getObject("start_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                rs.getString("status"), rs.getString("ship_timezone")), voyage);
        timezone = schedule.shipTimezone();
        today = fixtures.queryForObject("SELECT (clock_timestamp() AT TIME ZONE ?)::date", LocalDate.class, timezone);
        UUID group = fixtures.queryForObject("SELECT booking_group_id FROM passenger_passenger WHERE id=?", UUID.class, ada);

        var passengers = mock(PassengerAccess.class);
        when(passengers.currentPassengerId()).thenReturn(Optional.of(ada));
        when(passengers.currentVoyageId()).thenReturn(Optional.of(voyage));
        when(passengers.eligibility(anyList())).thenAnswer(call -> {
            eligibilityCalls.incrementAndGet();
            List<UUID> ids = call.getArgument(0);
            return ids.stream().distinct().flatMap(id -> fixtures.query("SELECT * FROM passenger_passenger WHERE id=?", (rs, n) ->
                    new PassengerAccess.Eligibility(id, group, voyage, rs.getString("given_name"), rs.getString("surname"),
                            !rs.getObject("birth_date", LocalDate.class).isAfter(today.minusYears(18)),
                            rs.getBoolean("participation_active")), id).stream()).toList();
        });
        var voyages = mock(VoyageDirectory.class);
        when(voyages.find(voyage)).thenReturn(Optional.of(schedule));

        var jdbc = new JdbcTemplate(counting(countedSource));
        var store = new DiningStore(jdbc);
        var services = ReservationServices.create(jdbc, store, new DiningLocks(jdbc), new DiningSavepoint(new DataSourceTransactionManager(countedSource)),
                passengers, voyages, mock(StaffAccess.class), mapper);
        api = new PassengerDiningApi(passengers, voyages, store, jdbc, services.commands(), services.queries(), null, null);
        plans = services.queries();
    }

    @AfterEach
    void dropDisposableDatabase() throws Exception {
        if (plainSource != null) {
            plainSource.destroy();
            countedSource.destroy();
        }
        if (database != null) {
            try (var db = DriverManager.getConnection(adminUrl, username, password); var statement = db.createStatement()) {
                statement.execute("DROP DATABASE " + database + " WITH (FORCE)");
            }
        }
    }

    @Test
    void passengerDiningReadsUseAFixedNumberOfQueries() {
        var reservations = new ArrayList<UUID>(reservedSessions(1, List.of("Ada")));
        var small = counts(reservations);
        reservations.addAll(reservedSessions(29, List.of("Ada", "Ben", "Faye", "Gus")));
        assertThat(mapper.valueToTree(api.handle("GET", "/dining/sessions", null, UUID.randomUUID()).body()).path("items").size())
                .isEqualTo(30);
        // 30 sessions in the window, and a reservation read with 4 attendees instead of 1.
        assertThat(counts(reservations)).isEqualTo(small);
    }

    /** Returns the SQL statement count and the passenger lookup count of each read. The read uses the newest reservation. */
    private Map<String, List<Integer>> counts(List<UUID> reservations) {
        var result = new LinkedHashMap<String, List<Integer>>();
        result.put("window", count(() -> api.handle("GET", "/dining/sessions", null, UUID.randomUUID())));
        result.put("itinerary", count(() -> plans.itinerary(ada)));
        result.put("managed", count(() -> plans.managed(ada)));
        result.put("reservation read", count(() -> read(reservations.getLast())));
        return result;
    }

    private com.cruiseportal.passenger.api.PassengerRouteHandler.Response read(UUID reservation) {
        return api.handle("GET", "/dining/reservations/" + reservation, null, UUID.randomUUID());
    }

    private List<Integer> count(Runnable read) {
        statements.set(0);
        eligibilityCalls.set(0);
        read.run();
        return List.of(statements.get(), eligibilityCalls.get());
    }

    /** Creates sessions in the passenger window, each with one active reservation that Ada manages. */
    private List<UUID> reservedSessions(int count, List<String> attendees) {
        var ids = attendees.stream().map(name -> fixtures.queryForObject("SELECT id FROM passenger_passenger WHERE given_name=?", UUID.class, name)).toList();
        var result = new ArrayList<UUID>();
        for (int index = 0; index < count; index++) {
            UUID restaurant = fixtures.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class,
                    "Fictional read %02d".formatted(restaurants++));
            var start = LocalTime.of(8 + index % 12, 0);
            UUID session = fixtures.queryForObject("""
                    INSERT INTO dining_session(restaurant_id,voyage_id,session_date,local_start,local_end,timezone,meal_period,seats,admission_type)
                    VALUES (?,?,?,?,?,?,'DINNER',40,'RESERVATION_ONLY') RETURNING id
                    """, UUID.class, restaurant, voyage, today.plusDays(1 + index % 2), start, start.plusMinutes(45), timezone);
            UUID reservation = fixtures.queryForObject("INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id",
                    UUID.class, session, ada, ada);
            for (UUID attendee : ids) {
                fixtures.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                        reservation, session, attendee);
            }
            result.add(reservation);
        }
        return result;
    }

    private DataSource counting(DataSource source) {
        return (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
            Object result = invoke(method, source, args);
            if (!(result instanceof Connection connection)) {
                return result;
            }
            return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Connection.class}, (inner, call, values) -> {
                if (List.of("prepareStatement", "createStatement", "prepareCall").contains(call.getName())) {
                    statements.incrementAndGet();
                }
                return invoke(call, connection, values);
            });
        });
    }

    private static Object invoke(java.lang.reflect.Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
