package com.cruiseportal;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FoundationTests {
    private final String adminUrl = System.getenv("SPRING_DATASOURCE_URL");
    private final String username = System.getenv("SPRING_DATASOURCE_USERNAME");
    private final String password = System.getenv("SPRING_DATASOURCE_PASSWORD");
    private String database;
    private String url;

    @BeforeEach
    void createDatabaseAndFixtures() throws Exception {
        assertThat(adminUrl).endsWith("/cruise_portal_test");
        database = "foundation_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = connect(adminUrl); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database;
        Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration").load().migrate();
        try (var connection = connect(url)) {
            connection.setAutoCommit(false);
            execute(connection, fixtures());
            connection.commit();
        }
    }

    @AfterEach
    void dropDatabase() throws Exception {
        if (url != null) {
            try (var connection = connect(adminUrl); var statement = connection.createStatement()) {
                statement.execute("DROP DATABASE " + database + " WITH (FORCE)");
            }
        }
    }

    private Connection connect(String jdbcUrl) throws SQLException {
        return DriverManager.getConnection(jdbcUrl, username, password);
    }

    private String fixtures() throws Exception {
        try (var stream = getClass().getResourceAsStream("/fixtures/F04__fictional_foundation.sql")) {
            assertThat(stream).isNotNull();
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private String scalar(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            assertThat(rows.next()).isTrue();
            return rows.getString(1);
        }
    }

    private String passenger(String name) {
        return "(SELECT id FROM passenger_passenger WHERE given_name = '" + name + "')";
    }

    private String cabin(String label) {
        return "(SELECT id FROM voyage_cabin WHERE label = '" + label + "')";
    }

    private String assignment(String name) {
        return "INSERT INTO passenger_cabin_assignment (passenger_id, cabin_id, assigned_at) VALUES ("
                + passenger(name) + ", " + cabin("DEMO-103") + ", clock_timestamp() + interval '2 days')";
    }

    @Test
    void fixturesRepresentVoyagesGroupsIndependentStatesAndCabinHistory() throws Exception {
        try (var connection = connect(url)) {
            assertThat(scalar(connection, "SELECT count(*) FROM voyage_ship")).isEqualTo("1");
            assertThat(scalar(connection, "SELECT count(*) FROM voyage_voyage")).isEqualTo("3");
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_passenger")).isEqualTo("7");
            assertThat(scalar(connection, """
                    SELECT count(*) FROM voyage_voyage WHERE
                        (status = 'ACTIVE' AND start_date = (now() AT TIME ZONE ship_timezone)::date - 1
                         AND end_date = start_date + 4)
                        OR (status = 'PLANNED' AND start_date = (now() AT TIME ZONE ship_timezone)::date + 25
                            AND end_date = start_date + 4)
                        OR (status = 'COMPLETED' AND start_date = (now() AT TIME ZONE ship_timezone)::date - 35
                            AND end_date = start_date + 4
                            AND NOT EXISTS (SELECT 1 FROM passenger_booking_group g WHERE g.voyage_id = voyage_voyage.id))
                    """)).isEqualTo("3");
            assertThat(scalar(connection, """
                    SELECT count(*) FROM passenger_passenger p JOIN passenger_booking_group g ON g.id = p.booking_group_id
                    JOIN voyage_voyage v ON v.id = g.voyage_id
                    WHERE v.status = 'ACTIVE' AND p.participation_active AND p.onboard
                      AND (p.given_name = 'Faye' OR (p.given_name = 'Gus' AND extract(year FROM age(v.start_date, p.birth_date)) = 10))
                    """)).isEqualTo("2");
            assertThat(scalar(connection, "SELECT count(*) FROM (SELECT booking_group_id FROM passenger_passenger "
                    + "GROUP BY booking_group_id HAVING count(*) > 1) groups")).isEqualTo("2");
            assertThat(scalar(connection, "SELECT count(DISTINCT g.voyage_id) FROM passenger_passenger p "
                    + "JOIN passenger_booking_group g ON g.id = p.booking_group_id")).isEqualTo("2");
            assertThat(scalar(connection, "SELECT count(*) FROM voyage_voyage v JOIN pg_timezone_names t "
                    + "ON v.ship_timezone = t.name")).isEqualTo("3");
            assertThat(scalar(connection, "SELECT participation_active AND onboard FROM passenger_passenger "
                    + "WHERE given_name = 'Ada'")).isEqualTo("t");
            assertThat(scalar(connection, "SELECT participation_active AND NOT onboard FROM passenger_passenger "
                    + "WHERE given_name = 'Ben'")).isEqualTo("t");
            assertThat(scalar(connection, "SELECT NOT participation_active AND NOT onboard FROM passenger_passenger "
                    + "WHERE given_name = 'Cy'")).isEqualTo("t");
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_cabin_assignment WHERE passenger_id = "
                    + passenger("Ada"))).isEqualTo("2");
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_cabin_assignment WHERE ended_at IS NULL "
                    + "AND cabin_id = " + cabin("DEMO-101"))).isEqualTo("3");
            assertThat(scalar(connection, "SELECT count(DISTINCT a.cabin_id) FROM passenger_cabin_assignment a "
                    + "JOIN passenger_passenger p ON p.id = a.passenger_id WHERE a.ended_at IS NULL "
                    + "AND p.booking_group_id = (SELECT booking_group_id FROM passenger_passenger "
                    + "WHERE given_name = 'Ada')")).isEqualTo("2");
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_cabin_assignment WHERE passenger_id = "
                    + passenger("Eli"))).isEqualTo("0");
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_cabin_assignment a "
                    + "JOIN passenger_passenger p ON p.id = a.passenger_id "
                    + "JOIN passenger_booking_group g ON g.id = p.booking_group_id "
                    + "JOIN voyage_voyage v ON v.id = g.voyage_id JOIN voyage_cabin c ON c.id = a.cabin_id "
                    + "WHERE c.ship_id <> v.ship_id")).isEqualTo("0");
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_passenger "
                    + "WHERE substring(id::text, 15, 1) = '7'")).isEqualTo("7");
            execute(connection, "UPDATE passenger_passenger SET participation_active = false WHERE given_name = 'Ada'");
            assertThat(scalar(connection, "SELECT onboard FROM passenger_passenger WHERE given_name = 'Ada'"))
                    .isEqualTo("t");
            execute(connection, "UPDATE passenger_passenger SET onboard = true WHERE given_name = 'Ben'");
            assertThat(scalar(connection, "SELECT participation_active FROM passenger_passenger WHERE given_name = 'Ben'"))
                    .isEqualTo("t");
        }
    }

    record InvalidWrite(String sql, String state, String constraint) { }

    static Stream<InvalidWrite> invalidWrites() {
        return Stream.of(
                new InvalidWrite("INSERT INTO voyage_ship (name) VALUES ('Another')", "23505", "voyage_ship_singleton_unique"),
                new InvalidWrite("UPDATE voyage_ship SET singleton = false", "23514", "voyage_ship_singleton_true"),
                new InvalidWrite("UPDATE voyage_ship SET name = E' \\t\\n'", "23514", "voyage_ship_name_nonblank"),
                new InvalidWrite("UPDATE voyage_voyage SET ship_id = uuidv7()", "23503", "voyage_voyage_ship_fk"),
                new InvalidWrite("UPDATE voyage_voyage SET end_date = start_date - 1", "23514", "voyage_voyage_dates_valid"),
                new InvalidWrite("UPDATE voyage_voyage SET status = 'UNKNOWN'", "23514", "voyage_voyage_status_valid"),
                new InvalidWrite("UPDATE voyage_voyage SET name = ''", "23514", "voyage_voyage_name_nonblank"),
                new InvalidWrite("UPDATE voyage_voyage SET ship_timezone = E'\\t'", "23514", "voyage_voyage_timezone_nonblank"),
                new InvalidWrite("UPDATE voyage_cabin SET ship_id = uuidv7()", "23503", "voyage_cabin_ship_fk"),
                new InvalidWrite("UPDATE voyage_cabin SET label = 'DUPLICATE'", "23505", "voyage_cabin_ship_label_unique"),
                new InvalidWrite("UPDATE voyage_cabin SET label = ''", "23514", "voyage_cabin_label_nonblank"),
                new InvalidWrite("UPDATE passenger_booking_group SET voyage_id = uuidv7()", "23503", "passenger_booking_group_voyage_fk"),
                new InvalidWrite("UPDATE passenger_booking_group SET booking_reference = 'DUPLICATE'", "23505", "passenger_booking_group_reference_unique"),
                new InvalidWrite("UPDATE passenger_booking_group SET booking_reference = ''", "23514", "passenger_booking_group_reference_format"),
                new InvalidWrite("UPDATE passenger_booking_group SET booking_reference = 'lowercase'",
                        "23514", "passenger_booking_group_reference_format"),
                new InvalidWrite("UPDATE passenger_passenger SET booking_group_id = uuidv7()", "23503", "passenger_passenger_group_fk"),
                new InvalidWrite("UPDATE passenger_passenger SET given_name = ''", "23514", "passenger_passenger_given_name_nonblank"),
                new InvalidWrite("UPDATE passenger_passenger SET surname = E'\\n'", "23514", "passenger_passenger_surname_nonblank"),
                new InvalidWrite("UPDATE passenger_passenger SET participation_active = NULL", "23502", "participation_active"),
                new InvalidWrite("UPDATE passenger_passenger SET onboard = NULL", "23502", "onboard"),
                new InvalidWrite("UPDATE passenger_booking_group SET primary_passenger_id = NULL", "23502", "primary_passenger_id"),
                new InvalidWrite("UPDATE passenger_cabin_assignment SET passenger_id = uuidv7()", "23503", "passenger_cabin_assignment_passenger_fk"),
                new InvalidWrite("UPDATE passenger_cabin_assignment SET cabin_id = uuidv7()", "23503", "passenger_cabin_assignment_cabin_fk"),
                new InvalidWrite("UPDATE passenger_cabin_assignment SET ended_at = assigned_at", "23514", "passenger_cabin_assignment_interval_valid"),
                new InvalidWrite("UPDATE passenger_cabin_assignment SET ended_at = assigned_at - interval '1 second'", "23514", "passenger_cabin_assignment_interval_valid"),
                new InvalidWrite("UPDATE passenger_cabin_assignment SET ended_at = NULL", "23505", "passenger_cabin_assignment_one_active_idx"),
                new InvalidWrite("DELETE FROM voyage_ship", "23503", "voyage_voyage_ship_fk"),
                new InvalidWrite("DELETE FROM voyage_cabin WHERE label = 'DEMO-101'", "23503", "passenger_cabin_assignment_cabin_fk")
        );
    }

    @ParameterizedTest
    @MethodSource("invalidWrites")
    void databaseRejectsInvalidWrites(InvalidWrite invalid) throws Exception {
        try (var connection = connect(url)) {
            assertThatThrownBy(() -> execute(connection, invalid.sql()))
                    .isInstanceOfSatisfying(SQLException.class, error -> {
                        assertThat(error.getSQLState()).isEqualTo(invalid.state());
                        assertThat(error.getMessage()).contains(invalid.constraint());
                    });
        }
    }

    @Test
    void deferredPrimaryPassengerRejectsMissingAndCrossGroupMembersAtCommit() throws Exception {
        try (var connection = connect(url)) {
            connection.setAutoCommit(false);
            execute(connection, "INSERT INTO passenger_booking_group (voyage_id, booking_reference, primary_passenger_id) "
                    + "SELECT id, 'MISSING-PRIMARY', uuidv7() FROM voyage_voyage WHERE status = 'ACTIVE'");
            assertPrimaryCommitFailure(connection);
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_booking_group")).isEqualTo("2");
            execute(connection, "UPDATE passenger_booking_group SET primary_passenger_id = " + passenger("Dee")
                    + " WHERE booking_reference = 'FICTIONAL-NOV-001'");
            assertPrimaryCommitFailure(connection);
            assertThat(scalar(connection, "SELECT p.given_name FROM passenger_booking_group g "
                    + "JOIN passenger_passenger p ON p.id = g.primary_passenger_id "
                    + "WHERE booking_reference = 'FICTIONAL-NOV-001'")).isEqualTo("Ada");
        }
    }

    private void assertPrimaryCommitFailure(Connection connection) throws SQLException {
        assertThatThrownBy(connection::commit).isInstanceOfSatisfying(SQLException.class, error -> {
            assertThat(error.getSQLState()).isEqualTo("23503");
            assertThat(error.getMessage()).contains("passenger_booking_group_primary_member_fk");
        });
        connection.rollback();
    }

    @Test
    void transferKeepsHistoryAndFailedReplacementRollsBack() throws Exception {
        try (var connection = connect(url)) {
            connection.setAutoCommit(false);
            execute(connection, "UPDATE passenger_cabin_assignment SET ended_at = assigned_at + interval '1 day' "
                    + "WHERE passenger_id = " + passenger("Ada") + " AND ended_at IS NULL");
            execute(connection, assignment("Ada"));
            connection.commit();
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_cabin_assignment WHERE passenger_id = "
                    + passenger("Ada") + " AND ended_at IS NOT NULL")).isEqualTo("2");
            execute(connection, "UPDATE passenger_cabin_assignment SET ended_at = assigned_at + interval '1 day' "
                    + "WHERE passenger_id = " + passenger("Ada") + " AND ended_at IS NULL");
            assertThatThrownBy(() -> execute(connection, assignment("Ada").replace(cabin("DEMO-103"), "uuidv7()")))
                    .isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23503"));
            connection.rollback();
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_cabin_assignment WHERE passenger_id = "
                    + passenger("Ada") + " AND ended_at IS NULL")).isEqualTo("1");
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_cabin_assignment WHERE passenger_id = "
                    + passenger("Ada"))).isEqualTo("3");
        }
    }

    @Test
    void concurrentAssignmentsCannotAllocateTwoActiveCabins() throws Exception {
        try (var first = connect(url); var second = connect(url); var observer = connect(url);
                var executor = Executors.newSingleThreadExecutor()) {
            first.setAutoCommit(false);
            second.setAutoCommit(false);
            execute(second, "SET statement_timeout = '10s'");
            String secondPid = scalar(second, "SELECT pg_backend_pid()");
            execute(first, assignment("Eli"));
            var competing = executor.submit(() -> {
                try {
                    execute(second, assignment("Eli"));
                    second.commit();
                    return "committed";
                } catch (SQLException error) {
                    second.rollback();
                    return error.getSQLState();
                }
            });
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            boolean blocked = false;
            while (System.nanoTime() < deadline) {
                if (scalar(observer, "SELECT cardinality(pg_blocking_pids(" + secondPid + ")) > 0").equals("t")) {
                    blocked = true;
                    break;
                }
                Thread.sleep(20);
            }
            // Always release the first transaction, including when the blocking assertion fails.
            first.commit();
            assertThat(blocked).as("Second insert waits for the first transaction").isTrue();
            assertThat(competing.get(10, TimeUnit.SECONDS)).isEqualTo("23505");
            assertThat(scalar(observer, "SELECT count(*) FROM passenger_cabin_assignment WHERE passenger_id = "
                    + passenger("Eli") + " AND ended_at IS NULL")).isEqualTo("1");
        }
    }

    @Test
    void fixtureReloadRefusesNonemptyDatasetAndFailureRollsBack() throws Exception {
        try (var connection = connect(url)) {
            connection.setAutoCommit(false);
            assertThatThrownBy(() -> execute(connection, fixtures()))
                    .isInstanceOfSatisfying(SQLException.class, error -> {
                        assertThat(error.getSQLState()).isEqualTo("P0001");
                        assertThat(error.getMessage()).contains("empty foundation dataset");
                    });
            connection.rollback();
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_passenger")).isEqualTo("7");
            for (String table : new String[]{"dining_reservation", "dining_reservation_attendee",
                    "dining_reservation_history", "dining_passenger_receipt"}) {
                assertThat(scalar(connection, "SELECT count(*) FROM " + table)).as(table).isEqualTo("0");
            }
            // Row deletes preserve reservation foreign keys and immutable history without cascading a truncate.
            execute(connection, """
                    DELETE FROM passenger_credential;
                    DELETE FROM passenger_cabin_assignment;
                    DELETE FROM passenger_passenger;
                    DELETE FROM passenger_booking_group;
                    DELETE FROM dining_session;
                    DELETE FROM voyage_cabin;
                    DELETE FROM voyage_voyage;
                    DELETE FROM voyage_ship;
                    """);
            connection.commit();
            assertThatThrownBy(() -> execute(connection, fixtures()
                    .replace("'FICTIONAL-DEC-001'", "'FICTIONAL-NOV-001'")))
                    .isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23505"));
            connection.rollback();
            assertThat(scalar(connection, "SELECT count(*) FROM voyage_ship")).isEqualTo("0");
            execute(connection, fixtures());
            connection.commit();
            assertThat(scalar(connection, "SELECT count(*) FROM passenger_passenger")).isEqualTo("7");
        }
    }
}
