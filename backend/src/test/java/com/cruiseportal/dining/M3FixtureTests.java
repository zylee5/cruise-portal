package com.cruiseportal.dining;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cruiseportal.fixtures.M3FixtureLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.transaction.support.TransactionTemplate;

class M3FixtureTests extends DiningEntryTestSupport {
    @TempDir Path directory;

    @Test
    void loaderCoversScenariosHashesAllCredentialsAndRefusesReload() throws Exception {
        prepare();
        var key = directory.resolve("disposable.key");
        Files.writeString(key, Base64.getEncoder().encodeToString(new byte[32]));
        String credentials = new TransactionTemplate(manager).execute(status -> jdbc.execute((ConnectionCallback<String>) db -> M3FixtureLoader.load(db, key.toString())));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_session s JOIN restaurant r ON r.id=s.restaurant_id WHERE r.name LIKE 'Fictional M3 %'", Integer.class)).isEqualTo(13);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_passenger", Integer.class)).isEqualTo(jdbc.queryForObject("SELECT count(*) FROM passenger_cruise_card WHERE revoked_at IS NULL", Integer.class));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_credential WHERE kind='PERMANENT'", Integer.class)).isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT password_hash FROM staff_credential", String.class)).allSatisfy(hash -> assertThat(hash).startsWith("$argon2id$"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_credential", Integer.class)).isEqualTo(20);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_passenger WHERE given_name='Kai' AND birth_date='2015-01-01'", Integer.class)).isEqualTo(1);
        for (var row : jdbc.queryForList("SELECT id,given_name FROM passenger_passenger")) {
            String given = row.get("given_name").toString();
            UUID id = (UUID) row.get("id");
            // A scanned card is under its session as "Name · CC-…". Any other card is in the Passengers table.
            var match = java.util.regex.Pattern.compile("(?:" + given + " · |\\| " + given + " \\S+ \\| [^|]+ \\| [^|]+ \\| )(CC-[0-9A-Z]{16})").matcher(credentials);
            assertThat(match.find()).as(given).isTrue();
            String credential = match.group(1);
            assertThat(credential).matches("CC-[0-9A-HJKMNP-TV-Z]{16}");
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
            assertThat(jdbc.queryForObject("SELECT credential_hash FROM passenger_cruise_card WHERE passenger_id=?", byte[].class, id))
                    .isEqualTo(mac.doFinal(("cruise-card:" + credential).getBytes(StandardCharsets.US_ASCII)));
            cards.put(given, id);
        }
        assertResult("A Before start", "Lena", "ADMITTED");
        assertResult("B In grace", "Iris", "ADMITTED");
        assertResult("B In grace", "Kai", "ALREADY_RECORDED");
        assertResult("C Late", "Mara", "CAN_ADMIT_LATE");
        assertResult("C Late", "Nils", "ADMITTED");
        assertResult("D Exception free", "Omar", "CAN_ADMIT_EXCEPTION");
        assertResult("D Exception free", "Paz", "CAN_ADMIT_EXCEPTION");
        assertResult("E Exception full", "Quinn", "CANNOT_ADMIT");
        assertResult("F Walk in only", "Sasha", "CAN_ADMIT_WALK_IN");
        assertThat(scan(find("G Reservation only"), "Theo").path("reason").asString()).isEqualTo("RESERVATION_ONLY");
        assertThat(scan(find("H No walk in seats"), "Vic").path("reason").asString()).isEqualTo("NO_SEATS");
        for (String name : List.of("Yves", "Xavi")) {
            assertThat(scan(find("F Walk in only"), name).path("reason").asString()).isEqualTo("MEAL_LIMIT");
        }
        assertThat(scan(find("F Walk in only"), "Zara").path("reason").asString()).isEqualTo("OVERLAP");
        assertResult("I Entry history", "Wren", "SCAN_CLOSED");
        assertThat(page(find("I Entry history")).path("arrived").size()).isEqualTo(1);
        assertThatThrownBy(() -> new TransactionTemplate(manager).execute(status -> jdbc.execute((ConnectionCallback<String>) db -> M3FixtureLoader.load(db, key.toString()))))
                .hasMessageContaining("Run again after");
        assertThat(credentials).contains("Sam Lee", "load-menu-data.sh", "make-menu-samples.sh", "menu-encrypted.pdf", "menu-eicar.pdf", "menu-malware.pdf");
        // No active passenger has overlapping allocations or two complimentary places for the same meal/date.
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM dining_reservation_attendee a JOIN dining_reservation_attendee b ON a.passenger_id=b.passenger_id AND a.id<b.id
                JOIN dining_session s ON s.id=a.session_id JOIN dining_session t ON t.id=b.session_id
                WHERE a.status='ACTIVE' AND b.status='ACTIVE' AND
                ((s.starts_at<t.ends_at AND t.starts_at<s.ends_at) OR (s.meal_period=t.meal_period AND s.session_date=t.session_date))
                """, Integer.class)).isZero();
    }

    @Test
    void credentialFileListsOnlyThisRunsDemoPassengers() throws Exception {
        prepare();
        // An earlier run left a demo group with the same names. Its rows must not appear in this run's file.
        UUID voyage = jdbc.queryForObject("SELECT voyage_id FROM passenger_booking_group WHERE id=?", UUID.class, group);
        UUID earlier = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        // The group and its primary passenger refer to each other. The check runs at commit, so insert both in one transaction.
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            UUID earlierGroup = jdbc.queryForObject("""
                    INSERT INTO passenger_booking_group(voyage_id,booking_reference,primary_passenger_id) VALUES (?,'M3-EXTRA-0LD0RUN0',?) RETURNING id
                    """, UUID.class, voyage, earlier);
            jdbc.update("""
                    INSERT INTO passenger_passenger(id,booking_group_id,given_name,surname,birth_date,participation_active,onboard)
                    VALUES (?,?,'Theo','Demo','1990-01-01',true,true)
                    """, earlier, earlierGroup);
        });
        var key = directory.resolve("disposable.key");
        Files.writeString(key, Base64.getEncoder().encodeToString(new byte[32]));
        String credentials = new TransactionTemplate(manager).execute(status -> jdbc.execute((ConnectionCallback<String>) db -> M3FixtureLoader.load(db, key.toString())));
        String cards = credentials.substring(credentials.indexOf("## Passengers"), credentials.indexOf("## Entry checks"));
        assertThat(cards).doesNotContain("M3-EXTRA-0LD0RUN0");
        assertThat(cards.lines().filter(line -> line.startsWith("| Theo Demo |"))).hasSize(1);
        String tag = credentials.substring(credentials.indexOf("M3-EXTRA-") + "M3-EXTRA-".length()).substring(0, 8);
        assertThat(cards.lines().filter(line -> line.contains("| M3-")).allMatch(line -> line.contains("-" + tag + " |"))).isTrue();
    }

    @Test
    void scenarioFileListsEachPassengerAndSessionOnce() throws Exception {
        prepare();
        var key = directory.resolve("disposable.key");
        Files.writeString(key, Base64.getEncoder().encodeToString(new byte[32]));
        String file = new TransactionTemplate(manager).execute(status -> jdbc.execute((ConnectionCallback<String>) db -> M3FixtureLoader.load(db, key.toString())));
        assertThat(file).startsWith("# Dining scenarios").contains("## Staff", "## Passengers", "## Entry checks", "## Menu checks")
                .doesNotContain("## Cards", "## Sessions");
        // One Passengers row for each passenger. A scanned passenger's row points to the session instead of repeating the card.
        for (String name : jdbc.queryForList("SELECT given_name || ' ' || surname FROM passenger_passenger", String.class)) {
            assertThat(file.lines().filter(line -> line.startsWith("| " + name + " |"))).hasSize(1);
        }
        assertThat(file.lines().filter(line -> line.startsWith("| Iris Sample |")).findFirst().orElseThrow()).containsPattern("\\| [0-9]{6} \\| Session B \\|$");
        assertThat(file.lines().filter(line -> line.startsWith("| Vic Demo |")).findFirst().orElseThrow()).endsWith("| Session H, D |");
        // Each session has one section, and its restaurant name and ID appear one time.
        for (var row : jdbc.queryForList("SELECT s.id,r.name FROM dining_session s JOIN restaurant r ON r.id=s.restaurant_id WHERE r.name LIKE 'Fictional M3 %'")) {
            assertThat(file.split(row.get("id").toString(), -1)).hasSize(2);
            assertThat(file.split(java.util.regex.Pattern.quote(row.get("name").toString()), -1)).hasSize(2);
        }
        // The F section holds the unknown-input check. Every listed scan has a card.
        String f = file.substring(file.indexOf("### F "), file.indexOf("### G "));
        assertThat(f).contains("| Any other text |", "| Sasha · CC-", "| Yves · CC-");
        assertThat(file).doesNotContain("null");
        // Passenger IDs are not listed.
        assertThat(file).doesNotContain(jdbc.queryForObject("SELECT id FROM passenger_passenger WHERE given_name='Iris'", UUID.class).toString());
    }

    @Test
    void loaderFailureRollsBackAllNewRecordsAndMidnightGuardIsExplicit() throws Exception {
        prepare();
        var key = directory.resolve("missing.key");
        int before = jdbc.queryForObject("SELECT count(*) FROM passenger_passenger", Integer.class);
        assertThatThrownBy(() -> new TransactionTemplate(manager).execute(status -> jdbc.execute((ConnectionCallback<String>) db -> M3FixtureLoader.load(db, key.toString()))))
                .hasMessageContaining("Cannot load");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_passenger", Integer.class)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM restaurant WHERE name LIKE 'Fictional M3 %'", Integer.class)).isZero();
        for (String time : List.of("2026-11-14T01:49", "2026-11-14T20:15", "2026-11-14T23:59")) {
            assertThatThrownBy(() -> M3FixtureLoader.validateTimes(LocalDateTime.parse(time))).hasMessageContaining("cross midnight");
        }
        M3FixtureLoader.validateTimes(LocalDateTime.parse("2026-11-14T01:50"));
        M3FixtureLoader.validateTimes(LocalDateTime.parse("2026-11-14T20:14"));
    }

    private void prepare() {
        jdbc.update("INSERT INTO restaurant(name) VALUES ('Fictional Coral Dining'),('Fictional Harbor Grill')");
        session(-110, 2, "RESERVATION_ONLY");
        jdbc.update("INSERT INTO passenger_credential(passenger_id,booking_group_id,pin_hash,pin_lookup,state) SELECT primary_passenger_id,id,'disposable-hash',repeat('0',64),'ACTIVE' FROM passenger_booking_group WHERE id=?", group);
    }

    private UUID find(String name) {
        return jdbc.queryForObject("SELECT s.id FROM dining_session s JOIN restaurant r ON r.id=s.restaurant_id WHERE r.name LIKE ?", UUID.class, "Fictional M3 " + name + " %");
    }

    private void assertResult(String session, String name, String expected) {
        assertThat(scan(find(session), name).path("result").asString()).as(session + ": " + name).isEqualTo(expected);
    }
}
