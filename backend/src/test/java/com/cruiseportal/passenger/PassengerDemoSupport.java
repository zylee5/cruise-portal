package com.cruiseportal.passenger;

import java.security.SecureRandom;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/** Hashing support for the explicit M3 local loader. Never included in the runtime JAR. */
public final class PassengerDemoSupport {
    private PassengerDemoSupport() {}

    public static Map<UUID, String> issuePins(Connection db, UUID group, String keyFile) {
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(db, true));
        var lookup = new PassengerPinLookup(keyFile);
        var encoder = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);
        var random = new SecureRandom();
        var issued = new LinkedHashMap<UUID, String>();
        for (UUID passenger : jdbc.queryForList("SELECT id FROM passenger_passenger WHERE booking_group_id=? ORDER BY given_name", UUID.class, group)) {
            boolean saved = false;
            for (int attempt = 0; attempt < 20; attempt++) {
                String pin = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
                if (jdbc.update("""
                        INSERT INTO passenger_credential(passenger_id,booking_group_id,pin_hash,pin_lookup,state) VALUES (?,?,?,?,'ACTIVE')
                        ON CONFLICT ON CONSTRAINT passenger_credential_group_lookup_unique DO NOTHING
                        """, passenger, group, encoder.encode(pin), lookup.lookup(pin)) == 1) {
                    issued.put(passenger, pin);
                    saved = true;
                    break;
                }
            }
            if (!saved) {
                throw new IllegalStateException("Could not issue a distinct PIN");
            }
        }
        return issued;
    }

    public static Map<UUID, String> issueCards(Connection db, String keyFile) {
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(db, true));
        var lookup = new PassengerPinLookup(keyFile);
        var issued = new LinkedHashMap<UUID, String>();
        var random = new SecureRandom();
        // Cover all existing passengers, including Cy/Dee/Eli and every non-active voyage.
        for (UUID passenger : jdbc.queryForList("SELECT id FROM passenger_passenger ORDER BY id", UUID.class)) {
            jdbc.update("UPDATE passenger_cruise_card SET revoked_at=clock_timestamp() WHERE passenger_id=? AND revoked_at IS NULL", passenger);
            StringBuilder card = new StringBuilder("CC-");
            for (int n = 0; n < 16; n++) {
                card.append("0123456789ABCDEFGHJKMNPQRSTVWXYZ".charAt(random.nextInt(32)));
            }
            String credential = card.toString();
            jdbc.update("INSERT INTO passenger_cruise_card(passenger_id,credential_hash) VALUES (?,?)", passenger, lookup.cardHash(credential));
            issued.put(passenger, credential);
        }
        return issued;
    }
}
