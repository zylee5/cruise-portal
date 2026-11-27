package com.cruiseportal.demo;

import com.cruiseportal.passenger.PassengerDemoSupport;
import com.cruiseportal.staffaccess.StaffFixtureSupport;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Builds the published dataset for local development and the cloud site (F-10 contract, Decision 10).
 * It deletes all application data and builds the dataset in one transaction. A failed run changes nothing.
 * This tool is test code. The application runtime image does not contain it.
 */
public final class DemoSeeder {
    static final String ZONE = "Asia/Kuala_Lumpur";
    static final String SHIP = "Royal Mariner";
    static final String RASA = "Rasa Dining Room";
    static final String TIDE = "Tide & Grill";

    /** A staff account. Published accounts have fixed passwords. Practice accounts have random passwords. */
    record Staff(String name, String dateOfBirth, String document, String password, Kind kind, String restaurant) {}

    enum Kind { ADMINISTRATOR, MANAGER, HOST, PRACTICE_MANAGER, PRACTICE_HOST, PRACTICE }

    /** A passenger. Given name and surname display in that order. Age is in years at the reset date for minors. */
    record Passenger(String key, String givenName, String surname, String birthDate, Integer age, String pin, String card) {}

    record Group(String reference, String voyage, boolean active, String cabin, List<Passenger> passengers) {}

    /** Published accounts first, so that their Staff IDs are STAFF-000001 to STAFF-000006 after each reset. */
    static final List<Staff> STAFF = List.of(
            new Staff("Jason Tan Wei Ming", "1985-04-17", "A31458207", "RoyalMariner-Admin-1", Kind.ADMINISTRATOR, null),
            new Staff("Nurul Aisyah binti Rahman", "1990-09-03", "A28716534", "RoyalMariner-Manager-1", Kind.MANAGER, RASA),
            new Staff("Kavitha a/p Subramaniam", "1992-12-21", "A40275819", "RoyalMariner-Host-1", Kind.HOST, RASA),
            new Staff("Muhammad Hafiz bin Ismail", "1983-06-29", "A19840362", "RoyalMariner-Admin-2", Kind.ADMINISTRATOR, null),
            new Staff("Lim Mei Ling", "1988-02-11", "A35602184", "RoyalMariner-Manager-2", Kind.MANAGER, TIDE),
            new Staff("Daniel Thomas", "1994-07-08", "A47129036", "RoyalMariner-Host-2", Kind.HOST, TIDE),
            new Staff("Arjun Nair", "1991-03-26", "A22963470", null, Kind.PRACTICE_MANAGER, TIDE),
            new Staff("Siti Hajar binti Osman", "1996-10-14", "A50318627", null, Kind.PRACTICE_HOST, RASA),
            new Staff("Ong Kok Leong", "1979-01-30", "A11873596", null, Kind.PRACTICE, null),
            new Staff("Rachel Yeoh Pei Shan", "1993-05-19", "A38491052", null, Kind.PRACTICE, null),
            new Staff("Sarah Mitchell", "1987-11-02", "A26057413", null, Kind.PRACTICE, null));

    static final Group GROUP_ONE = new Group("RM-7K2Q4M", "ACTIVE", true, "8012", List.of(
            new Passenger("kenneth", "Kenneth", "Wong Chee Keong", "1984-03-14", null, "472915", "CC-RM00000000000101"),
            new Passenger("siewlan", "Siew Lan", "Chan", "1986-08-02", null, "836204", "CC-RM00000000000102"),
            new Passenger("junhao", "Jun Hao", "Wong", null, 9, "591738", "CC-RM00000000000103")));
    static final Group GROUP_TWO = new Group("RM-4P8V2T", "ACTIVE", true, "8014", List.of(
            new Passenger("ahmad", "Ahmad Faizal", "bin Yusof", "1980-11-21", null, "628401", "CC-RM00000000000201"),
            new Passenger("farah", "Farah Nadia", "binti Kamal", "1983-05-09", null, "905317", "CC-RM00000000000202"),
            new Passenger("aiman", "Aiman", "bin Ahmad Faizal", null, 11, "314862", "CC-RM00000000000203")));
    /** Published. Voyage participation is inactive, so sign-in is refused (F-09). */
    static final Group INELIGIBLE = new Group("RM-9D3H6W", "ACTIVE", false, "7021", List.of(
            new Passenger("rajesh", "Rajesh Kumar", "a/l Muthu", "1976-02-18", null, "270593", "CC-RM00000000000301")));
    static final List<Group> BACKGROUND = List.of(
            new Group("RM-2B7N5K", "ACTIVE", true, "7023", List.of(
                    new Passenger("priya", "Priya", "a/p Ramasamy", "1990-06-12", null, null, "CC-RM00000000000401"),
                    new Passenger("suresh", "Suresh", "a/l Ganesan", "1988-09-27", null, null, "CC-RM00000000000402"))),
            new Group("RM-6F1X8Q", "ACTIVE", true, "9031", List.of(
                    new Passenger("melissa", "Melissa", "Ng Hui Min", "1992-04-05", null, null, "CC-RM00000000000501"),
                    new Passenger("kahwai", "Kah Wai", "Lee", "1991-12-15", null, null, "CC-RM00000000000502"))),
            new Group("RM-8J3C1R", "ACTIVE", true, "9033", List.of(
                    new Passenger("izzati", "Nur Izzati", "binti Azman", "1995-01-23", null, null, "CC-RM00000000000601"),
                    new Passenger("hakim", "Hakim", "bin Zainal", "1993-08-30", null, null, "CC-RM00000000000602"))),
            new Group("RM-5T9L4H", "ACTIVE", true, "6105", List.of(
                    new Passenger("emily", "Emily", "Carter", "1987-10-11", null, null, "CC-RM00000000000701"),
                    new Passenger("james", "James", "Carter", "1985-03-04", null, null, "CC-RM00000000000702"),
                    new Passenger("oliver", "Oliver", "Carter", null, 8, null, "CC-RM00000000000703"))),
            new Group("RM-3W6Y9P", "PLANNED", true, "8016", List.of(
                    new Passenger("boonhuat", "Boon Huat", "Goh", "1978-07-22", null, null, "CC-RM00000000000801"))));

    /** A sitting: restaurant, meal period, start, end, seats, and admission type. */
    record Sitting(String key, String restaurant, String meal, String start, String end, int seats, String admission) {}

    /** Sittings cover the server running hours (08:30 to 20:00 ship time), so entry is possible at any time. */
    static final List<Sitting> SITTINGS = List.of(
            new Sitting("rasa-b1", RASA, "BREAKFAST", "07:00", "09:30", 80, "RESERVATION_AND_WALK_IN"),
            new Sitting("rasa-b2", RASA, "BREAKFAST", "09:30", "11:00", 80, "RESERVATION_AND_WALK_IN"),
            new Sitting("rasa-l1", RASA, "LUNCH", "11:00", "13:30", 80, "RESERVATION_AND_WALK_IN"),
            new Sitting("rasa-l2", RASA, "LUNCH", "13:30", "15:30", 80, "RESERVATION_AND_WALK_IN"),
            new Sitting("rasa-d1", RASA, "DINNER", "17:30", "19:30", 80, "RESERVATION_AND_WALK_IN"),
            new Sitting("rasa-d2", RASA, "DINNER", "19:30", "21:30", 80, "RESERVATION_ONLY"),
            new Sitting("tide-l1", TIDE, "LUNCH", "12:00", "15:00", 60, "RESERVATION_AND_WALK_IN"),
            new Sitting("tide-l2", TIDE, "LUNCH", "15:00", "17:30", 40, "WALK_IN_ONLY"),
            new Sitting("tide-d1", TIDE, "DINNER", "18:00", "21:00", 60, "RESERVATION_AND_WALK_IN"));

    private static final Argon2PasswordEncoder ENCODER = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Connection db;
    private final JdbcTemplate jdbc;
    private final String pinKeyFile;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, UUID> staffIds = new LinkedHashMap<>();
    private final Map<String, UUID> passengers = new HashMap<>();
    private final Map<String, UUID> restaurants = new HashMap<>();
    private final Map<String, UUID> sessions = new HashMap<>();
    private LocalDate today;

    private DemoSeeder(Connection db, String pinKeyFile) {
        this.db = db;
        this.jdbc = new JdbcTemplate(new SingleConnectionDataSource(db, true));
        this.pinKeyFile = pinKeyFile;
    }

    public static void main(String[] args) {
        try (var db = DriverManager.getConnection(System.getenv("SPRING_DATASOURCE_URL"),
                System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"))) {
            db.setAutoCommit(false);
            try {
                String summary = seed(db, System.getenv("PASSENGER_PIN_LOOKUP_KEY_FILE"));
                db.commit();
                System.out.println(summary);
            } catch (Exception failure) {
                db.rollback();
                throw failure;
            }
        } catch (Exception failure) {
            // No value, credential, or SQL argument goes to the output.
            System.err.println("Seeding failed. Nothing changed. Check the database, migrations, and key files.");
            System.exit(1);
        }
    }

    /** Runs inside the caller's transaction. Returns a summary with counts only. */
    public static String seed(Connection db, String pinKeyFile) throws Exception {
        if (db.getAutoCommit()) {
            throw new IllegalStateException("The seeder requires one transaction");
        }
        var seeder = new DemoSeeder(db, pinKeyFile);
        seeder.wipe();
        seeder.foundation();
        seeder.staff();
        seeder.passengers();
        seeder.dining();
        seeder.menus();
        seeder.reservations();
        return seeder.summary();
    }

    /**
     * Replaces demo data and preserves storage cleanup records. The audit log and history tables have append-only triggers.
     * Only this seeder disables triggers, for its own transaction only (F-10 contract, Decision 10).
     */
    private void wipe() {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(6006,9)");
        // Finish staff uploads before taking ownership of their object keys.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(6006,1)");
        jdbc.update("UPDATE dining_menu_file_deletion SET reset_confirmed=true WHERE NOT reset_confirmed");
        jdbc.update("""
                INSERT INTO dining_menu_file_deletion(object_key,reset_confirmed)
                SELECT object_key,true FROM dining_menu_file WHERE object_deleted_at IS NULL ON CONFLICT DO NOTHING
                """);
        var tables = jdbc.queryForList("""
                SELECT quote_ident(tablename) FROM pg_tables WHERE schemaname='public' AND tablename NOT IN ('flyway_schema_history','dining_menu_file_deletion')
                """, String.class);
        // Earlier writes in this transaction can have deferred checks. TRUNCATE refuses pending checks, so run them first.
        jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
        jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
        jdbc.execute("SET LOCAL session_replication_role = replica");
        jdbc.execute("TRUNCATE TABLE " + String.join(",", tables) + " RESTART IDENTITY CASCADE");
        jdbc.execute("ALTER SEQUENCE staff_id_sequence RESTART WITH 1");
        jdbc.execute("SET LOCAL session_replication_role = origin");
        today = jdbc.queryForObject("SELECT (clock_timestamp() AT TIME ZONE ?)::date", LocalDate.class, ZONE);
    }

    private UUID activeVoyage;
    private UUID plannedVoyage;
    private UUID completedVoyage;
    private final Map<String, UUID> cabins = new HashMap<>();

    private void foundation() {
        UUID ship = jdbc.queryForObject("INSERT INTO voyage_ship(name) VALUES (?) RETURNING id", UUID.class, SHIP);
        activeVoyage = voyage(ship, "Melaka – Penang – Singapore", today.minusDays(1), today.plusDays(3), "ACTIVE");
        plannedVoyage = voyage(ship, "Singapore – Langkawi – Phuket", today.plusDays(25), today.plusDays(29), "PLANNED");
        completedVoyage = voyage(ship, "Penang – Langkawi – Penang", today.minusDays(35), today.minusDays(31), "COMPLETED");
        for (String label : List.of("6105", "7021", "7023", "8012", "8014", "8016", "9031", "9033")) {
            cabins.put(label, jdbc.queryForObject("INSERT INTO voyage_cabin(ship_id,label) VALUES (?,?) RETURNING id", UUID.class, ship, label));
        }
        for (String name : List.of(RASA, TIDE)) {
            UUID id = jdbc.queryForObject("INSERT INTO restaurant(name,default_seats) VALUES (?,?) RETURNING id", UUID.class,
                    name, name.equals(RASA) ? 250 : 150);
            jdbc.update("INSERT INTO dining_restaurant_version(restaurant_id,revision,snapshot) SELECT id,revision,to_jsonb(r) FROM restaurant r WHERE id=?", id);
            restaurants.put(name, id);
        }
        jdbc.update("INSERT INTO activity_venue(name) VALUES ('Horizon Studio'),('Lagoon Lounge')");
    }

    private UUID voyage(UUID ship, String name, LocalDate start, LocalDate end, String status) {
        return jdbc.queryForObject("""
                INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone) VALUES (?,?,?,?,?,?) RETURNING id
                """, UUID.class, ship, name, start, end, status, ZONE);
    }

    private void staff() {
        UUID manager = role("Restaurant manager", List.of("dining.sessions.manage", "dining.menus.manage", "dining.reservations.access"));
        UUID host = role("Entry host", List.of("dining.attendance.scan", "dining.reservations.access"));
        // Practice accounts have their own roles. The guard protects roles that a published account holds (Decision 13).
        UUID practiceManager = role("Kitchen supervisor", List.of("dining.sessions.manage", "dining.menus.manage"));
        UUID practiceHost = role("Guest services", List.of("dining.reservations.access"));
        for (Staff person : STAFF) {
            boolean published = person.password() != null;
            var row = jdbc.queryForMap("INSERT INTO staff_account(state,activated_at,demo_guarded) VALUES ('ACTIVE',clock_timestamp(),?) RETURNING id,staff_id",
                    published);
            UUID id = (UUID) row.get("id");
            String staffId = row.get("staff_id").toString();
            boolean admin = person.kind() == Kind.ADMINISTRATOR;
            StaffFixtureSupport.completeIdentity(db, id, staffId, person.name(), person.dateOfBirth(), person.document(), admin);
            if (admin) {
                jdbc.update("INSERT INTO staff_admin_permission(staff_account_id,permission) VALUES (?,'audit.read')", id);
            }
            String password = published ? person.password()
                    : Base64.getUrlEncoder().withoutPadding().encodeToString(RANDOM.generateSeed(24));
            jdbc.update("INSERT INTO staff_credential(staff_account_id,password_hash,kind) VALUES (?,?,'PERMANENT')", id, ENCODER.encode(password));
            UUID role = switch (person.kind()) {
                case MANAGER -> manager;
                case HOST -> host;
                case PRACTICE_MANAGER -> practiceManager;
                case PRACTICE_HOST -> practiceHost;
                default -> null;
            };
            if (role != null) {
                jdbc.update("INSERT INTO staff_venue_assignment(staff_account_id,role_id,restaurant_id) VALUES (?,?,?)",
                        id, role, restaurants.get(person.restaurant()));
                jdbc.update("UPDATE staff_account SET assignment_revision=assignment_revision+1 WHERE id=?", id);
            }
            staffIds.put(person.name(), id);
        }
        // Role history names the first administrator as the author.
        UUID author = staffIds.get(STAFF.getFirst().name());
        for (UUID id : List.of(manager, host, practiceManager, practiceHost)) {
            jdbc.update("""
                    INSERT INTO staff_role_version(role_id,revision,name,permissions,changed_by)
                    SELECT id,revision,name,ARRAY(SELECT permission FROM staff_role_permission WHERE role_id=? ORDER BY permission),? FROM staff_role WHERE id=?
                    """, id, author, id);
        }
    }

    private UUID role(String name, List<String> permissions) {
        UUID id = jdbc.queryForObject("INSERT INTO staff_role(venue_type,name) VALUES ('RESTAURANT',?) RETURNING id", UUID.class, name);
        for (String permission : permissions) {
            jdbc.update("INSERT INTO staff_role_permission(role_id,venue_type,permission) VALUES (?,'RESTAURANT',?)", id, permission);
        }
        return id;
    }

    private void passengers() {
        var groups = new ArrayList<Group>(List.of(GROUP_ONE, GROUP_TWO, INELIGIBLE));
        groups.addAll(BACKGROUND);
        for (Group group : groups) {
            UUID voyage = group.voyage().equals("PLANNED") ? plannedVoyage : activeVoyage;
            LocalDate start = jdbc.queryForObject("SELECT start_date FROM voyage_voyage WHERE id=?", LocalDate.class, voyage);
            UUID primary = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            UUID groupId = jdbc.queryForObject("""
                    INSERT INTO passenger_booking_group(voyage_id,booking_reference,primary_passenger_id) VALUES (?,?,?) RETURNING id
                    """, UUID.class, voyage, group.reference(), primary);
            boolean first = true;
            for (Passenger person : group.passengers()) {
                UUID id = first ? primary : jdbc.queryForObject("SELECT uuidv7()", UUID.class);
                LocalDate birth = person.age() == null ? LocalDate.parse(person.birthDate()) : today.minusYears(person.age()).minusDays(120);
                boolean onboard = group.active() && voyage.equals(activeVoyage);
                jdbc.update("""
                        INSERT INTO passenger_passenger(id,booking_group_id,given_name,surname,birth_date,participation_active,onboard)
                        VALUES (?,?,?,?,?,?,?)
                        """, id, groupId, person.givenName(), person.surname(), birth, group.active(), onboard);
                jdbc.update("INSERT INTO passenger_cabin_assignment(passenger_id,cabin_id,assigned_at) VALUES (?,?,?)", id,
                        cabins.get(group.cabin()), Timestamp.valueOf(start.atTime(LocalTime.of(14, 0))));
                PassengerDemoSupport.issueFixed(db, id, groupId, person.pin(), person.card(), pinKeyFile);
                passengers.put(person.key(), id);
                first = false;
            }
        }
    }

    private void dining() {
        for (int offset = -1; offset <= 3; offset++) {
            LocalDate date = today.plusDays(offset);
            for (Sitting sitting : SITTINGS) {
                sessions.put(sitting.key() + "@" + offset, session(activeVoyage, sitting, date));
            }
        }
        // Read-only history: the completed voyage has one sitting for each meal at the Rasa Dining Room.
        for (int day = 0; day <= 4; day++) {
            for (Sitting sitting : SITTINGS) {
                if (sitting.restaurant().equals(RASA) && sitting.key().endsWith("1")) {
                    session(completedVoyage, sitting, today.minusDays(35 - day));
                }
            }
        }
    }

    private UUID session(UUID voyage, Sitting sitting, LocalDate date) {
        UUID id = jdbc.queryForObject("""
                INSERT INTO dining_session(restaurant_id,voyage_id,timezone,session_date,meal_period,local_start,local_end,seats,admission_type)
                VALUES (?,?,?,?,?,?,?,?,?) RETURNING id
                """, UUID.class, restaurants.get(sitting.restaurant()), voyage, ZONE, date, sitting.meal(),
                LocalTime.parse(sitting.start()), LocalTime.parse(sitting.end()), sitting.seats(), sitting.admission());
        jdbc.update("INSERT INTO dining_session_version(session_id,revision,snapshot,deleted) SELECT id,revision,to_jsonb(s),false FROM dining_session s WHERE id=?", id);
        return id;
    }

    private void menus() {
        UUID author = staffIds.get("Nurul Aisyah binti Rahman");
        UUID rasa = restaurants.get(RASA);
        Map<String, List<UUID>> library = new LinkedHashMap<>();
        library.put("BREAKFAST", List.of(
                menu(rasa, "Nasi lemak breakfast", "BREAKFAST", author, "Local favourites", "Nasi lemak with sambal and fried anchovies",
                        "Roti canai with dhal curry", "Kaya toast with soft-boiled eggs"),
                menu(rasa, "Continental breakfast", "BREAKFAST", author, "From the bakery", "Butter croissant",
                        "Seasonal fruit platter", "Greek yoghurt with honey")));
        library.put("LUNCH", List.of(
                menu(rasa, "Hawker favourites", "LUNCH", author, "Noodles and rice", "Char kway teow", "Hainanese chicken rice", "Mee goreng mamak"),
                menu(rasa, "Garden lunch", "LUNCH", author, "Light plates", "Roasted pumpkin soup", "Grilled vegetable salad", "Herb-crusted fish")));
        library.put("DINNER", List.of(
                menu(rasa, "Straits seafood dinner", "DINNER", author, "From the sea", "Chilli crab", "Assam pedas fish", "Butter prawns"),
                menu(rasa, "Chef's tasting dinner", "DINNER", author, "Tasting course", "Beef rendang", "Ayam percik", "Pandan panna cotta")));
        for (int offset = -1; offset <= 3; offset++) {
            for (var entry : library.entrySet()) {
                UUID menu = entry.getValue().get(Math.floorMod(offset, entry.getValue().size()));
                String note = offset == 0 && entry.getKey().equals("DINNER") ? "Tonight the kitchen welcomes guests aboard with a tasting of local dishes." : null;
                jdbc.update("""
                        INSERT INTO dining_menu_plan(restaurant_id,voyage_id,plan_date,meal_period,menu_id,note,revision,updated_by) VALUES (?,?,?,?,?,?,1,?)
                        """, rasa, activeVoyage, today.plusDays(offset), entry.getKey(), menu, note, author);
            }
        }
        jdbc.update("""
                INSERT INTO dining_menu_plan_history(restaurant_id,voyage_id,plan_date,meal_period,revision,menu_id,note,actor)
                SELECT restaurant_id,voyage_id,plan_date,meal_period,revision,menu_id,note,updated_by FROM dining_menu_plan
                """);
        // Tide & Grill uses one permanent menu, with a change for tomorrow's dinner.
        UUID tide = restaurants.get(TIDE);
        UUID tideAuthor = staffIds.get("Lim Mei Ling");
        ObjectNode permanent = mapper.createObjectNode();
        ArrayNode sections = permanent.putArray("sections");
        sections.add(section("Grill", List.of("LUNCH", "DINNER"), "Black pepper ribeye", "Grilled salmon with lemon butter", "Satay platter"));
        sections.add(section("Sides", List.of("LUNCH", "DINNER"), "Garlic butter corn", "Truffle fries", "Garden salad"));
        sections.add(section("Desserts", List.of("DINNER"), "Sago gula melaka", "Chocolate lava cake"));
        jdbc.update("INSERT INTO dining_permanent_menu(restaurant_id,content,revision,updated_by) VALUES (?,?::jsonb,1,?)", tide, permanent.toString(), tideAuthor);
        jdbc.update("INSERT INTO dining_permanent_menu_version(restaurant_id,revision,content,actor) SELECT restaurant_id,revision,content,updated_by FROM dining_permanent_menu WHERE restaurant_id=?", tide);
        String salmon = sections.get(0).get("dishes").get(1).get("id").asString();
        var change = mapper.createArrayNode().add(mapper.createObjectNode().put("type", "REPLACE").put("dishId", salmon)
                .put("name", "Grilled sea bass").put("description", "Served with lemon butter and seasonal vegetables."));
        UUID tomorrow = sessions.get("tide-d1@1");
        jdbc.update("INSERT INTO dining_session_menu(session_id,mode,changes,note,revision,updated_by) VALUES (?,'CHANGED',?::jsonb,?,1,?)",
                tomorrow, change.toString(), "Sea bass replaces salmon tonight.", tideAuthor);
        jdbc.update("INSERT INTO dining_session_menu_version(session_id,revision,mode,menu_id,changes,note,actor) SELECT session_id,revision,mode,menu_id,changes,note,updated_by FROM dining_session_menu WHERE session_id=?", tomorrow);
    }

    private UUID menu(UUID restaurant, String name, String meal, UUID author, String sectionName, String... dishes) {
        ObjectNode content = mapper.createObjectNode();
        content.putArray("sections").add(section(sectionName, null, dishes));
        UUID id = jdbc.queryForObject("""
                INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content,updated_by) VALUES (?,?,?,'DISHES',?::jsonb,?) RETURNING id
                """, UUID.class, restaurant, name, meal, content.toString(), author);
        jdbc.update("""
                INSERT INTO dining_menu_version(menu_id,revision,content,note,name,meal_period,deleted,actor)
                SELECT id,revision,content,note,name,meal_period,false,updated_by FROM dining_menu WHERE id=?
                """, id);
        return id;
    }

    private ObjectNode section(String name, List<String> meals, String... dishes) {
        ObjectNode section = mapper.createObjectNode().put("id", UUID.randomUUID().toString()).put("name", name);
        if (meals != null) {
            meals.forEach(section.putArray("meals")::add);
        }
        ArrayNode list = section.putArray("dishes");
        for (String dish : dishes) {
            list.add(mapper.createObjectNode().put("id", UUID.randomUUID().toString()).put("name", dish).put("description", "Prepared fresh by the galley team."));
        }
        return section;
    }

    /**
     * Reservations in every state. Each passenger has at most one place for each meal period on each date.
     * Yesterday has entries, a late entry, released places, a walk-in, and an exception. Today and later are active.
     */
    private void reservations() {
        UUID hostOne = staffIds.get("Kavitha a/p Subramaniam");
        UUID hostTwo = staffIds.get("Daniel Thomas");
        // Yesterday.
        UUID a = reserve("rasa-d1@-1", "kenneth", "kenneth", "siewlan", "junhao");
        enter(a, "kenneth", "ON_TIME", 3, hostOne);
        enter(a, "siewlan", "ON_TIME", 3, hostOne);
        enter(a, "junhao", "LATE", 14, hostOne);
        UUID b = reserve("rasa-l1@-1", "kenneth", "kenneth");
        release(b, "kenneth", hostOne);
        UUID c = reserve("tide-l1@-1", "ahmad", "ahmad", "farah");
        enter(c, "ahmad", "ON_TIME", 5, hostTwo);
        release(c, "farah", hostTwo);
        UUID d = reserve("tide-d1@-1", "ahmad", "ahmad", "farah", "aiman");
        enter(d, "ahmad", "ON_TIME", 2, hostTwo);
        enter(d, "farah", "ON_TIME", 2, hostTwo);
        enter(d, "aiman", "ON_TIME", 2, hostTwo);
        UUID e = reserve("rasa-d1@-1", "priya", "priya", "suresh");
        release(e, "priya", hostOne);
        exception(e, "priya", "Seated after the kitchen confirmed capacity.", hostOne);
        enter(e, "suresh", "ON_TIME", 6, hostOne);
        walkIn("tide-l2@-1", "hakim", hostTwo);
        reserve("rasa-b1@-1", "emily", "emily", "james", "oliver");
        // Today: the published booking groups.
        reserve("rasa-b2@0", "kenneth", "kenneth", "siewlan", "junhao");
        reserve("rasa-l2@0", "kenneth", "kenneth", "siewlan");
        reserve("rasa-d2@0", "siewlan", "kenneth", "siewlan", "junhao");
        reserve("rasa-b1@0", "ahmad", "ahmad", "farah");
        reserve("tide-l1@0", "ahmad", "ahmad", "farah", "aiman");
        reserve("tide-d1@0", "farah", "ahmad", "farah", "aiman");
        // Today: other passengers.
        reserve("rasa-d1@0", "priya", "priya", "suresh");
        reserve("rasa-l1@0", "melissa", "melissa", "kahwai");
        reserve("tide-d1@0", "izzati", "izzati", "hakim");
        reserve("rasa-b2@0", "emily", "emily", "james", "oliver");
        reserve("tide-l1@0", "james", "emily", "james", "oliver");
        // Later dates, including a cancelled reservation.
        reserve("rasa-d1@1", "kenneth", "kenneth", "siewlan", "junhao");
        cancel(reserve("rasa-l1@1", "siewlan", "siewlan", "junhao"), "siewlan");
        reserve("tide-d1@2", "ahmad", "ahmad", "farah", "aiman");
        reserve("rasa-d2@2", "melissa", "melissa", "kahwai");
    }

    private UUID reserve(String session, String manager, String... attendees) {
        UUID sessionId = sessions.get(session);
        UUID owner = passengers.get(manager);
        UUID reservation = jdbc.queryForObject("INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id",
                UUID.class, sessionId, owner, owner);
        for (String attendee : attendees) {
            jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                    reservation, sessionId, passengers.get(attendee));
        }
        history(reservation, "CREATE", owner);
        return reservation;
    }

    private void history(UUID reservation, String action, UUID actor) {
        jdbc.update("""
                INSERT INTO dining_reservation_history(reservation_id,revision,action,actor_passenger_id,snapshot)
                SELECT r.id,revision,?,?,jsonb_build_object('header',to_jsonb(r),'attendees',
                (SELECT jsonb_agg(to_jsonb(a) ORDER BY added_order) FROM dining_reservation_attendee a WHERE a.reservation_id=r.id)) FROM dining_reservation r WHERE id=?
                """, action, actor, reservation);
    }

    private void cancel(UUID reservation, String actor) {
        jdbc.update("UPDATE dining_reservation SET status='CANCELLED',cancelled_at=clock_timestamp(),revision=revision+1,updated_at=clock_timestamp() WHERE id=?", reservation);
        jdbc.update("UPDATE dining_reservation_attendee SET status='CANCELLED' WHERE reservation_id=?", reservation);
        history(reservation, "CANCEL", passengers.get(actor));
    }

    private void release(UUID reservation, String passenger, UUID host) {
        jdbc.update("""
                UPDATE dining_reservation_attendee a SET status='RELEASED',released_at=s.starts_at+interval '15 minutes',released_by=?
                FROM dining_session s WHERE s.id=a.session_id AND a.reservation_id=? AND a.passenger_id=?
                """, host, reservation, passengers.get(passenger));
    }

    private void enter(UUID reservation, String passenger, String admission, int minutes, UUID host) {
        jdbc.update("""
                INSERT INTO dining_entry(session_id,passenger_id,attendee_id,admission,late_minutes,place_was_released,counts_for_meal_limit,recorded_by,recorded_at)
                SELECT a.session_id,a.passenger_id,a.id,?,?,false,false,?,s.starts_at+make_interval(mins => ?)
                FROM dining_reservation_attendee a JOIN dining_session s ON s.id=a.session_id WHERE a.reservation_id=? AND a.passenger_id=?
                """, admission, admission.equals("LATE") ? minutes : null, host, minutes, reservation, passengers.get(passenger));
    }

    private void exception(UUID reservation, String passenger, String reason, UUID host) {
        jdbc.update("""
                INSERT INTO dining_entry(session_id,passenger_id,attendee_id,admission,exception_reason,place_was_released,counts_for_meal_limit,recorded_by,recorded_at)
                SELECT a.session_id,a.passenger_id,a.id,'EXCEPTION',?,true,false,?,s.starts_at+interval '50 minutes'
                FROM dining_reservation_attendee a JOIN dining_session s ON s.id=a.session_id WHERE a.reservation_id=? AND a.passenger_id=?
                """, reason, host, reservation, passengers.get(passenger));
    }

    private void walkIn(String session, String passenger, UUID host) {
        jdbc.update("""
                INSERT INTO dining_entry(session_id,passenger_id,attendee_id,admission,place_was_released,counts_for_meal_limit,recorded_by,recorded_at)
                SELECT id,?,NULL,'WALK_IN',false,true,?,starts_at+interval '20 minutes' FROM dining_session WHERE id=?
                """, passengers.get(passenger), host, sessions.get(session));
    }

    private String summary() {
        return "Seeded " + jdbc.queryForObject("SELECT count(*) FROM staff_account", Integer.class) + " staff accounts, "
                + jdbc.queryForObject("SELECT count(*) FROM passenger_passenger", Integer.class) + " passengers, "
                + jdbc.queryForObject("SELECT count(*) FROM dining_session", Integer.class) + " dining sessions, and "
                + jdbc.queryForObject("SELECT count(*) FROM dining_reservation", Integer.class) + " reservations for " + today + " (" + ZONE + ").";
    }
}
