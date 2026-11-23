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
            Path destination = Path.of("/m3/m3-demo-credentials.md");
            Path temporary = null;
            try {
                String credentials = load(db, System.getenv("PASSENGER_PIN_LOOKUP_KEY_FILE"));
                temporary = Files.createTempFile(destination.getParent(), ".m3-", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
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
        var pinRows = new ArrayList<String>();
        group(jdbc, db, keyFile, voyage, "M3-SAMPLE-" + tag, "Sample", List.of("Iris", "Joel", "Kai"), people, pinRows);
        group(jdbc, db, keyFile, voyage, "M3-EXAMPLE-" + tag, "Example", List.of("Lena", "Mara", "Nils", "Omar", "Paz"), people, pinRows);
        group(jdbc, db, keyFile, voyage, "M3-EXTRA-" + tag, "Demo", List.of("Quinn", "Rae", "Sasha", "Theo", "Uma", "Vic", "Wren", "Xavi", "Yves", "Zara", "Zed"), people, pinRows);
        UUID sam = staff(jdbc, db, "Sam Lee", pinRows);
        UUID menu = staff(jdbc, db, "Fictional Menu Reviewer", pinRows);
        UUID door = staff(jdbc, db, "Fictional Door Reviewer", pinRows);
        UUID sessions = staff(jdbc, db, "Fictional Sessions Reviewer", pinRows);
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
        var scenarios = new ArrayList<String>();
        UUID a = session(jdbc, voyage, timezone, localNow, tag, "A Before start", 5, 105, 4, "RESERVATION_AND_WALK_IN", "DINNER");
        reserve(jdbc, a, sam, people, List.of("Lena"), null);
        scenario(jdbc, scenarios, a, "A: starts in 5 min; scan open", "Lena", "ADMITTED · Admitted with reservation");
        UUID b = session(jdbc, voyage, timezone, localNow, tag, "B In grace", -5, 105, 6, "RESERVATION_AND_WALK_IN", "DINNER");
        reserve(jdbc, b, sam, people, List.of("Iris", "Joel", "Kai"), null);
        seedEntry(jdbc, b, people.get("Kai"), sam);
        scenario(jdbc, scenarios, b, "B: in grace; release closed", "Iris / Joel", "ADMITTED · Admitted with reservation; release: RELEASE_NOT_OPEN");
        scenario(jdbc, scenarios, b, "B: entry exists", "Kai", "ALREADY_RECORDED · Already recorded");
        UUID c = session(jdbc, voyage, timezone, localNow, tag, "C Late", -20, 105, 4, "RESERVATION_AND_WALK_IN", "DINNER");
        reserve(jdbc, c, sam, people, List.of("Mara", "Nils"), "Mara");
        scenario(jdbc, scenarios, c, "C: after grace, before cutoff", "Mara", "CAN_ADMIT_LATE · Place released at HH:mm → Admit late → ADMITTED");
        scenario(jdbc, scenarios, c, "C: held place", "Nils", "ADMITTED · Admitted 20 min late (increases with time)");
        UUID d = session(jdbc, voyage, timezone, localNow, tag, "D Exception free", -40, 105, 4, "RESERVATION_AND_WALK_IN", "DINNER");
        reserve(jdbc, d, sam, people, List.of("Omar", "Paz"), "Paz");
        scenario(jdbc, scenarios, d, "D: after cutoff; free seats", "Omar / Paz", "CAN_ADMIT_EXCEPTION · Late admission closed → Admit as exception → ADMITTED (held / released)");
        UUID e = session(jdbc, voyage, timezone, localNow, tag, "E Exception full", -40, 105, 1, "RESERVATION_AND_WALK_IN", "DINNER");
        reserve(jdbc, e, sam, people, List.of("Quinn", "Rae"), "Quinn");
        scenario(jdbc, scenarios, e, "E: after cutoff; full", "Quinn", "CANNOT_ADMIT · Cannot admit / No seats left");
        UUID f = session(jdbc, voyage, timezone, localNow, tag, "F Walk in only", -10, 105, 6, "WALK_IN_ONLY", "DINNER");
        assign(jdbc, door, doorRole, restaurantOf(jdbc, f));
        scenario(jdbc, scenarios, f, "F: walk-in only", "Sasha", "CAN_ADMIT_WALK_IN · Can admit as walk-in → ADMITTED · Admitted as walk-in");
        UUID g = session(jdbc, voyage, timezone, localNow, tag, "G Reservation only", -5, 105, 4, "RESERVATION_ONLY", "DINNER");
        scenario(jdbc, scenarios, g, "G: reservation only", "Theo", "CANNOT_ADMIT_WALK_IN / RESERVATION_ONLY · Reservations only for this session");
        UUID h = session(jdbc, voyage, timezone, localNow, tag, "H No walk in seats", -5, 105, 1, "RESERVATION_AND_WALK_IN", "DINNER");
        reserve(jdbc, h, sam, people, List.of("Uma"), null);
        scenario(jdbc, scenarios, h, "H: full", "Vic", "CANNOT_ADMIT_WALK_IN / NO_SEATS · All 1 seats are taken");
        UUID history = session(jdbc, voyage, timezone, localNow, tag, "I Entry history", -110, 105, 2, "RESERVATION_AND_WALK_IN", "BREAKFAST");
        reserve(jdbc, history, sam, people, List.of("Wren"), null);
        seedEntry(jdbc, history, people.get("Wren"), sam);
        scenario(jdbc, scenarios, history, "I: ended 5 min ago; Entry history", "Wren", "SCAN_CLOSED · Scanning closed; history remains visible");
        UUID soon = session(jdbc, voyage, timezone, localNow, tag, "J Ends soon", -100, 105, 2, "RESERVATION_AND_WALK_IN", "DINNER");
        reserve(jdbc, soon, sam, people, List.of("Zed"), null);
        scenario(jdbc, scenarios, soon, "J: ends in 5 min", "Zed", "CAN_ADMIT_EXCEPTION; after end: SCAN_CLOSED");
        UUID later = session(jdbc, voyage, timezone, localNow, tag, "K Later meal conflict", 120, 105, 2, "RESERVATION_ONLY", "DINNER");
        reserve(jdbc, later, sam, people, List.of("Yves"), null);
        UUID earlier = session(jdbc, voyage, timezone, localNow, tag, "L Earlier meal conflict", -110, 105, 2, "RESERVATION_ONLY", "DINNER");
        reserve(jdbc, earlier, sam, people, List.of("Xavi"), null);
        UUID overlap = session(jdbc, voyage, timezone, localNow, tag, "M Overlap conflict", -5, 105, 2, "RESERVATION_ONLY", "LUNCH");
        reserve(jdbc, overlap, sam, people, List.of("Zara"), null);
        scenario(jdbc, scenarios, f, "F: complimentary meal limit (later / earlier reservation)", "Yves / Xavi", "CANNOT_ADMIT_WALK_IN / MEAL_LIMIT · One complimentary dinner per day");
        scenario(jdbc, scenarios, f, "F: overlap at another restaurant, different meal", "Zara", "CANNOT_ADMIT_WALK_IN / OVERLAP · Overlaps this session");
        scenario(jdbc, scenarios, d, "D: walk-in after cutoff", "Vic", "CAN_ADMIT_WALK_IN → ADMITTED (consumes Vic’s meal limit)");
        var allScenarioRestaurants = jdbc.queryForList("SELECT id FROM restaurant WHERE name LIKE ?", UUID.class, "Fictional M3 % " + tag);
        for (UUID restaurant : allScenarioRestaurants) {
            assign(jdbc, sam, samRole, restaurant);
        }
        var cards = PassengerDemoSupport.issueCards(db, keyFile);
        var output = new StringBuilder("# M3 local demo credentials\n\nFictional data only. Loaded at " + now + " (" + timezone + ").\n\n");
        output.append("Run the checks soon. Each phase changes with the server clock. The loader replaces active demo cards on a later run.\n\n");
        output.append("## Staff IDs, passwords, booking references and PINs\n\n| Name / reference | ID / passenger | Password / PIN |\n|---|---|---|\n");
        pinRows.forEach(row -> output.append(row).append('\n'));
        output.append("\nSam Lee: reservations, attendance and menus at Coral, Harbor and all restaurants in this run. No session management.\n")
                .append("Menu Reviewer: menus at Coral only. Door Reviewer: attendance at F only. Sessions Reviewer: sessions at Coral only.\n")
                .append("Sign in as each restricted account. Entry elsewhere must return ACCESS_DENIED and show no Entry link.\n\n")
                .append("## Cards\n\n| Passenger | Booking reference | Voyage status | Participation | Card |\n|---|---|---|---|---|\n");
        // List the base fictional passengers and this run's demo groups only. Earlier runs reuse the same names,
        // so their rows would point reviewers to passengers with no part in this run's scenarios.
        for (var row : jdbc.queryForList("""
                SELECT p.id,p.given_name,p.surname,p.participation_active,g.booking_reference,v.status FROM passenger_passenger p
                JOIN passenger_booking_group g ON g.id=p.booking_group_id JOIN voyage_voyage v ON v.id=g.voyage_id
                WHERE g.booking_reference NOT LIKE 'M3-%' OR g.booking_reference LIKE ?
                ORDER BY p.given_name,p.id
                """, "M3-%-" + tag)) {
            output.append("| ").append(row.get("given_name")).append(' ').append(row.get("surname")).append(" | ").append(row.get("booking_reference"))
                    .append(" | ").append(row.get("status")).append(" | ").append(row.get("participation_active")).append(" | ")
                    .append(cards.get((UUID) row.get("id"))).append(" |\n");
        }
        output.append("\nScan Cy at F: CARD_NOT_VALID · Card not valid / Not active on this voyage. Scan Dee/Eli at F: CARD_NOT_RECOGNISED (other voyage).\n")
                .append("If no other-voyage passenger exists, repeat setup in a fresh disposable database with the standard F-04 fixtures. Run this loader, then scan Dee or Eli.\n")
                .append("Unknown or malformed input: CARD_NOT_RECOGNISED · Card not recognised / No passenger on this voyage / Scan the card again.\n\n")
                .append("## Scenarios (sign in as Sam Lee)\n\n| Restaurant / session | Phase | Card (use table above) | Expected code and frontend text |\n|---|---|---|---|\n");
        scenarios.forEach(row -> output.append(row).append('\n'));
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
            List<String> names, Map<String, UUID> people, List<String> output) {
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
        PassengerDemoSupport.issuePins(db, group, key).forEach((id, pin) -> {
            String name = jdbc.queryForObject("SELECT given_name || ' ' || surname FROM passenger_passenger WHERE id=?", String.class, id);
            output.add("| " + reference + " | " + name + " (" + id + ") | " + pin + " |");
        });
    }

    private static UUID staff(JdbcTemplate jdbc, Connection db, String name, List<String> output) {
        var row = jdbc.queryForMap("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING id,staff_id");
        UUID id = (UUID) row.get("id");
        String staffId = row.get("staff_id").toString();
        StaffFixtureSupport.completeNamed(db, id, staffId, name, false);
        String password = "M3-" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(RANDOM.generateSeed(24));
        jdbc.update("INSERT INTO staff_credential(staff_account_id,password_hash,kind) VALUES (?,?,'PERMANENT')", id,
                new Argon2PasswordEncoder(16, 32, 1, 65536, 3).encode(password));
        output.add("| " + name + " | " + staffId + " | " + password + " |");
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

    private static UUID session(JdbcTemplate jdbc, UUID voyage, String timezone, LocalDateTime now, String tag, String name, int offset, int length, int seats, String admission, String meal) {
        UUID restaurant = jdbc.queryForObject("INSERT INTO restaurant(name,default_seats,default_admission_type) VALUES (?,?,?) RETURNING id", UUID.class, "Fictional M3 " + name + " " + tag, seats, admission);
        jdbc.update("INSERT INTO dining_restaurant_version(restaurant_id,revision,snapshot) SELECT id,revision,to_jsonb(r) FROM restaurant r WHERE id=?", restaurant);
        var start = now.plusMinutes(offset);
        var end = start.plusMinutes(length);
        UUID session = jdbc.queryForObject("""
                INSERT INTO dining_session(restaurant_id,voyage_id,timezone,session_date,meal_period,local_start,local_end,seats,admission_type)
                VALUES (?,?,?,?,?,?,?,?,?) RETURNING id
                """, UUID.class, restaurant, voyage, timezone, start.toLocalDate(), meal, start.toLocalTime(), end.toLocalTime(), seats, admission);
        jdbc.update("INSERT INTO dining_session_version(session_id,revision,snapshot,deleted) SELECT id,revision,to_jsonb(s),false FROM dining_session s WHERE id=?", session);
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

    private static void scenario(JdbcTemplate jdbc, List<String> rows, UUID session, String phase, String card, String expected) {
        String restaurant = jdbc.queryForObject("SELECT r.name FROM restaurant r JOIN dining_session s ON s.restaurant_id=r.id WHERE s.id=?", String.class, session);
        rows.add("| " + restaurant + " / " + session + " | " + phase + " | " + card + " | " + expected + " |");
    }

    static final class ReloadRefused extends RuntimeException {
        ReloadRefused(String message) { super(message); }
    }
}
