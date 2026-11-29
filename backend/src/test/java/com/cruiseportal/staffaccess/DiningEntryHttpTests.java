package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.SessionActivity;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class DiningEntryHttpTests extends StaffManagementTestSupport {
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @DynamicPropertySource
    static void cardKey(DynamicPropertyRegistry properties) throws Exception {
        var path = Files.createTempFile("disposable-card-key-", ".key");
        Files.writeString(path, Base64.getEncoder().encodeToString(new byte[32]));
        path.toFile().deleteOnExit();
        properties.add("passenger.pin-lookup-key-file", path::toString);
    }

    @Test
    void allEntryRoutesRequireAttendanceAtTheActualRestaurantAndRenewSessions() {
        String admin = venueAdmin();
        String staff = permanent(false);
        String cookie = login(staff, PASSWORD);
        UUID restaurant = UUID.fromString(restaurant());
        UUID session = session(restaurant);
        var entryRoutes = new java.util.ArrayList<String[]>();
        mappings.getHandlerMethods().forEach((info, method) -> {
            for (String pattern : info.getPatternValues()) {
                if (pattern.startsWith("/api/v1/staff/") && pattern.contains("/entry")) {
                    var activity = method.getMethodAnnotation(SessionActivity.class);
                    assertThat(activity).isNotNull();
                    assertThat(activity.value()).isEqualTo(SessionActivity.Kind.RENEWS);
                    String rel = pattern.substring("/api/v1/staff".length());
                    for (var httpMethod : info.getMethodsCondition().getMethods()) {
                        entryRoutes.add(new String[] {httpMethod.name(), rel});
                    }
                }
            }
        });
        assertThat(entryRoutes).hasSize(4);
        for (String permission : List.of("dining.sessions.manage", "dining.menus.manage", "dining.reservations.access")) {
            long revision = jdbc.queryForObject("SELECT assignment_revision FROM staff_account WHERE staff_id=?", Long.class, staff);
            assertThat(assign(admin, staff, restaurant.toString(), role(admin, permission).path("id").asString(), revision).status()).isEqualTo(200);
            for (var route : entryRoutes) {
                String path = route[1].replace("{sessionId}", session.toString());
                var response = route[0].equals("GET") ? read(path, cookie) : write("POST", path, cookie, Map.of("mutationId", UUID.randomUUID()));
                assertThat(response.status()).as(route[1]).isEqualTo(403);
                assertThat(response.body().path("code").asString()).isEqualTo("ACCESS_DENIED");
            }
            assertThat(read("/dining/restaurants", cookie).body().path("items").get(0).path("attendanceScan").asBoolean()).isFalse();
        }
        UUID elsewhere = UUID.fromString(restaurant());
        long revision = jdbc.queryForObject("SELECT assignment_revision FROM staff_account WHERE staff_id=?", Long.class, staff);
        var attendance = role(admin, "dining.attendance.scan").path("id").asString();
        assertThat(assign(admin, staff, elsewhere.toString(), attendance, revision).status()).isEqualTo(200);
        assertThat(read(path(session), cookie).status()).isEqualTo(403);
        revision = jdbc.queryForObject("SELECT assignment_revision FROM staff_account WHERE staff_id=?", Long.class, staff);
        assertThat(assign(admin, staff, restaurant.toString(), attendance, revision).status()).isEqualTo(200);
        assertThat(read(path(session), cookie).status()).isEqualTo(200);
    }

    @Test
    void realCardScanCsrfAdmitAndResponsesNeverExposeCredential(CapturedOutput output) throws Exception {
        String admin = venueAdmin();
        String staff = permanent(false);
        String cookie = login(staff, PASSWORD);
        UUID restaurant = UUID.fromString(restaurant());
        UUID session = session(restaurant);
        assertThat(assign(admin, staff, restaurant.toString(), role(admin, "dining.attendance.scan").path("id").asString(), 0).status()).isEqualTo(200);
        UUID person = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        UUID group = jdbc.queryForObject("INSERT INTO passenger_booking_group(voyage_id,booking_reference,primary_passenger_id) SELECT voyage_id,?,? FROM dining_session WHERE id=? RETURNING id", UUID.class, "CARD-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), person, session);
        jdbc.update("INSERT INTO passenger_passenger(id,booking_group_id,given_name,surname,birth_date,participation_active,onboard) VALUES (?,?,'Iris','Sample','1990-01-01',true,true)", person, group);
        // A fresh fictional card value for each run. The repository holds no card-like literal.
        String credential = "CC-" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase(java.util.Locale.ROOT);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(new byte[32], "HmacSHA256"));
        jdbc.update("INSERT INTO passenger_cruise_card(passenger_id,credential_hash) VALUES (?,?)", person, mac.doFinal(("cruise-card:" + credential).getBytes(StandardCharsets.US_ASCII)));
        var noCsrf = request("POST", path(session) + "/scan", cookie, null, Map.of("credential", credential));
        assertThat(noCsrf.status()).isEqualTo(403);
        var offered = write("POST", path(session) + "/scan", cookie, Map.of("credential", credential));
        assertThat(offered.status()).isEqualTo(200);
        assertThat(offered.body().path("result").asString()).isEqualTo("CAN_ADMIT_WALK_IN");
        var admitted = write("POST", path(session) + "/admit", cookie, Map.of("scanId", offered.body().path("scanId").asString()));
        assertThat(admitted.status()).isEqualTo(200);
        assertThat(admitted.body().path("result").asString()).isEqualTo("ADMITTED");
        assertThat(mapper.writeValueAsString(List.of(offered.body(), admitted.body(), read(path(session), cookie).body()))).doesNotContain(credential, "credential_hash");
        assertThat(output.getAll()).doesNotContain(credential);
        assertThat(jdbc.queryForObject("SELECT jsonb_agg(to_jsonb(a))::text FROM audit_event a", String.class)).doesNotContain(credential);
        for (Object malformed : List.of("", "line\nfeed", "x".repeat(129), 123, List.of("bad"))) {
            var rejected = write("POST", path(session) + "/scan", cookie, Map.of("credential", malformed));
            assertThat(rejected.status()).isEqualTo(200);
            assertThat(rejected.body().path("result").asString()).isEqualTo("CARD_NOT_RECOGNISED");
        }
    }

    private String path(UUID session) { return "/dining/sessions/" + session + "/entry"; }

    private UUID session(UUID restaurant) {
        jdbc.update("INSERT INTO voyage_ship(name) VALUES ('Entry HTTP ship') ON CONFLICT(singleton) DO NOTHING");
        UUID voyage = jdbc.queryForObject("""
                INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone)
                SELECT id,'Entry HTTP voyage',current_date-1,current_date+2,'PLANNED','UTC' FROM voyage_ship RETURNING id
                """, UUID.class);
        var now = jdbc.queryForObject("SELECT clock_timestamp() AT TIME ZONE 'UTC'", LocalDateTime.class);
        // Scan before start. This stays inside one date even when the runner is near midnight UTC.
        int offset = 12 - now.getHour();
        String zone = "Etc/GMT" + (offset == 0 ? "" : offset > 0 ? "-" + offset : "+" + -offset);
        var start = now.plusHours(offset).minusMinutes(5);
        return jdbc.queryForObject("""
                INSERT INTO dining_session(restaurant_id,voyage_id,session_date,meal_period,local_start,local_end,timezone,seats,admission_type)
                VALUES (?,?,?,'DINNER',?,?,?,?, 'WALK_IN_ONLY') RETURNING id
                """, UUID.class, restaurant, voyage, start.toLocalDate(), start.toLocalTime(), start.plusMinutes(105).toLocalTime(), zone, 4);
    }
}
