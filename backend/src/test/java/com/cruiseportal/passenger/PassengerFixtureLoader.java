package com.cruiseportal.passenger;

import com.cruiseportal.passenger.login.PassengerPinLookup;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/** PIN fixture support for automated tests. The runtime artifact excludes this class. */
public final class PassengerFixtureLoader {
    record IssuedPin(String reference, String name, String pin) {}

    private PassengerFixtureLoader() {}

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
                    UUID groupId = rows.getObject("group_id", UUID.class);
                    insert.setObject(1, rows.getObject("id", UUID.class));
                    insert.setObject(2, groupId);
                    String pin = issuePin(insert, groupId, encoder, lookup, random);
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

    private static String issuePin(java.sql.PreparedStatement insert, UUID groupId, Argon2PasswordEncoder encoder,
            PassengerPinLookup lookup, RandomGenerator random) throws SQLException {
        for (int attempt = 0; attempt < 20; attempt++) {
            String pin = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
            insert.setString(3, encoder.encode(pin));
            insert.setString(4, lookup.lookup(groupId, pin));
            if (insert.executeUpdate() == 1) {
                return pin;
            }
        }
        throw new IllegalStateException("Could not issue a distinct passenger PIN after 20 collisions");
    }
}
