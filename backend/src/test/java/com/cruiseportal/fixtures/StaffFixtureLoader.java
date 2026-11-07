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
        String resetId = System.getenv("STAFF_RESET_ID");
        if (resetId != null) {
            resetPassword(resetId);
            return;
        }
        String setupAdmin = System.getenv("STAFF_SETUP_ADMIN_ID");
        if (setupAdmin != null) {
            completeExisting(setupAdmin, System.getenv("STAFF_SETUP_ORDINARY_ID"));
            return;
        }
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
                db.createStatement().execute("SELECT pg_advisory_xact_lock(6006,1)");
                db.createStatement().execute("LOCK TABLE staff_account IN EXCLUSIVE MODE");
                var count = db.createStatement().executeQuery("SELECT count(*) FROM staff_account");
                count.next();
                if (count.getInt(1) != 0) {
                    throw new IllegalStateException("Staff dataset is not empty");
                }
                for (int n=0; n<2; n++) {
                    var created = db.createStatement().executeQuery("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING id,staff_id");
                    created.next();
                    UUID id = created.getObject(1,UUID.class);
                    com.cruiseportal.staffaccess.StaffFixtureSupport.complete(db, id, created.getString(2), n == 0 ? "Administrator" : "Staff", n == 0);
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
                loadVenues(db);
                db.commit();
            } catch (Exception error) {
                db.rollback();
                throw error;
            }
        }
    }
    private static void loadVenues(java.sql.Connection db) throws java.sql.SQLException {
        try (var statement = db.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO restaurant(name) VALUES ('Fictional Coral Dining'),('Fictional Harbor Grill')
                    ON CONFLICT (name) DO NOTHING
                    """);
            statement.executeUpdate("""
                    INSERT INTO activity_venue(name) VALUES ('Fictional Deck Studio'),('Fictional Ocean Lounge')
                    ON CONFLICT (name) DO NOTHING
                    """);
        }
    }

    private static void resetPassword(String staffId) throws Exception {
        try (var db = DriverManager.getConnection(System.getenv("SPRING_DATASOURCE_URL"),
                System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"))) {
            db.setAutoCommit(false);
            try {
                db.createStatement().execute("SELECT pg_advisory_xact_lock(6006,1)");
                String password = com.cruiseportal.staffaccess.StaffFixtureSupport.resetPassword(db, staffId);
                db.commit();
                System.out.println("Temporary password for " + staffId + " (shown one time, expires in 24 hours): " + password);
            } catch (Exception failure) {
                db.rollback();
                throw failure;
            }
        }
    }
    private static void completeExisting(String adminId, String ordinaryId) throws Exception {
        if (ordinaryId == null || adminId.equals(ordinaryId)) {
            throw new IllegalArgumentException("Supply distinct demo Staff IDs");
        }
        try (var db = DriverManager.getConnection(System.getenv("SPRING_DATASOURCE_URL"),
                System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"))) {
            db.setAutoCommit(false);
            try {
                db.createStatement().execute("SELECT pg_advisory_xact_lock(6006,1)");
                try (var statement = db.prepareStatement("SELECT a.id,a.staff_id,exists(SELECT 1 FROM staff_admin_permission p "
                        + "WHERE p.staff_account_id=a.id AND p.permission='audit.read') FROM staff_account a WHERE a.staff_id IN (?,?) FOR UPDATE")) {
                    statement.setString(1, adminId);
                    statement.setString(2, ordinaryId);
                    var accounts = statement.executeQuery();
                    int count = 0;
                    while (accounts.next()) {
                        boolean admin = accounts.getString(2).equals(adminId);
                        if (admin && !accounts.getBoolean(3)) {
                            throw new IllegalArgumentException("Select the designated demo audit reader");
                        }
                        com.cruiseportal.staffaccess.StaffFixtureSupport.complete(db, accounts.getObject(1, UUID.class), accounts.getString(2),
                                admin ? "Administrator" : "Staff", admin);
                        count++;
                    }
                    if (count != 2) {
                        throw new IllegalArgumentException("Both demo accounts must exist");
                    }
                }
                loadVenues(db);
                db.commit();
                System.out.println("Completed local demo identities and designated administrator setup.");
            } catch (Exception failure) {
                db.rollback();
                throw failure;
            }
        }
    }
}
