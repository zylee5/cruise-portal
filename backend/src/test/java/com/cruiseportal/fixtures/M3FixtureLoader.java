package com.cruiseportal.fixtures;

import com.cruiseportal.passenger.PassengerDemoSupport;
import com.cruiseportal.staffaccess.StaffFixtureSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/** Explicit local-only M3 fixture tool. The application runtime excludes all fixture tooling. */
public final class M3FixtureLoader {
    private static final String LOCAL_DATABASE = "jdbc:postgresql://postgres:5432/cruise_portal";
    private static final SecureRandom RANDOM = new SecureRandom();
    private M3FixtureLoader() {}

    public static void main(String[] args) {
        if (args.length != 0 || !LOCAL_DATABASE.equals(System.getenv("SPRING_DATASOURCE_URL"))) {
            System.err.println("Run the M3 loader against the local Compose database with no arguments.");
            System.exit(1);
            return;
        }
        try (var db = DriverManager.getConnection(LOCAL_DATABASE, System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"))) {
            db.setAutoCommit(false);
            Path destination = Path.of("/m3/dining-scenarios.md");
            Path temporary = null;
            try {
                String credentials = load(db, System.getenv("PASSENGER_PIN_LOOKUP_KEY_FILE"));
                temporary = Files.createTempFile(destination.getParent(), ".dining-scenarios-", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                Files.writeString(temporary, credentials);
                db.commit();
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception failure) {
                db.rollback();
                if (temporary != null) {
                    Files.deleteIfExists(temporary);
                }
                throw failure;
            }
        } catch (ReloadRefused failure) {
            System.err.println(failure.getMessage());
            System.exit(1);
        } catch (Exception failure) {
            System.err.println("M3 loading failed. Check existing loaders, migrations, keys, and the writable .local directory.");
            System.exit(1);
        }
    }

    public static String load(Connection db, String keyFile) {
        if (isAutoCommit(db)) {
            throw new IllegalStateException("M3 fixtures require one transaction");
        }
        var jdbc = new JdbcTemplate(new SingleConnectionDataSource(db, true));
        jdbc.queryForList("SELECT pg_advisory_xact_lock(6006,3)");
        var previous = jdbc.queryForObject("""
                SELECT max(s.ends_at) FROM dining_session s JOIN restaurant r ON r.id=s.restaurant_id WHERE r.name LIKE 'Fictional M3 %'
                """, Timestamp.class);
        Instant now = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant().truncatedTo(ChronoUnit.MINUTES);
        if (previous != null && previous.toInstant().isAfter(now)) {
            throw new ReloadRefused("M3 sessions have not ended. Run again after " + previous.toInstant() + ".");
        }
        var voyages = jdbc.queryForList("SELECT * FROM voyage_voyage WHERE status='ACTIVE'");
        if (voyages.size() != 1) {
            throw new IllegalStateException("Load one active voyage first");
        }
        var voyageRow = voyages.getFirst();
        UUID voyage = (UUID) voyageRow.get("id");
        String timezone = voyageRow.get("ship_timezone").toString();
        var localNow = LocalDateTime.ofInstant(now, ZoneId.of(timezone));
        validateTimes(localNow);
        if (localNow.toLocalDate().isBefore(((java.sql.Date) voyageRow.get("start_date")).toLocalDate())
                || localNow.toLocalDate().isAfter(((java.sql.Date) voyageRow.get("end_date")).toLocalDate())) {
            throw new ReloadRefused("Today is outside the active voyage dates. Load current fictional voyage data first.");
        }
        if (jdbc.queryForObject("SELECT count(*) FROM restaurant WHERE name IN ('Fictional Coral Dining','Fictional Harbor Grill')", Integer.class) != 2
                || jdbc.queryForObject("SELECT count(*) FROM dining_session WHERE voyage_id=?", Integer.class, voyage) == 0
                || jdbc.queryForObject("SELECT count(*) FROM passenger_credential", Integer.class) == 0) {
            throw new IllegalStateException("Run the foundation, staff, passenger and dining loaders first");
        }
        String tag = UUID.randomUUID().toString().substring(0, 8).toUpperCase(java.util.Locale.ROOT);
        Map<String, UUID> people = new LinkedHashMap<>();
        Map<UUID, String> pins = new LinkedHashMap<>();
        var staffRows = new ArrayList<String>();
        group(jdbc, db, keyFile, voyage, "M3-SAMPLE-" + tag, "Sample", List.of("Iris", "Joel", "Kai"), people, pins);
        group(jdbc, db, keyFile, voyage, "M3-EXAMPLE-" + tag, "Example", List.of("Lena", "Mara", "Nils", "Omar", "Paz"), people, pins);
        group(jdbc, db, keyFile, voyage, "M3-EXTRA-" + tag, "Demo", List.of("Quinn", "Rae", "Sasha", "Theo", "Uma", "Vic", "Wren", "Xavi", "Yves", "Zara", "Zed"), people, pins);
        UUID sam = staff(jdbc, db, "Sam Lee", "Reservations, attendance and menus at Coral, Harbor and every session below. No session management.", staffRows);
        UUID menu = staff(jdbc, db, "Fictional Menu Reviewer", "Menus at Coral only.", staffRows);
        UUID door = staff(jdbc, db, "Fictional Door Reviewer", "Attendance at session F only.", staffRows);
        UUID sessions = staff(jdbc, db, "Fictional Sessions Reviewer", "Sessions at Coral only.", staffRows);
        UUID samRole = role(jdbc, sam, "M3 reservations attendance menus " + tag, List.of("dining.reservations.access", "dining.attendance.scan", "dining.menus.manage"));
        UUID menuRole = role(jdbc, sam, "M3 menus " + tag, List.of("dining.menus.manage"));
        UUID doorRole = role(jdbc, sam, "M3 attendance " + tag, List.of("dining.attendance.scan"));
        UUID sessionRole = role(jdbc, sam, "M3 sessions " + tag, List.of("dining.sessions.manage"));
        var restaurants = jdbc.queryForList("SELECT id FROM restaurant WHERE name IN ('Fictional Coral Dining','Fictional Harbor Grill')", UUID.class);
        for (var restaurant : restaurants) {
            assign(jdbc, sam, samRole, restaurant);
        }
        UUID coral = jdbc.queryForObject("SELECT id FROM restaurant WHERE name='Fictional Coral Dining'", UUID.class);
        assign(jdbc, menu, menuRole, coral);
        assign(jdbc, sessions, sessionRole, coral);
        var sessionRows = new ArrayList<Session>();
        var scenarios = new ArrayList<Scenario>();
        UUID a = session(jdbc, voyage, timezone, localNow, tag, "A Before start", 5, 105, 4, "RESERVATION_AND_WALK_IN", "DINNER", "Starts in 5 min; scan open", sessionRows);
        reserve(jdbc, a, sam, people, List.of("Lena"), null);
        scenarios.add(scenario("A", "Reserved", "Lena", "ADMITTED · Admitted with reservation"));
        UUID b = session(jdbc, voyage, timezone, localNow, tag, "B In grace", -5, 105, 6, "RESERVATION_AND_WALK_IN", "DINNER", "In grace period; release not open", sessionRows);
        reserve(jdbc, b, sam, people, List.of("Iris", "Joel", "Kai"), null);
        seedEntry(jdbc, b, people.get("Kai"), sam);
        scenarios.add(scenario("B", "Reserved", "Iris / Joel", "ADMITTED · Admitted with reservation; release: RELEASE_NOT_OPEN"));
        scenarios.add(scenario("B", "Entry exists", "Kai", "ALREADY_RECORDED · Already recorded"));
        UUID c = session(jdbc, voyage, timezone, localNow, tag, "C Late", -20, 105, 4, "RESERVATION_AND_WALK_IN", "DINNER", "After grace, before cutoff", sessionRows);
        reserve(jdbc, c, sam, people, List.of("Mara", "Nils"), "Mara");
        scenarios.add(scenario("C", "Place released", "Mara", "CAN_ADMIT_LATE · Place released at HH:mm → Admit late → ADMITTED"));
        scenarios.add(scenario("C", "Place held", "Nils", "ADMITTED · Admitted 20 min late (increases with time)"));
        UUID d = session(jdbc, voyage, timezone, localNow, tag, "D Exception free", -40, 105, 4, "RESERVATION_AND_WALK_IN", "DINNER", "After cutoff; seats free", sessionRows);
        reserve(jdbc, d, sam, people, List.of("Omar", "Paz"), "Paz");
        scenarios.add(scenario("D", "Place held / released", "Omar / Paz", "CAN_ADMIT_EXCEPTION · Late admission closed → Admit as exception → ADMITTED"));
        UUID e = session(jdbc, voyage, timezone, localNow, tag, "E Exception full", -40, 105, 1, "RESERVATION_AND_WALK_IN", "DINNER", "After cutoff; full", sessionRows);
        reserve(jdbc, e, sam, people, List.of("Quinn", "Rae"), "Quinn");
        scenarios.add(scenario("E", "Place released", "Quinn", "CANNOT_ADMIT · Cannot admit / No seats left"));
        UUID f = session(jdbc, voyage, timezone, localNow, tag, "F Walk in only", -10, 105, 6, "WALK_IN_ONLY", "DINNER", "Walk-in only", sessionRows);
        assign(jdbc, door, doorRole, restaurantOf(jdbc, f));
        scenarios.add(scenario("F", "Walk-in", "Sasha", "CAN_ADMIT_WALK_IN · Can admit as walk-in → ADMITTED · Admitted as walk-in"));
        UUID g = session(jdbc, voyage, timezone, localNow, tag, "G Reservation only", -5, 105, 4, "RESERVATION_ONLY", "DINNER", "Reservation only", sessionRows);
        scenarios.add(scenario("G", "Walk-in", "Theo", "CANNOT_ADMIT_WALK_IN / RESERVATION_ONLY · Reservations only for this session"));
        UUID h = session(jdbc, voyage, timezone, localNow, tag, "H No walk in seats", -5, 105, 1, "RESERVATION_AND_WALK_IN", "DINNER", "Full", sessionRows);
        reserve(jdbc, h, sam, people, List.of("Uma"), null);
        scenarios.add(scenario("H", "Walk-in", "Vic", "CANNOT_ADMIT_WALK_IN / NO_SEATS · All 1 seats are taken"));
        UUID history = session(jdbc, voyage, timezone, localNow, tag, "I Entry history", -110, 105, 2, "RESERVATION_AND_WALK_IN", "BREAKFAST", "Ended 5 min ago; Entry history", sessionRows);
        reserve(jdbc, history, sam, people, List.of("Wren"), null);
        seedEntry(jdbc, history, people.get("Wren"), sam);
        scenarios.add(scenario("I", "Reserved", "Wren", "SCAN_CLOSED · Scanning closed; history remains visible"));
        UUID soon = session(jdbc, voyage, timezone, localNow, tag, "J Ends soon", -100, 105, 2, "RESERVATION_AND_WALK_IN", "DINNER", "Ends in 5 min", sessionRows);
        reserve(jdbc, soon, sam, people, List.of("Zed"), null);
        scenarios.add(scenario("J", "Reserved", "Zed", "CAN_ADMIT_EXCEPTION; after end: SCAN_CLOSED"));
        UUID later = session(jdbc, voyage, timezone, localNow, tag, "K Later meal conflict", 120, 105, 2, "RESERVATION_ONLY", "DINNER", "Setup: Yves's later dinner", sessionRows);
        reserve(jdbc, later, sam, people, List.of("Yves"), null);
        UUID earlier = session(jdbc, voyage, timezone, localNow, tag, "L Earlier meal conflict", -110, 105, 2, "RESERVATION_ONLY", "DINNER", "Setup: Xavi's earlier dinner", sessionRows);
        reserve(jdbc, earlier, sam, people, List.of("Xavi"), null);
        UUID overlap = session(jdbc, voyage, timezone, localNow, tag, "M Overlap conflict", -5, 105, 2, "RESERVATION_ONLY", "LUNCH", "Setup: Zara's overlapping lunch", sessionRows);
        reserve(jdbc, overlap, sam, people, List.of("Zara"), null);
        scenarios.add(scenario("F", "Walk-in; meal limit (K / L)", "Yves / Xavi", "CANNOT_ADMIT_WALK_IN / MEAL_LIMIT · One complimentary dinner per day"));
        scenarios.add(scenario("F", "Walk-in; overlap (M)", "Zara", "CANNOT_ADMIT_WALK_IN / OVERLAP · Overlaps this session"));
        scenarios.add(scenario("D", "Walk-in after cutoff", "Vic", "CAN_ADMIT_WALK_IN → ADMITTED (consumes Vic’s meal limit)"));
        var allScenarioRestaurants = jdbc.queryForList("SELECT id FROM restaurant WHERE name LIKE ?", UUID.class, "Fictional M3 % " + tag);
        for (UUID restaurant : allScenarioRestaurants) {
            assign(jdbc, sam, samRole, restaurant);
        }
        var cards = PassengerDemoSupport.issueCards(db, keyFile);
        var output = new StringBuilder("# Dining scenarios\n\nFictional data only. Run code " + tag + ". Loaded at " + now + " (" + timezone + ").\n\n");
        output.append("Run the checks soon. Each phase changes with the server clock. The loader replaces active demo cards on a later run.\n\n");
        output.append("## Staff\n\n| Name | Staff ID | Password | Access |\n|---|---|---|---|\n");
        staffRows.forEach(row -> output.append(row).append('\n'));
        // List the base fictional passengers and this run's demo groups only. Earlier runs reuse the same names,
        // so their rows would point reviewers to passengers with no part in this run's scenarios.
        var passengers = jdbc.queryForList("""
                SELECT p.id,p.given_name,p.surname,g.booking_reference FROM passenger_passenger p
                JOIN passenger_booking_group g ON g.id=p.booking_group_id
                WHERE g.booking_reference NOT LIKE 'M3-%' OR g.booking_reference LIKE ?
                ORDER BY p.given_name,p.id
                """, "M3-%-" + tag);
        Map<String, String> cardOf = new LinkedHashMap<>();
        passengers.forEach(row -> cardOf.put(row.get("given_name").toString(), cards.get((UUID) row.get("id"))));
        // Cards that do not admit: participation ended, another voyage, and unknown input. Check them at session F.
        // Only the standard F-04 fixtures have Cy, Dee, and Eli.
        if (cardOf.containsKey("Cy")) {
            scenarios.add(scenario("F", "Participation ended", "Cy", "CARD_NOT_VALID · Card not valid / Not active on this voyage"));
        }
        if (cardOf.containsKey("Dee") && cardOf.containsKey("Eli")) {
            scenarios.add(scenario("F", "Other voyage", "Dee / Eli", "CARD_NOT_RECOGNISED"));
        }
        scenarios.add(new Scenario("F", "Unknown or malformed input", List.of(), "CARD_NOT_RECOGNISED · Card not recognised / No passenger on this voyage / Scan the card again"));
        Map<String, String> sessionOf = new LinkedHashMap<>();
        scenarios.forEach(s -> s.holders().forEach(name -> sessionOf.merge(name, s.session(), (x, y) -> x.contains(y) ? x : x + ", " + y)));
        output.append("\nSign in as each restricted account. Entry elsewhere must return ACCESS_DENIED and show no Entry link.\n\n")
                .append("## Passengers\n\nUse the PIN to sign in to the passenger portal. Cards scanned at a session are listed under that session.\n\n")
                .append("| Passenger | Booking reference | PIN | Card |\n|---|---|---|---|\n");
        for (var row : passengers) {
            String given = row.get("given_name").toString();
            output.append("| ").append(given).append(' ').append(row.get("surname")).append(" | ").append(row.get("booking_reference"))
                    .append(" | ").append(pins.getOrDefault((UUID) row.get("id"), "See demo-credentials.md"))
                    .append(" | ").append(sessionOf.containsKey(given) ? "Session " + sessionOf.get(given) : cardOf.get(given)).append(" |\n");
        }
        output.append("\n## Entry checks\n\nSign in as Sam Lee. Open the Entry page of each session and scan the card.\n");
        for (Session session : sessionRows) {
            output.append("\n### ").append(session.letter()).append(" · ").append(session.restaurant()).append("\n\n")
                    .append(session.phase()).append(". Session ID ").append(session.id()).append(".\n");
            var rows = scenarios.stream().filter(s -> s.session().equals(session.letter())).toList();
            if (rows.isEmpty()) {
                continue;
            }
            output.append("\n| Scan | Case | Expected code and frontend text |\n|---|---|---|\n");
            for (Scenario s : rows) {
                String scan = s.holders().isEmpty() ? "Any other text"
                        : String.join(" / ", s.holders().stream().map(name -> name + " · " + cardOf.get(name)).toList());
                output.append("| ").append(scan).append(" | ").append(s.scenario()).append(" | ").append(s.expected()).append(" |\n");
            }
            if (session.letter().equals("F")) {
                output.append("\nIf no other-voyage passenger exists, repeat setup in a fresh disposable database with the standard F-04 fixtures. Run this loader, then scan Dee or Eli.\n");
            }
        }
        output.append("\n## Menu checks\n\nRun `bash tests/local/load-menu-data.sh` once. Run `bash tests/local/make-menu-samples.sh`. Use Sam Lee.\n\n")
                .append("| Check | Action and expected result |\n|---|---|\n")
                .append("| Plan | Coral: set the lunch gap on today + 2. Save and reload. |\n| Rotation | Preview and apply a rotation. Existing dates remain. |\n")
                .append("| Library edit in use | Edit a planned menu. Confirm its usage and check the plan. |\n| Delete unused | Create an unused menu, then delete it. |\n")
                .append("| Permanent | Change Coral’s permanent sections and check the session menu. |\n| Session change | Change the future Harbor session menu. Check the retained change. Sam lacks sessions.manage. |\n")
                .append("| Passenger views | Sign in with an active passenger PIN. Check today through today + 2 menus, permanent sections, notes and session changes. Released attendees show Place released at HH:mm. |\n\n")
                .append("| Sample in .local/menu-samples | Expected result |\n|---|---|\n")
                .append("| menu-two-pages.pdf, menu.png, menu.jpg | PASSED |\n| menu-over-5mb.pdf | TOO_LARGE |\n| menu-eleven-pages.pdf | TOO_MANY_PAGES |\n")
                .append("| menu-6001px.png | IMAGE_TOO_LARGE |\n| menu-encrypted.pdf | UNREADABLE |\n| menu-text.pdf | UNSUPPORTED_TYPE |\n| menu-eicar.pdf | UNSUPPORTED_TYPE (raw EICAR text fails the type check before malware scanning) |\n| menu-malware.pdf | MALWARE_FOUND (a valid PDF with the EICAR test string attached) |\n");
        return output.toString();
    }

    public static void validateTimes(LocalDateTime now) {
        if (!now.minusMinutes(110).toLocalDate().equals(now.toLocalDate()) || !now.plusMinutes(225).toLocalDate().equals(now.toLocalDate())) {
            throw new ReloadRefused("M3 scenarios would cross midnight. Run between 01:50 and 20:14 ship-local time.");
        }
    }

    private static boolean isAutoCommit(Connection db) {
        try {
            return db.getAutoCommit();
        } catch (java.sql.SQLException failure) {
            throw new IllegalStateException("Database unavailable");
        }
    }

    private static void group(JdbcTemplate jdbc, Connection db, String key, UUID voyage, String reference, String surname,
            List<String> names, Map<String, UUID> people, Map<UUID, String> pins) {
        UUID primary = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        UUID group = jdbc.queryForObject("INSERT INTO passenger_booking_group(voyage_id,booking_reference,primary_passenger_id) VALUES (?,?,?) RETURNING id", UUID.class, voyage, reference, primary);
        for (String name : names) {
            UUID id = jdbc.queryForObject("""
                    INSERT INTO passenger_passenger(id,booking_group_id,given_name,surname,birth_date,participation_active,onboard)
                    VALUES (?,?,?,?,?::date,true,true) RETURNING id
                    """, UUID.class, name.equals(names.getFirst()) ? primary : jdbc.queryForObject("SELECT uuidv7()", UUID.class), group, name, surname, name.equals("Kai") ? "2015-01-01" : "1990-01-01");
            people.put(name, id);
        }
        jdbc.update("UPDATE passenger_booking_group SET primary_passenger_id=? WHERE id=?", people.get(names.getFirst()), group);
        pins.putAll(PassengerDemoSupport.issuePins(db, group, key));
    }

    private static UUID staff(JdbcTemplate jdbc, Connection db, String name, String access, List<String> output) {
        var row = jdbc.queryForMap("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING id,staff_id");
        UUID id = (UUID) row.get("id");
        String staffId = row.get("staff_id").toString();
        StaffFixtureSupport.completeNamed(db, id, staffId, name, false);
        String password = "M3-" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(RANDOM.generateSeed(24));
        jdbc.update("INSERT INTO staff_credential(staff_account_id,password_hash,kind) VALUES (?,?,'PERMANENT')", id,
                new Argon2PasswordEncoder(16, 32, 1, 65536, 3).encode(password));
        output.add("| " + name + " | " + staffId + " | " + password + " | " + access + " |");
        return id;
    }

    private static UUID role(JdbcTemplate jdbc, UUID actor, String name, List<String> permissions) {
        UUID id = jdbc.queryForObject("INSERT INTO staff_role(venue_type,name) VALUES ('RESTAURANT',?) RETURNING id", UUID.class, name);
        for (String permission : permissions) {
            jdbc.update("INSERT INTO staff_role_permission(role_id,venue_type,permission) VALUES (?,'RESTAURANT',?)", id, permission);
        }
        jdbc.update("INSERT INTO staff_role_version(role_id,revision,name,permissions,changed_by) SELECT id,revision,name,ARRAY(SELECT permission FROM staff_role_permission WHERE role_id=? ORDER BY permission),? FROM staff_role WHERE id=?", id, actor, id);
        return id;
    }

    private static void assign(JdbcTemplate jdbc, UUID staff, UUID role, UUID restaurant) {
        jdbc.update("INSERT INTO staff_venue_assignment(staff_account_id,role_id,restaurant_id) VALUES (?,?,?)", staff, role, restaurant);
        jdbc.update("UPDATE staff_account SET assignment_revision=assignment_revision+1 WHERE id=?", staff);
    }

    private static UUID restaurantOf(JdbcTemplate jdbc, UUID session) {
        return jdbc.queryForObject("SELECT restaurant_id FROM dining_session WHERE id=?", UUID.class, session);
    }

    private static UUID session(JdbcTemplate jdbc, UUID voyage, String timezone, LocalDateTime now, String tag, String name, int offset, int length,
            int seats, String admission, String meal, String phase, List<Session> rows) {
        String restaurantName = "Fictional M3 " + name + " " + tag;
        UUID restaurant = jdbc.queryForObject("INSERT INTO restaurant(name,default_seats,default_admission_type) VALUES (?,?,?) RETURNING id", UUID.class, restaurantName, seats, admission);
        jdbc.update("INSERT INTO dining_restaurant_version(restaurant_id,revision,snapshot) SELECT id,revision,to_jsonb(r) FROM restaurant r WHERE id=?", restaurant);
        var start = now.plusMinutes(offset);
        var end = start.plusMinutes(length);
        UUID session = jdbc.queryForObject("""
                INSERT INTO dining_session(restaurant_id,voyage_id,timezone,session_date,meal_period,local_start,local_end,seats,admission_type)
                VALUES (?,?,?,?,?,?,?,?,?) RETURNING id
                """, UUID.class, restaurant, voyage, timezone, start.toLocalDate(), meal, start.toLocalTime(), end.toLocalTime(), seats, admission);
        jdbc.update("INSERT INTO dining_session_version(session_id,revision,snapshot,deleted) SELECT id,revision,to_jsonb(s),false FROM dining_session s WHERE id=?", session);
        rows.add(new Session(name.substring(0, 1), restaurantName, session, phase));
        return session;
    }

    private static void reserve(JdbcTemplate jdbc, UUID session, UUID staff, Map<String, UUID> people, List<String> names, String released) {
        UUID owner = people.get(names.getFirst());
        UUID reservation = jdbc.queryForObject("INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id", UUID.class, session, owner, owner);
        for (String name : names) {
            jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)", reservation, session, people.get(name));
            if (name.equals(released)) {
                jdbc.update("UPDATE dining_reservation_attendee SET status='RELEASED',released_at=clock_timestamp()-interval '1 minute',released_by=? WHERE reservation_id=? AND passenger_id=?", staff, reservation, people.get(name));
            }
        }
        jdbc.update("""
                INSERT INTO dining_reservation_history(reservation_id,revision,action,actor_passenger_id,snapshot)
                SELECT r.id,revision,'CREATE',created_by,jsonb_build_object('header',to_jsonb(r),'attendees',
                (SELECT jsonb_agg(to_jsonb(a) ORDER BY added_order) FROM dining_reservation_attendee a WHERE a.reservation_id=r.id)) FROM dining_reservation r WHERE id=?
                """, reservation);
    }

    private static void seedEntry(JdbcTemplate jdbc, UUID session, UUID passenger, UUID staff) {
        jdbc.update("""
                INSERT INTO dining_entry(session_id,passenger_id,attendee_id,admission,place_was_released,counts_for_meal_limit,recorded_by,recorded_at)
                SELECT ?,?,a.id,'ON_TIME',false,false,?,s.starts_at FROM dining_reservation_attendee a JOIN dining_session s ON s.id=a.session_id
                WHERE a.session_id=? AND a.passenger_id=?
                """, session, passenger, staff, session, passenger);
    }

    /** One scan check. Holders are given names, separated by " / " when two passengers give the same result. */
    private static Scenario scenario(String session, String scenario, String holders, String expected) {
        return new Scenario(session, scenario, List.of(holders.split(" / ")), expected);
    }

    private record Session(String letter, String restaurant, UUID id, String phase) {}

    private record Scenario(String session, String scenario, List<String> holders, String expected) {}

    static final class ReloadRefused extends RuntimeException {
        ReloadRefused(String message) { super(message); }
    }
}
