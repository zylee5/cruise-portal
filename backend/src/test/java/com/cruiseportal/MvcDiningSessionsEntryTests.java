package com.cruiseportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.cruiseportal.staffaccess.StaffFixtureSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end HTTP verification for ARC-13 and ARC-14 dining restaurant, session, batch, and entry routes over
 * real Tomcat, Spring Security filter chains, DeferredResponse, and PostgreSQL.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
// Close this single-use context after the class so its connection pool does not exhaust the test database.
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class MvcDiningSessionsEntryTests {
    private static final String STAFF_PASSWORD = "Disposable-Dining-Mvc-Pass-91";
    private static final String PASSENGER_PIN = "852963";
    private static final byte[] PIN_KEY = new byte[32];

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private Argon2PasswordEncoder encoder;

    @MockitoSpyBean
    private PlatformTransactionManager transactionManager;

    private final HttpClient http = HttpClient.newHttpClient();
    private boolean createdShip;
    private UUID shipId;
    private UUID voyageId;
    private LocalDate futureDay;
    private UUID bookingGroupId;
    private UUID passengerOneId;
    private UUID passengerTwoId;
    private String passengerOneCard;
    private String passengerTwoCard;
    private String bookingReference;
    private UUID restaurantId;
    private UUID entrySessionId;
    private UUID entryReservationId;
    private UUID entryAttendeeTwoId;
    private UUID roleId;
    private String adminStaffId;
    private String diningStaffId;
    private String ordinaryStaffId;
    private String temporaryStaffId;

    @DynamicPropertySource
    static void disposableKey(DynamicPropertyRegistry properties) throws Exception {
        var file = Files.createTempFile("disposable-arc13-14-", ".key");
        Files.writeString(file, Base64.getEncoder().encodeToString(PIN_KEY));
        file.toFile().deleteOnExit();
        properties.add("passenger.pin-lookup-key-file", file::toString);
    }

    @BeforeAll
    void setupFixtures() throws Exception {
        bookingReference = "ARC13-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String pinHash = encoder.encode(PASSENGER_PIN);
        passengerOneCard = "CC-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
        passengerTwoCard = "CC-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
        byte[] cardOneHash = hmacBytes("cruise-card:" + passengerOneCard);
        byte[] cardTwoHash = hmacBytes("cruise-card:" + passengerTwoCard);

        var nowUtc = jdbc.queryForObject("SELECT clock_timestamp() AT TIME ZONE 'UTC'", LocalDateTime.class);
        int offset = 12 - nowUtc.getHour();
        String zone = "Etc/GMT" + (offset == 0 ? "" : offset > 0 ? "-" + offset : "+" + -offset);
        var entryStart = nowUtc.plusHours(offset).minusMinutes(20);
        futureDay = entryStart.toLocalDate().plusDays(2);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
            var inserted = jdbc.queryForList(
                    "INSERT INTO voyage_ship(name) VALUES ('ARC13 Ship') ON CONFLICT(singleton) DO NOTHING RETURNING id",
                    UUID.class);
            createdShip = !inserted.isEmpty();
            shipId = jdbc.queryForObject("SELECT id FROM voyage_ship", UUID.class);
            voyageId = jdbc.queryForObject("""
                    INSERT INTO voyage_voyage(ship_id, name, start_date, end_date, status, ship_timezone)
                    VALUES (?, ?, ?, ?, 'ACTIVE', ?) RETURNING id
                    """, UUID.class, shipId, "ARC13 Voyage " + UUID.randomUUID(),
                    entryStart.toLocalDate().minusDays(1), futureDay.plusDays(4), zone);
            bookingGroupId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            passengerOneId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            passengerTwoId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            jdbc.update("""
                    INSERT INTO passenger_booking_group(id, voyage_id, booking_reference, primary_passenger_id)
                    VALUES (?, ?, ?, ?)
                    """, bookingGroupId, voyageId, bookingReference, passengerOneId);
            jdbc.update("""
                    INSERT INTO passenger_passenger(id, booking_group_id, given_name, surname, birth_date,
                        participation_active, onboard)
                    VALUES (?, ?, 'Iris', 'Guest', DATE '1990-01-01', true, true)
                    """, passengerOneId, bookingGroupId);
            jdbc.update("""
                    INSERT INTO passenger_passenger(id, booking_group_id, given_name, surname, birth_date,
                        participation_active, onboard)
                    VALUES (?, ?, 'Joel', 'Guest', DATE '1992-01-01', true, true)
                    """, passengerTwoId, bookingGroupId);
            jdbc.update("""
                    INSERT INTO passenger_credential(passenger_id, booking_group_id, pin_hash, pin_lookup, state)
                    VALUES (?, ?, ?, ?, 'ACTIVE')
                    """, passengerOneId, bookingGroupId, pinHash, hmacHex("passenger-pin:" + bookingGroupId + ":" + PASSENGER_PIN));
            jdbc.update("INSERT INTO passenger_cruise_card(passenger_id, credential_hash) VALUES (?, ?)",
                    passengerOneId, cardOneHash);
            jdbc.update("INSERT INTO passenger_cruise_card(passenger_id, credential_hash) VALUES (?, ?)",
                    passengerTwoId, cardTwoHash);

            restaurantId = jdbc.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id",
                    UUID.class, "ARC13 Bistro " + UUID.randomUUID());
            entrySessionId = jdbc.queryForObject("""
                    INSERT INTO dining_session(restaurant_id, voyage_id, session_date, meal_period, local_start, local_end,
                        timezone, seats, admission_type)
                    VALUES (?, ?, ?, 'DINNER', ?, ?, ?, 20, 'RESERVATION_AND_WALK_IN') RETURNING id
                    """, UUID.class, restaurantId, voyageId, entryStart.toLocalDate(), entryStart.toLocalTime(),
                    entryStart.plusMinutes(105).toLocalTime(), zone);
            entryReservationId = jdbc.queryForObject("""
                    INSERT INTO dining_reservation(session_id, created_by, manager_id) VALUES (?, ?, ?) RETURNING id
                    """, UUID.class, entrySessionId, passengerOneId, passengerOneId);
            jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id, session_id, passenger_id) VALUES (?, ?, ?)",
                    entryReservationId, entrySessionId, passengerOneId);
            entryAttendeeTwoId = jdbc.queryForObject("""
                    INSERT INTO dining_reservation_attendee(reservation_id, session_id, passenger_id) VALUES (?, ?, ?) RETURNING id
                    """, UUID.class, entryReservationId, entrySessionId, passengerTwoId);
        });

        adminStaffId = createStaff(true, false);
        diningStaffId = createStaff(false, false);
        ordinaryStaffId = createStaff(false, false);
        temporaryStaffId = createStaff(false, true);

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            UUID diningAccountId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id = ?",
                    UUID.class, diningStaffId);
            roleId = jdbc.queryForObject("INSERT INTO staff_role(venue_type, name) VALUES ('RESTAURANT', ?) RETURNING id",
                    UUID.class, "ARC13 Role " + UUID.randomUUID());
            jdbc.update("INSERT INTO staff_role_permission(role_id, venue_type, permission) VALUES (?, 'RESTAURANT', 'dining.sessions.manage')", roleId);
            jdbc.update("INSERT INTO staff_role_permission(role_id, venue_type, permission) VALUES (?, 'RESTAURANT', 'dining.attendance.scan')", roleId);
            jdbc.update("INSERT INTO staff_venue_assignment(staff_account_id, restaurant_id, role_id) VALUES (?, ?, ?)",
                    diningAccountId, restaurantId, roleId);
        });
    }

    @AfterAll
    void cleanUpFixtures() {
        reset(transactionManager);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            jdbc.update("DELETE FROM dining_entry_scan WHERE session_id = ?", entrySessionId);
            jdbc.update("DELETE FROM dining_entry WHERE session_id = ?", entrySessionId);
            jdbc.update("DELETE FROM dining_reservation_history WHERE reservation_id = ?", entryReservationId);
            jdbc.update("DELETE FROM dining_reservation_attendee WHERE session_id = ?", entrySessionId);
            jdbc.update("DELETE FROM dining_reservation WHERE session_id = ?", entrySessionId);
            jdbc.update("DELETE FROM dining_session_version WHERE session_id IN (SELECT id FROM dining_session WHERE voyage_id = ?)", voyageId);
            jdbc.update("DELETE FROM dining_session WHERE voyage_id = ?", voyageId);
            jdbc.update("DELETE FROM dining_mutation_receipt WHERE restaurant_id = ? OR restaurant_id IS NULL", restaurantId);
            jdbc.update("DELETE FROM staff_venue_assignment WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM staff_role_permission WHERE role_id = ?", roleId);
            jdbc.update("DELETE FROM staff_role WHERE id = ?", roleId);
            jdbc.update("DELETE FROM dining_restaurant_version WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM restaurant WHERE id = ?", restaurantId);
            jdbc.update("DELETE FROM passenger_cruise_card WHERE passenger_id IN (?, ?)", passengerOneId, passengerTwoId);
            jdbc.update("DELETE FROM passenger_session");
            jdbc.update("DELETE FROM passenger_login_failure WHERE guard_id IN "
                    + "(SELECT id FROM passenger_login_guard WHERE login_key = ?)", bookingReference);
            jdbc.update("DELETE FROM passenger_login_guard WHERE login_key = ?", bookingReference);
            jdbc.update("DELETE FROM passenger_credential WHERE passenger_id = ?", passengerOneId);
            jdbc.update("DELETE FROM passenger_passenger WHERE id IN (?, ?)", passengerOneId, passengerTwoId);
            jdbc.update("DELETE FROM passenger_booking_group WHERE id = ?", bookingGroupId);
            jdbc.update("DELETE FROM voyage_voyage WHERE id = ?", voyageId);
            if (createdShip) {
                jdbc.update("DELETE FROM voyage_ship WHERE id = ?", shipId);
            }
        });
    }

    @Test
    void diningSessionsAndEntryMvcRoutesPreserveSecurityRenewalBatchSavepointsAndCommitFailure(CapturedOutput output)
            throws Exception {
        String adminCookie = loginStaff(adminStaffId);
        String adminCsrf = staffCsrf(adminCookie);
        String diningCookie = loginStaff(diningStaffId);
        String diningCsrf = staffCsrf(diningCookie);
        String ordinaryCookie = loginStaff(ordinaryStaffId);
        String ordinaryCsrf = staffCsrf(ordinaryCookie);
        String tempCookie = loginStaff(temporaryStaffId);
        String passengerCookie = loginPassenger(bookingReference, PASSENGER_PIN);
        long passengerBefore = passengerLastAction(passengerCookie);

        // Security baseline across ARC-13 & ARC-14 routes: anonymous, non-HTTPS, cross-portal, temporary.
        for (String path : List.of(
                "/api/v1/staff/dining/restaurants",
                "/api/v1/staff/dining/voyages",
                "/api/v1/staff/dining/restaurants/" + restaurantId + "/sessions?voyageId=" + voyageId,
                "/api/v1/staff/dining/sessions/" + entrySessionId + "/entry")) {
            assertError(send("GET", path, null, null, null, true), 401, "AUTHENTICATION_REQUIRED");
            assertError(send("GET", path, null, null, null, false), 403, "ACCESS_DENIED");
            assertError(send("GET", path, "PASSENGER_SESSION=" + passengerCookie, null, null, true),
                    401, "AUTHENTICATION_REQUIRED");
            long tempOlder = databaseTime() - 60_000;
            setStaffLastAction(tempCookie, tempOlder);
            assertError(send("GET", path, "STAFF_SESSION=" + tempCookie, null, null, true),
                    403, "PASSWORD_CHANGE_REQUIRED");
            assertThat(staffLastAction(tempCookie)).isGreaterThan(tempOlder);
        }
        assertThat(passengerLastAction(passengerCookie)).isEqualTo(passengerBefore);

        // Unauthorized permanent staff gets 403 ACCESS_DENIED and renews.
        long ordOlder = databaseTime() - 60_000;
        setStaffLastAction(ordinaryCookie, ordOlder);
        assertError(send("GET", "/api/v1/staff/dining/voyages", "STAFF_SESSION=" + ordinaryCookie, null, null, true),
                403, "ACCESS_DENIED");
        assertThat(staffLastAction(ordinaryCookie)).isGreaterThan(ordOlder);

        // Denied write records DENIED audit outside savepoint and still renews session.
        setStaffLastAction(ordinaryCookie, ordOlder);
        assertError(send("POST", "/api/v1/staff/dining/restaurants", "STAFF_SESSION=" + ordinaryCookie, ordinaryCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "name", "Denied", "priceType", "COMPLIMENTARY",
                        "defaultAdmissionType", "RESERVATION_ONLY", "defaultSeats", 50), true),
                403, "ACCESS_DENIED");
        assertThat(staffLastAction(ordinaryCookie)).isGreaterThan(ordOlder);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_event WHERE actor_staff_id = ? AND action = 'DINING_RESTAURANT_CREATE'
                    AND outcome = 'DENIED'
                """, Integer.class, ordinaryStaffId)).isEqualTo(1);

        // Routing edge cases: wrong method, malformed UUID, unknown path, trailing slash, encoded slash -> 400, no renewal.
        long beforeEdge = databaseTime() - 60_000;
        setStaffLastAction(diningCookie, beforeEdge);
        assertError(send("DELETE", "/api/v1/staff/dining/restaurants/" + restaurantId, "STAFF_SESSION=" + diningCookie,
                diningCsrf, null, true), 400, "INVALID_REQUEST");
        assertError(send("GET", "/api/v1/staff/dining/restaurants/", "STAFF_SESSION=" + diningCookie,
                null, null, true), 400, "INVALID_REQUEST");
        assertThat(send("GET", "/api/v1/staff/dining/sessions/bad%2Fslash/entry", "STAFF_SESSION=" + diningCookie,
                null, null, true).statusCode()).isEqualTo(400);
        // Wrong-method, trailing-slash, and encoded-slash requests match no HandlerMethod and do not renew.
        assertThat(staffLastAction(diningCookie)).isEqualTo(beforeEdge);
        // A malformed path UUID matches a handler and renews, as in ARC-11 (MvcStaffAdminTests).
        assertError(send("GET", "/api/v1/staff/dining/sessions/not-a-uuid/entry", "STAFF_SESSION=" + diningCookie,
                null, null, true), 400, "INVALID_REQUEST");
        setStaffLastAction(diningCookie, beforeEdge);

        // CSRF required before every mutation without renewing.
        assertError(send("POST", "/api/v1/staff/dining/restaurants", "STAFF_SESSION=" + adminCookie,
                null, Map.of(), true), 403, "CSRF_INVALID");
        assertError(send("POST", "/api/v1/staff/dining/sessions/" + entrySessionId + "/entry/scan",
                "STAFF_SESSION=" + diningCookie, "bad-csrf", Map.of("credential", "CC-000"), true),
                403, "CSRF_INVALID");
        assertThat(staffLastAction(diningCookie)).isEqualTo(beforeEdge);

        // Body limits: > 8 KiB rejected on normal MVC dining writes; > 64 KiB rejected on batch.
        assertError(send("POST", "/api/v1/staff/dining/restaurants", "STAFF_SESSION=" + adminCookie, adminCsrf,
                Map.of("name", "x".repeat(8200)), true), 413, "REQUEST_TOO_LARGE");
        assertError(send("POST", "/api/v1/staff/dining/restaurants/" + restaurantId + "/sessions/batch",
                "STAFF_SESSION=" + diningCookie, diningCsrf, Map.of("padding", "x".repeat(66000)), true),
                413, "REQUEST_TOO_LARGE");

        // ARC-13 full workflow: create/replay/change restaurant, list voyages & sessions, create/change/batch/delete session.
        String restaurantName = "ARC13 Created " + UUID.randomUUID();
        var createRestaurant = Map.of("mutationId", UUID.randomUUID().toString(), "name", restaurantName,
                "priceType", "COMPLIMENTARY", "defaultAdmissionType", "RESERVATION_ONLY", "defaultSeats", 90);
        var createdRestaurant = send("POST", "/api/v1/staff/dining/restaurants", "STAFF_SESSION=" + adminCookie,
                adminCsrf, createRestaurant, true);
        assertThat(createdRestaurant.statusCode()).isEqualTo(201);
        var replayedRestaurant = send("POST", "/api/v1/staff/dining/restaurants", "STAFF_SESSION=" + adminCookie,
                adminCsrf, createRestaurant, true);
        assertThat(replayedRestaurant.statusCode()).isEqualTo(201);
        assertThat(replayedRestaurant.body()).isEqualTo(createdRestaurant.body());
        String createdRestaurantId = mapper.readTree(createdRestaurant.body()).path("id").asString();
        var updatedRestaurant = send("PUT", "/api/v1/staff/dining/restaurants/" + createdRestaurantId,
                "STAFF_SESSION=" + adminCookie, adminCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", 0, "name", restaurantName,
                        "priceType", "COMPLIMENTARY", "defaultAdmissionType", "WALK_IN_ONLY", "defaultSeats", 120), true);
        assertThat(updatedRestaurant.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(updatedRestaurant.body()).path("revision").asLong()).isEqualTo(1);

        assertThat(send("GET", "/api/v1/staff/dining/restaurants", "STAFF_SESSION=" + diningCookie, null, null, true)
                .statusCode()).isEqualTo(200);
        assertThat(send("GET", "/api/v1/staff/dining/voyages", "STAFF_SESSION=" + diningCookie, null, null, true)
                .statusCode()).isEqualTo(200);

        String sessionsPath = "/api/v1/staff/dining/restaurants/" + restaurantId + "/sessions";
        var createSessionBody = new LinkedHashMap<String, Object>(Map.of(
                "mutationId", UUID.randomUUID().toString(), "voyageId", voyageId.toString(),
                "sessionDate", futureDay.toString(), "mealPeriod", "LUNCH",
                "localStart", "12:00", "localEnd", "13:00", "seats", 100, "admissionType", "RESERVATION_ONLY"));
        var createdSession = send("POST", sessionsPath, "STAFF_SESSION=" + diningCookie, diningCsrf, createSessionBody, true);
        assertThat(createdSession.statusCode()).isEqualTo(201);
        String createdSessionId = mapper.readTree(createdSession.body()).path("id").asString();
        assertThat(send("POST", sessionsPath, "STAFF_SESSION=" + diningCookie, diningCsrf, createSessionBody, true).body())
                .isEqualTo(createdSession.body());
        assertThat(send("GET", sessionsPath + "?voyageId=" + voyageId, "STAFF_SESSION=" + diningCookie, null, null, true)
                .statusCode()).isEqualTo(200);

        // Batch preview & batch create (mixed overlap SKIPPED + valid ADDED -> verifies per-item savepoint isolation).
        var batchItems = List.of(
                Map.of("sessionDate", futureDay.toString(), "mealPeriod", "LUNCH", "localStart", "12:30",
                        "localEnd", "13:30", "seats", 80, "admissionType", "RESERVATION_ONLY"),
                Map.of("sessionDate", futureDay.toString(), "mealPeriod", "DINNER", "localStart", "18:00",
                        "localEnd", "19:30", "seats", 80, "admissionType", "RESERVATION_ONLY"));
        var preview = send("POST", sessionsPath + "/batch-preview", "STAFF_SESSION=" + diningCookie, diningCsrf,
                Map.of("voyageId", voyageId.toString(), "items", batchItems), true);
        assertThat(preview.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(preview.body()).path("items"))
                .extracting(item -> item.path("outcome").asString()).containsExactly("SKIPPED", "ADD");
        var batchBody = Map.of("mutationId", UUID.randomUUID().toString(), "voyageId", voyageId.toString(),
                "items", batchItems);
        var batchCreated = send("POST", sessionsPath + "/batch", "STAFF_SESSION=" + diningCookie, diningCsrf, batchBody, true);
        assertThat(batchCreated.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(batchCreated.body()).path("items"))
                .extracting(item -> item.path("outcome").asString()).containsExactly("SKIPPED", "ADDED");
        assertThat(send("POST", sessionsPath + "/batch", "STAFF_SESSION=" + diningCookie, diningCsrf, batchBody, true).body())
                .isEqualTo(batchCreated.body());

        // Change & delete session (plus replay after deletion returns 204).
        var changedSession = send("PUT", "/api/v1/staff/dining/sessions/" + createdSessionId,
                "STAFF_SESSION=" + diningCookie, diningCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", 0,
                        "sessionDate", futureDay.toString(), "mealPeriod", "LUNCH",
                        "localStart", "12:00", "localEnd", "13:00", "seats", 110, "admissionType", "RESERVATION_ONLY"), true);
        assertThat(changedSession.statusCode()).isEqualTo(200);
        var deleteBody = Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", 1, "confirmed", true);
        assertThat(send("POST", "/api/v1/staff/dining/sessions/" + createdSessionId + "/delete",
                "STAFF_SESSION=" + diningCookie, diningCsrf, deleteBody, true).statusCode()).isEqualTo(204);
        assertThat(send("POST", "/api/v1/staff/dining/sessions/" + createdSessionId + "/delete",
                "STAFF_SESSION=" + diningCookie, diningCsrf, deleteBody, true).statusCode()).isEqualTo(204);

        // ARC-14 full workflow: page, scan (reserved + malformed), release (with replay), scan released + admit.
        String entryBase = "/api/v1/staff/dining/sessions/" + entrySessionId + "/entry";
        var entryPage = send("GET", entryBase, "STAFF_SESSION=" + diningCookie, null, null, true);
        assertThat(entryPage.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(entryPage.body()).path("counts").path("expected").asInt()).isEqualTo(2);

        var malformedScan = send("POST", entryBase + "/scan", "STAFF_SESSION=" + diningCookie, diningCsrf,
                Map.of("credential", 12345), true);
        assertThat(malformedScan.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(malformedScan.body()).path("result").asString()).isEqualTo("CARD_NOT_RECOGNISED");

        var scanOne = send("POST", entryBase + "/scan", "STAFF_SESSION=" + diningCookie, diningCsrf,
                Map.of("credential", passengerOneCard), true);
        assertThat(scanOne.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(scanOne.body()).path("result").asString()).isEqualTo("ADMITTED");

        var releaseBody = Map.of("mutationId", UUID.randomUUID().toString(), "attendeeId", entryAttendeeTwoId.toString());
        var released = send("POST", entryBase + "/release", "STAFF_SESSION=" + diningCookie, diningCsrf, releaseBody, true);
        assertThat(released.statusCode()).isEqualTo(200);
        assertThat(send("POST", entryBase + "/release", "STAFF_SESSION=" + diningCookie, diningCsrf, releaseBody, true).body())
                .isEqualTo(released.body());

        var scanTwo = send("POST", entryBase + "/scan", "STAFF_SESSION=" + diningCookie, diningCsrf,
                Map.of("credential", passengerTwoCard), true);
        assertThat(scanTwo.statusCode()).isEqualTo(200);
        JsonNode scanTwoJson = mapper.readTree(scanTwo.body());
        assertThat(scanTwoJson.path("result").asString()).isEqualTo("CAN_ADMIT_LATE");
        var admittedTwo = send("POST", entryBase + "/admit", "STAFF_SESSION=" + diningCookie, diningCsrf,
                Map.of("scanId", scanTwoJson.path("scanId").asString()), true);
        assertThat(admittedTwo.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(admittedTwo.body()).path("result").asString()).isEqualTo("ADMITTED");

        // Injected commit failure on ARC-13 write: 503, no success body, rolled-back write & renewal, one sanitized log line.
        String commitFailName = "ARC13 CommitFail " + UUID.randomUUID();
        long beforeCommitFail = databaseTime() - 60_000;
        setStaffLastAction(adminCookie, beforeCommitFail);
        doAnswer(invocation -> {
            TransactionStatus status = invocation.getArgument(0);
            if (!status.isNewTransaction()) {
                return invocation.callRealMethod();
            }
            transactionManager.rollback(status);
            throw new TransactionSystemException("Simulated ARC-13 commit failure");
        }).when(transactionManager).commit(any(TransactionStatus.class));
        try {
            var failed = send("POST", "/api/v1/staff/dining/restaurants", "STAFF_SESSION=" + adminCookie, adminCsrf,
                    Map.of("mutationId", UUID.randomUUID().toString(), "name", commitFailName,
                            "priceType", "COMPLIMENTARY", "defaultAdmissionType", "RESERVATION_ONLY", "defaultSeats", 50), true);
            assertError(failed, 503, "SERVICE_UNAVAILABLE");
            String requestId = failed.headers().firstValue("x-request-id").orElseThrow();
            var logLines = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId)).toList();
            assertThat(logLines).hasSize(1);
            assertThat(logLines.getFirst()).contains("route=/api/v1/staff/dining/restaurants")
                    .doesNotContain(adminCookie).doesNotContain(commitFailName);
        } finally {
            reset(transactionManager);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM restaurant WHERE name = ?", Integer.class, commitFailName))
                .isZero();
        assertThat(staffLastAction(adminCookie)).isEqualTo(beforeCommitFail);

        // Injected commit failure on ARC-14 write: 503, rolled-back renewal, one sanitized log line.
        long beforeEntryFail = databaseTime() - 60_000;
        setStaffLastAction(diningCookie, beforeEntryFail);
        doAnswer(invocation -> {
            TransactionStatus status = invocation.getArgument(0);
            if (!status.isNewTransaction()) {
                return invocation.callRealMethod();
            }
            transactionManager.rollback(status);
            throw new TransactionSystemException("Simulated ARC-14 commit failure");
        }).when(transactionManager).commit(any(TransactionStatus.class));
        try {
            var failedScan = send("POST", entryBase + "/scan", "STAFF_SESSION=" + diningCookie, diningCsrf,
                    Map.of("credential", passengerOneCard), true);
            assertError(failedScan, 503, "SERVICE_UNAVAILABLE");
            String requestId = failedScan.headers().firstValue("x-request-id").orElseThrow();
            var logLines = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId)).toList();
            assertThat(logLines).hasSize(1);
            assertThat(logLines.getFirst()).contains("route=/api/v1/staff/dining/sessions/{sessionId}/entry/scan")
                    .doesNotContain(diningCookie).doesNotContain(passengerOneCard);
        } finally {
            reset(transactionManager);
        }
        assertThat(staffLastAction(diningCookie)).isEqualTo(beforeEntryFail);

        // Clean up the created restaurant from this test run.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            jdbc.update("DELETE FROM dining_restaurant_version WHERE restaurant_id = ?::uuid", createdRestaurantId);
            jdbc.update("DELETE FROM restaurant WHERE id = ?::uuid", createdRestaurantId);
        });

        // Expired and revoked sessions -> 401.
        String expiredCookie = loginStaff(diningStaffId);
        setStaffLastAction(expiredCookie, databaseTime() - 2_000_000);
        assertError(send("GET", entryBase, "STAFF_SESSION=" + expiredCookie, null, null, true),
                401, "AUTHENTICATION_REQUIRED");
        String revokedCookie = loginStaff(diningStaffId);
        jdbc.update("DELETE FROM spring_session WHERE session_id = ?", revokedCookie);
        assertError(send("GET", "/api/v1/staff/dining/restaurants", "STAFF_SESSION=" + revokedCookie, null, null, true),
                401, "AUTHENTICATION_REQUIRED");

        // OpenAPI covers all 14 newly migrated routes.
        var openApi = send("GET", "/api/v1/staff/openapi", null, null, null, true);
        assertThat(openApi.statusCode()).isEqualTo(200);
        JsonNode paths = mapper.readTree(openApi.body()).path("paths");
        for (String route : List.of(
                "/api/v1/staff/dining/restaurants",
                "/api/v1/staff/dining/restaurants/{restaurantId}",
                "/api/v1/staff/dining/voyages",
                "/api/v1/staff/dining/restaurants/{restaurantId}/sessions",
                "/api/v1/staff/dining/restaurants/{restaurantId}/sessions/batch-preview",
                "/api/v1/staff/dining/restaurants/{restaurantId}/sessions/batch",
                "/api/v1/staff/dining/sessions/{sessionId}",
                "/api/v1/staff/dining/sessions/{sessionId}/delete",
                "/api/v1/staff/dining/sessions/{sessionId}/entry",
                "/api/v1/staff/dining/sessions/{sessionId}/entry/scan",
                "/api/v1/staff/dining/sessions/{sessionId}/entry/admit",
                "/api/v1/staff/dining/sessions/{sessionId}/entry/release")) {
            assertThat(paths.has(route)).as("OpenAPI missing %s", route).isTrue();
        }
    }

    private String createStaff(boolean restaurantAdmin, boolean temporary) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            var row = jdbc.queryForMap(
                    "INSERT INTO staff_account(state, activated_at) VALUES (?, ?) RETURNING id, staff_id",
                    temporary ? "PENDING_ACTIVATION" : "ACTIVE",
                    temporary ? null : Timestamp.from(java.time.Instant.now()));
            UUID id = (UUID) row.get("id");
            String staffId = (String) row.get("staff_id");
            jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) db -> {
                StaffFixtureSupport.completeNamed(db, id, staffId, "ARC13 Staff " + staffId, false);
                return null;
            });
            jdbc.update("DELETE FROM staff_credential WHERE staff_account_id = ?", id);
            jdbc.update("INSERT INTO staff_credential(staff_account_id, password_hash, kind, expires_at) VALUES (?, ?, ?, ?)",
                    id, encoder.encode(STAFF_PASSWORD), temporary ? "TEMPORARY" : "PERMANENT",
                    temporary ? Timestamp.from(java.time.Instant.now().plusSeconds(3600)) : null);
            if (restaurantAdmin) {
                jdbc.update("INSERT INTO staff_admin_permission(staff_account_id, permission) VALUES (?, 'dining.restaurants.manage')", id);
            }
            return staffId;
        });
    }

    private String loginStaff(String staffId) throws Exception {
        var csrfRes = send("GET", "/api/v1/staff/auth/csrf", null, null, null, true);
        String anonCookie = cookieValue(csrfRes, "STAFF_SESSION");
        String csrf = mapper.readTree(csrfRes.body()).path("token").asString();
        var login = send("POST", "/api/v1/staff/auth/login", "STAFF_SESSION=" + anonCookie, csrf,
                Map.of("staffId", staffId, "password", STAFF_PASSWORD), true);
        assertThat(login.statusCode()).isEqualTo(200);
        return cookieValue(login, "STAFF_SESSION");
    }

    private String staffCsrf(String cookie) throws Exception {
        var res = send("GET", "/api/v1/staff/auth/csrf", "STAFF_SESSION=" + cookie, null, null, true);
        assertThat(res.statusCode()).isEqualTo(200);
        return mapper.readTree(res.body()).path("token").asString();
    }

    private String loginPassenger(String ref, String pin) throws Exception {
        var csrfRes = send("GET", "/api/v1/passenger/auth/csrf", null, null, null, true);
        String anonCookie = cookieValue(csrfRes, "PASSENGER_SESSION");
        String csrf = mapper.readTree(csrfRes.body()).path("token").asString();
        var login = send("POST", "/api/v1/passenger/auth/login", "PASSENGER_SESSION=" + anonCookie, csrf,
                Map.of("bookingReference", ref, "pin", pin), true);
        assertThat(login.statusCode()).isEqualTo(200);
        return cookieValue(login, "PASSENGER_SESSION");
    }

    private HttpResponse<String> send(String method, String path, String cookie, String csrf, Object body, boolean https)
            throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        if (https) {
            builder.header("X-Forwarded-Proto", "https");
        }
        if (cookie != null) {
            builder.header("Cookie", cookie);
        }
        if (csrf != null) {
            builder.header("X-CSRF-TOKEN", csrf);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("cache-control").orElse("")).isEqualTo("no-store");
        String requestId = response.headers().firstValue("x-request-id").orElseThrow();
        JsonNode json = mapper.readTree(response.body());
        assertThat(json.path("code").asString()).isEqualTo(code);
        assertThat(json.path("requestId").asString()).isEqualTo(requestId);
    }

    private static String cookieValue(HttpResponse<String> response, String name) {
        String header = response.headers().firstValue("set-cookie").orElseThrow();
        return header.substring(name.length() + 1, header.indexOf(';'));
    }

    private static byte[] hmacBytes(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(PIN_KEY, "HmacSHA256"));
            return mac.doFinal(value.getBytes(StandardCharsets.US_ASCII));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String hmacHex(String value) {
        return HexFormat.of().formatHex(hmacBytes(value));
    }

    private long databaseTime() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant().toEpochMilli();
    }

    private long staffLastAction(String cookie) {
        return jdbc.queryForObject("""
                SELECT (convert_from(a.attribute_bytes, 'UTF8')::jsonb->>'long')::bigint
                FROM spring_session s JOIN spring_session_attributes a ON a.session_primary_id = s.primary_id
                WHERE s.session_id = ? AND a.attribute_name = 'lastForegroundActionAt'
                """, Long.class, cookie);
    }

    private void setStaffLastAction(String cookie, long time) {
        jdbc.update("""
                UPDATE spring_session_attributes SET attribute_bytes = convert_to(?, 'UTF8')
                WHERE attribute_name = 'lastForegroundActionAt'
                  AND session_primary_id = (SELECT primary_id FROM spring_session WHERE session_id = ?)
                """, "{\"long\":" + time + "}", cookie);
        jdbc.update("UPDATE spring_session SET last_access_time = ?, expiry_time = ? WHERE session_id = ?",
                time, time + 1_800_000, cookie);
    }

    private long passengerLastAction(String cookie) {
        return jdbc.queryForObject("""
                SELECT (convert_from(a.attribute_bytes, 'UTF8')::jsonb->>'long')::bigint
                FROM passenger_session s JOIN passenger_session_attributes a ON a.session_primary_id = s.primary_id
                WHERE s.session_id = ? AND a.attribute_name = 'lastForegroundActionAt'
                """, Long.class, cookie);
    }
}
