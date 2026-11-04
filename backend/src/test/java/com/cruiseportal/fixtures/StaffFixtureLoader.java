package com.cruiseportal.fixtures;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.sql.DriverManager;
import java.util.UUID;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/** Explicit local/disposable fixture loader; excluded from the runtime artifact. */
public class StaffFixtureLoader {
    public static void main(String[] args) {
        try {
            load();
        } catch (Exception error) {
            System.err.println("Staff loading failed. No records were committed. Check the database and supplied passwords.");
            System.exit(1);
        }
    }
    private static void load() throws Exception {
        var input = new BufferedReader(new InputStreamReader(System.in));
        String admin = input.readLine();
        String ordinary = input.readLine();
        if (admin == null || ordinary == null || admin.isEmpty() || ordinary.isEmpty()
                || admin.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256
                || ordinary.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256) {
            throw new IllegalArgumentException("Supply two nonempty passwords of at most 256 UTF-8 bytes");
        }
        var encoder = new Argon2PasswordEncoder(16,32,1,65536,3);
        try (var db = DriverManager.getConnection(System.getenv("SPRING_DATASOURCE_URL"),
                System.getenv("SPRING_DATASOURCE_USERNAME"),System.getenv("SPRING_DATASOURCE_PASSWORD"))) {
            db.setAutoCommit(false);
            try {
                db.createStatement().execute("LOCK TABLE staff_account IN EXCLUSIVE MODE");
                var count = db.createStatement().executeQuery("SELECT count(*) FROM staff_account");
                count.next();
                if (count.getInt(1) != 0) {
                    throw new IllegalStateException("Staff dataset is not empty");
                }
                for (int n=0; n<2; n++) {
                    var created = db.createStatement().executeQuery("INSERT INTO staff_account(state) VALUES ('ACTIVE') RETURNING id,staff_id");
                    created.next();
                    UUID id = created.getObject(1,UUID.class);
                    try (var statement = db.prepareStatement("INSERT INTO staff_credential(staff_account_id,password_hash) VALUES (?,?)")) {
                        statement.setObject(1,id);
                        statement.setString(2,encoder.encode(n==0 ? admin : ordinary));
                        statement.executeUpdate();
                    }
                    if (n == 0) {
                        try (var statement = db.prepareStatement("INSERT INTO staff_admin_permission(staff_account_id,permission) VALUES (?,'audit.read')")) {
                            statement.setObject(1,id);
                            statement.executeUpdate();
                        }
                    }
                    System.out.println((n==0 ? "Audit reader: " : "Ordinary staff: ") + created.getString(2));
                }
                db.commit();
            } catch (Exception error) {
                db.rollback();
                throw error;
            }
        }
    }
}
