package com.cruiseportal.passenger;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.security.SecureRandom;
import java.util.random.RandomGenerator;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/** Explicit local fixture tool. The runtime artifact excludes this class. */
public final class PassengerFixtureLoader {
    private static final String LOCAL_DATABASE = "jdbc:postgresql://postgres:5432/cruise_portal";
    record IssuedPin(String reference, String name, String pin) {}

    private PassengerFixtureLoader() {}

    public static void main(String[] args) {
        var terminal = System.console();
        if (args.length != 0 || terminal == null || !LOCAL_DATABASE.equals(System.getenv("SPRING_DATASOURCE_URL"))) {
            System.err.println("Run the passenger fixture loader in a terminal against the local Compose database.");
            System.exit(1);
            return;
        }
        try (var db = DriverManager.getConnection(LOCAL_DATABASE, System.getenv("SPRING_DATASOURCE_USERNAME"),
                System.getenv("SPRING_DATASOURCE_PASSWORD"))) {
            var lookup = new PassengerPinLookup(System.getenv().getOrDefault("PASSENGER_PIN_LOOKUP_KEY_FILE", ""));
            lookup.requireKey();
            db.setAutoCommit(false);
            List<IssuedPin> issued;
            try {
                issued = issue(db, lookup, new SecureRandom());
                db.commit();
            } catch (Exception failure) {
                db.rollback();
                throw failure;
            }
            terminal.printf("Fictional passenger PINs (shown once)%n");
            for (IssuedPin entry : issued) {
                terminal.printf("%s  %s  %s%n", entry.reference(), entry.name(), entry.pin());
            }
        } catch (Exception failure) {
            System.err.println("Passenger PIN loading failed. Check the F-04 fixtures, existing credentials, and lookup key.");
            System.exit(1);
        }
    }

    static List<IssuedPin> issue(Connection db, PassengerPinLookup lookup, RandomGenerator random) throws SQLException {
        if (db.getAutoCommit()) {
            throw new IllegalStateException("Passenger fixture loading requires a transaction");
        }
        var encoder = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);
        try (var statement = db.createStatement()) {
            statement.execute("LOCK TABLE passenger_credential IN SHARE ROW EXCLUSIVE MODE");
            try (var existing = statement.executeQuery("SELECT 1 FROM passenger_credential LIMIT 1")) {
                if (existing.next()) {
                    throw new IllegalStateException("Passenger credentials already exist");
                }
            }
            try (var rows = statement.executeQuery("""
                    SELECT p.id, g.id AS group_id, g.booking_reference, p.given_name, p.surname
                    FROM passenger_booking_group g
                    JOIN passenger_passenger p ON p.booking_group_id = g.id
                    JOIN (VALUES ('FICTIONAL-NOV-001','Ada'), ('FICTIONAL-NOV-001','Ben'), ('FICTIONAL-NOV-001','Cy'),
                        ('FICTIONAL-DEC-001','Dee'), ('FICTIONAL-DEC-001','Eli'),
                        ('FICTIONAL-NOV-001','Faye'), ('FICTIONAL-NOV-001','Gus')) AS fixture(reference, given_name)
                      ON g.booking_reference = fixture.reference AND p.given_name = fixture.given_name
                    WHERE p.surname = 'Fictional'
                    ORDER BY p.given_name
                    """);
                    var insert = db.prepareStatement("""
                            INSERT INTO passenger_credential(passenger_id, booking_group_id, pin_hash, pin_lookup, state)
                            VALUES (?, ?, ?, ?, 'ACTIVE')
                            ON CONFLICT ON CONSTRAINT passenger_credential_group_lookup_unique DO NOTHING
                            """)) {
                var issued = new ArrayList<IssuedPin>();
                var names = new ArrayList<String>();
                while (rows.next()) {
                    String givenName = rows.getString("given_name");
                    names.add(givenName);
                    insert.setObject(1, rows.getObject("id", UUID.class));
                    insert.setObject(2, rows.getObject("group_id", UUID.class));
                    String pin = issuePin(insert, encoder, lookup, random);
                    issued.add(new IssuedPin(rows.getString("booking_reference"),
                            givenName + " " + rows.getString("surname"), pin));
                }
                if (!names.equals(List.of("Ada", "Ben", "Cy", "Dee", "Eli", "Faye", "Gus"))) {
                    throw new IllegalStateException("The F-04 fictional passengers are required");
                }
                return issued;
            }
        }
    }

    private static String issuePin(java.sql.PreparedStatement insert, Argon2PasswordEncoder encoder,
            PassengerPinLookup lookup, RandomGenerator random) throws SQLException {
        for (int attempt = 0; attempt < 20; attempt++) {
            String pin = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
            insert.setString(3, encoder.encode(pin));
            insert.setString(4, lookup.lookup(pin));
            if (insert.executeUpdate() == 1) {
                return pin;
            }
        }
        throw new IllegalStateException("Could not issue a distinct passenger PIN after 20 collisions");
    }
}
