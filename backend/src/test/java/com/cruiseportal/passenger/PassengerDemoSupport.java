package com.cruiseportal.passenger;

import com.cruiseportal.passenger.login.PassengerPinLookup;
import java.sql.Connection;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/** Passenger credential support for the demo seeder. Never included in the runtime JAR. */
public final class PassengerDemoSupport {
    private PassengerDemoSupport() {}

    /** Issues a cruise card. A passenger with a published PIN also receives a sign-in credential. */
    public static void issueFixed(Connection db, UUID passenger, UUID group, String pin, String card, String keyFile) {
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(db, true));
        var lookup = new PassengerPinLookup(keyFile);
        if (pin != null) {
            jdbc.update("INSERT INTO passenger_credential(passenger_id,booking_group_id,pin_hash,pin_lookup,state) VALUES (?,?,?,?,'ACTIVE')",
                    passenger, group, new Argon2PasswordEncoder(16, 32, 1, 65536, 3).encode(pin), lookup.lookup(group, pin));
        }
        jdbc.update("INSERT INTO passenger_cruise_card(passenger_id,credential_hash) VALUES (?,?)", passenger, lookup.cardHash(card));
    }
}
