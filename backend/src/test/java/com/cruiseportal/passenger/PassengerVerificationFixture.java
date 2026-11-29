package com.cruiseportal.passenger;

import com.cruiseportal.passenger.login.PassengerPinLookup;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.util.ArrayDeque;
import java.util.random.RandomGenerator;

/**
 * Disposable verification tool only. It gives the seven fictional passengers fictional PINs read from standard input,
 * so that browser tests can sign in. It runs only in the verification Compose stack. It prints no PIN.
 */
public final class PassengerVerificationFixture {
    private static final String LOCAL_DATABASE = "jdbc:postgresql://postgres:5432/cruise_portal";

    private PassengerVerificationFixture() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 0 || !"true".equals(System.getenv("PASSENGER_VERIFICATION_FIXTURE"))
                || !LOCAL_DATABASE.equals(System.getenv("SPRING_DATASOURCE_URL"))) {
            System.err.println("This tool runs only in the disposable verification stack.");
            System.exit(1);
            return;
        }
        var pins = new ArrayDeque<Integer>();
        var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.US_ASCII));
        for (String line = input.readLine(); line != null; line = input.readLine()) {
            if (!line.matches("[0-9]{6}")) {
                throw new IllegalArgumentException("Each line must be a 6-digit fictional PIN");
            }
            pins.add(Integer.parseInt(line));
        }
        if (pins.size() != 7) {
            throw new IllegalArgumentException("Provide seven fictional PINs in order from Ada to Gus");
        }
        RandomGenerator supplied = new RandomGenerator() {
            @Override public long nextLong() { throw new UnsupportedOperationException(); }
            @Override public int nextInt(int bound) { return pins.poll(); }
        };
        try (var db = DriverManager.getConnection(LOCAL_DATABASE, System.getenv("SPRING_DATASOURCE_USERNAME"),
                System.getenv("SPRING_DATASOURCE_PASSWORD"))) {
            var lookup = new PassengerPinLookup(System.getenv().getOrDefault("PASSENGER_PIN_LOOKUP_KEY_FILE", ""));
            lookup.requireKey();
            db.setAutoCommit(false);
            try {
                PassengerFixtureLoader.issue(db, lookup, supplied);
                db.commit();
            } catch (Exception failure) {
                db.rollback();
                throw failure;
            }
        }
        System.out.println("Issued fictional verification PINs to seven passengers.");
    }
}
