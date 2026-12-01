package com.cruiseportal;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.ArrayList;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MigrationTests {
    private final String adminUrl = System.getenv("SPRING_DATASOURCE_URL");
    private final String username = System.getenv("SPRING_DATASOURCE_USERNAME");
    private final String password = System.getenv("SPRING_DATASOURCE_PASSWORD");
    private String database;
    private String url;

    @TempDir
    Path migrations;

    @BeforeEach
    void createDisposableDatabase() throws Exception {
        assertThat(adminUrl).as("Use the containerized test database")
                .endsWith("/cruise_portal_test");
        database = "migration_test_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = connect(adminUrl); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        }
        url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database;
    }

    @AfterEach
    void dropDisposableDatabase() throws Exception {
        if (url != null) {
            try (var connection = connect(adminUrl); var statement = connection.createStatement()) {
                statement.execute("DROP DATABASE " + database + " WITH (FORCE)");
            }
        }
    }

    private Connection connect(String jdbcUrl) throws Exception {
        return DriverManager.getConnection(jdbcUrl, username, password);
    }

    private Flyway flyway(String... locations) {
        return Flyway.configure().dataSource(url, username, password)
                .defaultSchema("public").schemas("public")
                .locations(locations).validateMigrationNaming(true).cleanDisabled(true).load();
    }

    @Test
    void migratesPostgres18OnceWithEmptyFoundationTables() throws Exception {
        var first = flyway("classpath:db/migration").migrate();
        assertThat(first.migrationsExecuted).isEqualTo(18);
        try (var connection = connect(url); var statement = connection.createStatement()) {
            var version = statement.executeQuery("SHOW server_version_num");
            version.next();
            assertThat(version.getInt(1)).isBetween(180000, 189999);
            var tables = statement.executeQuery(
                    "SELECT tablename FROM pg_tables WHERE schemaname = 'public'");
            var names = new ArrayList<String>();
            while (tables.next()) {
                names.add(tables.getString(1));
            }
            assertThat(names).containsExactlyInAnyOrder("flyway_schema_history", "voyage_ship",
                    "voyage_voyage", "voyage_cabin", "passenger_booking_group", "passenger_passenger",
                    "passenger_cabin_assignment", "staff_account", "staff_credential", "staff_admin_permission",
                    "staff_login_guard", "staff_login_failure", "spring_session", "spring_session_attributes", "audit_event",
                    "staff_identity_version", "staff_mutation_receipt", "staff_status_change", "restaurant", "activity_venue",
                    "staff_role", "staff_role_permission", "staff_role_version", "staff_venue_assignment",
                    "passenger_credential", "passenger_login_guard", "passenger_login_failure",
                    "passenger_session", "passenger_session_attributes", "dining_session", "dining_session_version",
                    "dining_restaurant_version", "dining_mutation_receipt", "dining_reservation", "dining_reservation_attendee",
                    "dining_reservation_history", "dining_passenger_receipt", "dining_menu", "dining_menu_version",
                    "dining_permanent_menu", "dining_permanent_menu_version", "dining_menu_plan", "dining_menu_plan_history",
                    "dining_session_menu", "dining_session_menu_version", "dining_menu_file", "dining_menu_file_deletion", "passenger_cruise_card", "dining_entry", "dining_entry_scan");
            for (String table : names) {
                if (!table.equals("flyway_schema_history")) {
                    var count = statement.executeQuery("SELECT count(*) FROM " + table);
                    count.next();
                    assertThat(count.getInt(1)).as(table).isZero();
                }
            }
        }
        var restarted = flyway("classpath:db/migration");
        assertThat(restarted.migrate().migrationsExecuted).isZero();
        assertThat(restarted.info().applied()).hasSize(18);
    }

    @Test
    void v9PreservesExistingRestaurantIdsAndSetsApprovedDefaults() throws Exception {
        Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration").target("8").load().migrate();
        UUID id;
        try (var connection = connect(url); var statement = connection.createStatement()) {
            var row = statement.executeQuery("INSERT INTO restaurant(name) VALUES ('Fictional Existing') RETURNING id");
            row.next();
            id = row.getObject(1, UUID.class);
        }
        assertThat(flyway("classpath:db/migration").migrate().migrationsExecuted).isEqualTo(10);
        try (var connection = connect(url); var statement = connection.createStatement()) {
            var row = statement.executeQuery("""
                    SELECT r.id,r.name,r.price_type,r.default_admission_type,r.default_seats,r.revision,v.snapshot
                    FROM restaurant r JOIN dining_restaurant_version v ON v.restaurant_id=r.id AND v.revision=r.revision
                    """);
            assertThat(row.next()).isTrue();
            assertThat(row.getObject(1, UUID.class)).isEqualTo(id);
            assertThat(row.getString(2)).isEqualTo("Fictional Existing");
            assertThat(row.getString(3)).isEqualTo("COMPLIMENTARY");
            assertThat(row.getString(4)).isEqualTo("RESERVATION_ONLY");
            assertThat(row.getInt(5)).isEqualTo(250);
            assertThat(row.getLong(6)).isZero();
            assertThat(row.getString(7)).contains("Fictional Existing");
            assertThat(row.next()).isFalse();
        }
    }

    @Test
    void invalidSqlRollsBackAndDoesNotRecordCompletion() throws Exception {
        flyway("classpath:db/migration").migrate();
        Files.writeString(migrations.resolve("V999__invalid.sql"),
                "CREATE TABLE must_rollback (id integer); SELECT missing_column FROM must_rollback;");
        var invalid = flyway("classpath:db/migration", "filesystem:" + migrations);
        assertThatThrownBy(invalid::migrate).isInstanceOf(FlywayException.class);
        try (var connection = connect(url); var statement = connection.createStatement()) {
            var result = statement.executeQuery("SELECT to_regclass('public.must_rollback'), "
                    + "(SELECT count(*) FROM flyway_schema_history WHERE version = '999')");
            result.next();
            assertThat(result.getString(1)).isNull();
            assertThat(result.getInt(2)).isZero();
        }
        assertThat(flyway("classpath:db/migration").validateWithResult().validationSuccessful).isTrue();
    }

    @Test
    void optionalMenuFixtureLoadsTheApprovedDatasetAndRefusesASecondLoad() throws Exception {
        flyway("classpath:db/migration").migrate();
        try (var connection = connect(url); var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute("""
                    INSERT INTO voyage_ship(name) VALUES ('Fictional ship');
                    INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone)
                    SELECT id,'Fictional active voyage',current_date-2,current_date+5,'ACTIVE','Asia/Kuala_Lumpur' FROM voyage_ship;
                    INSERT INTO restaurant(name) VALUES ('Fictional Coral Dining'),('Fictional Harbor Grill');
                    INSERT INTO staff_account(state) VALUES ('ACTIVE');
                    INSERT INTO staff_identity_version(staff_account_id,version,ciphertext,nonce,key_version,normalization_version,document_digest,name_birth_digest,changed_by)
                    SELECT id,1,'\\x01',decode(repeat('00',12),'hex'),'v1',1,decode(repeat('00',32),'hex'),decode(repeat('00',32),'hex'),id FROM staff_account;
                    UPDATE staff_account SET current_identity_id=(SELECT id FROM staff_identity_version);
                    """);
            statement.execute(Files.readString(Path.of("src/test/resources/fixtures/R01__fictional_dining.sql")));
            String fixture = Files.readString(Path.of("src/test/resources/fixtures/D01__fictional_menus.sql"));
            statement.execute(fixture);
            var counts = statement.executeQuery("""
                    SELECT (SELECT count(*) FROM dining_menu WHERE format='DISHES'),
                      (SELECT count(*) FROM dining_menu_plan),
                      (SELECT count(*) FROM dining_menu_plan WHERE note IS NOT NULL),
                      (SELECT count(*) FROM dining_menu WHERE note IS NOT NULL),
                      (SELECT count(*) FROM dining_session_menu WHERE mode='CHANGED'),
                      (SELECT jsonb_array_length(content->'sections') FROM dining_permanent_menu p JOIN restaurant r ON r.id=p.restaurant_id WHERE r.name='Fictional Harbor Grill')
                    """);
            counts.next();
            assertThat(counts.getInt(1)).isEqualTo(11);
            assertThat(counts.getInt(2)).isEqualTo(23);
            assertThat(counts.getInt(3)).isPositive();
            assertThat(counts.getInt(4)).isPositive();
            assertThat(counts.getInt(5)).isEqualTo(1);
            assertThat(counts.getInt(6)).isEqualTo(4);
            var savepoint = connection.setSavepoint();
            assertThatThrownBy(() -> statement.execute(fixture)).hasMessageContaining("Menus already exist");
            connection.rollback(savepoint);
            connection.commit();
        }
    }

    @Test
    void changedCompletedMigrationIsRejected() throws Exception {
        var script = migrations.resolve("V1__test.sql");
        Files.writeString(script, "SELECT 1;");
        flyway("filesystem:" + migrations).migrate();
        Files.writeString(script, "SELECT 2;");
        var changed = flyway("filesystem:" + migrations);
        assertThat(changed.validateWithResult().validationSuccessful).isFalse();
        assertThatThrownBy(changed::migrate).isInstanceOf(FlywayException.class);
    }

    @Test
    void upgradesExistingStaffWithoutInventingIdentityOrChangingCredentials() throws Exception {
        Flyway.configure().dataSource(url, username, password).locations("classpath:db/migration").target("3").load().migrate();
        String staffId;
        try (var connection = connect(url); var statement = connection.createStatement()) {
            var account = statement.executeQuery("INSERT INTO staff_account(state) VALUES ('ACTIVE') RETURNING staff_id");
            account.next();
            staffId = account.getString(1);
            statement.execute("INSERT INTO staff_credential(staff_account_id,password_hash) SELECT id,'disposable-unusable-hash' FROM staff_account");
            statement.execute("INSERT INTO staff_admin_permission(staff_account_id,permission) SELECT id,'audit.read' FROM staff_account");
        }
        assertThat(flyway("classpath:db/migration").migrate().migrationsExecuted).isEqualTo(15);
        try (var connection = connect(url); var statement = connection.createStatement()) {
            var migrated = statement.executeQuery("SELECT a.staff_id,a.current_identity_id,a.activated_at=a.created_at,c.password_hash,c.kind,p.permission "
                    + "FROM staff_account a JOIN staff_credential c ON c.staff_account_id=a.id JOIN staff_admin_permission p ON p.staff_account_id=a.id");
            migrated.next();
            assertThat(migrated.getString(1)).isEqualTo(staffId);
            assertThat(migrated.getObject(2)).isNull();
            assertThat(migrated.getBoolean(3)).isTrue();
            assertThat(migrated.getString(4)).isEqualTo("disposable-unusable-hash");
            assertThat(migrated.getString(5)).isEqualTo("PERMANENT");
            assertThat(migrated.getString(6)).isEqualTo("audit.read");
        }
    }
}
