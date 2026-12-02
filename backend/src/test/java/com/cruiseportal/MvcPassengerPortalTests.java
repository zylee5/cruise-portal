package com.cruiseportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

import com.cruiseportal.dining.menu.file.MenuStorage;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
 * End-to-end HTTP verification for ARC-06 to ARC-08 over the real Tomcat servlet container,
 * Spring Security filter chains, DeferredResponse, and PostgreSQL for all migrated passenger routes.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class MvcPassengerPortalTests {
    private static final String STAFF_PASSWORD = "Disposable-PassengerMvc-Password-91";
    private static final String ADA_PIN = "112233";
    private static final String BEN_PIN = "445566";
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

    @MockitoSpyBean
    private MenuStorage menuStorage;

    private final HttpClient http = HttpClient.newHttpClient();
    private boolean createdShip;
    private UUID shipId;
    private UUID voyageId;
    private UUID bookingGroupId;
    private UUID adaId;
    private UUID benId;
    private String bookingReference;
    private UUID restaurantId;
    private UUID sessionId;
    private UUID lastSeatSessionId;
    private UUID menuId;
    private UUID menuFileId;
    private UUID menuObjectKey;
    private UUID staffAccountId;
    private String staffId;

    @DynamicPropertySource
    static void disposableKey(DynamicPropertyRegistry properties) throws Exception {
        var file = Files.createTempFile("disposable-arc06-08-", ".key");
        Files.writeString(file, Base64.getEncoder().encodeToString(PIN_KEY));
        file.toFile().deleteOnExit();
        properties.add("passenger.pin-lookup-key-file", file::toString);
    }

    @BeforeAll
    void setupFixtures() throws Exception {
        bookingReference = "PMVC-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String adaHash = encoder.encode(ADA_PIN);
        String benHash = encoder.encode(BEN_PIN);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kuala_Lumpur"));
        LocalDate tomorrow = today.plusDays(1);
        var startsAt = tomorrow.atTime(18, 0).atZone(ZoneId.of("Asia/Kuala_Lumpur")).toInstant();
        var endsAt = tomorrow.atTime(20, 0).atZone(ZoneId.of("Asia/Kuala_Lumpur")).toInstant();
        var laterStarts = tomorrow.atTime(20, 30).atZone(ZoneId.of("Asia/Kuala_Lumpur")).toInstant();
        var laterEnds = tomorrow.atTime(22, 0).atZone(ZoneId.of("Asia/Kuala_Lumpur")).toInstant();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
            jdbc.execute("SET LOCAL session_replication_role = replica");
            var inserted = jdbc.queryForList(
                    "INSERT INTO voyage_ship(name) VALUES ('MVC Passenger Ship') ON CONFLICT(singleton) DO NOTHING RETURNING id",
                    UUID.class);
            createdShip = !inserted.isEmpty();
            shipId = jdbc.queryForObject("SELECT id FROM voyage_ship", UUID.class);
            voyageId = jdbc.queryForObject("""
                    INSERT INTO voyage_voyage(ship_id, name, start_date, end_date, status, ship_timezone)
                    VALUES (?, ?, ?, ?, 'ACTIVE', 'Asia/Kuala_Lumpur') RETURNING id
                    """, UUID.class, shipId, "MVC Passenger Voyage " + UUID.randomUUID(), today.minusDays(1), today.plusDays(4));
            bookingGroupId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            adaId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            benId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            jdbc.update("""
                    INSERT INTO passenger_booking_group(id, voyage_id, booking_reference, primary_passenger_id)
                    VALUES (?, ?, ?, ?)
                    """, bookingGroupId, voyageId, bookingReference, adaId);
            jdbc.update("""
                    INSERT INTO passenger_passenger(id, booking_group_id, given_name, surname, birth_date,
                        participation_active, onboard)
                    VALUES (?, ?, 'Ada', 'MvcGuest', DATE '1990-01-01', true, true),
                           (?, ?, 'Ben', 'MvcGuest', DATE '1991-01-01', true, true)
                    """, adaId, bookingGroupId, benId, bookingGroupId);
            jdbc.update("""
                    INSERT INTO passenger_credential(passenger_id, booking_group_id, pin_hash, pin_lookup, state)
                    VALUES (?, ?, ?, ?, 'ACTIVE'), (?, ?, ?, ?, 'ACTIVE')
                    """, adaId, bookingGroupId, adaHash, pinLookup(bookingGroupId, ADA_PIN),
                    benId, bookingGroupId, benHash, pinLookup(bookingGroupId, BEN_PIN));

            var staffRow = jdbc.queryForMap(
                    "INSERT INTO staff_account(state, activated_at) VALUES ('ACTIVE', clock_timestamp()) RETURNING id, staff_id");
            staffAccountId = (UUID) staffRow.get("id");
            staffId = (String) staffRow.get("staff_id");
            jdbc.update("""
                    INSERT INTO staff_credential(staff_account_id, password_hash, kind)
                    VALUES (?, ?, 'PERMANENT')
                    """, staffAccountId, encoder.encode(STAFF_PASSWORD));

            restaurantId = jdbc.queryForObject(
                    "INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "MVC Bistro " + UUID.randomUUID());
            sessionId = jdbc.queryForObject("""
                    INSERT INTO dining_session(restaurant_id, voyage_id, session_date, meal_period, local_start, local_end,
                        timezone, starts_at, ends_at, seats, admission_type)
                    VALUES (?, ?, ?, 'DINNER', '18:00', '20:00', 'Asia/Kuala_Lumpur', ?, ?, 20, 'RESERVATION_ONLY')
                    RETURNING id
                    """, UUID.class, restaurantId, voyageId, tomorrow,
                    Timestamp.from(startsAt), Timestamp.from(endsAt));
            lastSeatSessionId = jdbc.queryForObject("""
                    INSERT INTO dining_session(restaurant_id, voyage_id, session_date, meal_period, local_start, local_end,
                        timezone, starts_at, ends_at, seats, admission_type)
                    VALUES (?, ?, ?, 'LUNCH', '20:30', '22:00', 'Asia/Kuala_Lumpur', ?, ?, 1, 'RESERVATION_ONLY')
                    RETURNING id
                    """, UUID.class, restaurantId, voyageId, tomorrow,
                    Timestamp.from(laterStarts), Timestamp.from(laterEnds));

            // Published file menu for the dinner session so both /menu and /menu-files/{fileId} return real data.
            menuId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            menuFileId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            menuObjectKey = UUID.randomUUID();
            String content = "{\"fileId\":\"" + menuFileId + "\"}";
            jdbc.update("""
                    INSERT INTO dining_menu(id, restaurant_id, name, meal_period, format, content, revision, updated_by)
                    VALUES (?, ?, 'Evening File Menu', 'DINNER', 'FILE', ?::jsonb, 1, ?)
                    """, menuId, restaurantId, content, staffAccountId);
            jdbc.update("""
                    INSERT INTO dining_menu_file(id, restaurant_id, menu_id, object_key, status, original_name,
                        detected_type, size_bytes, pages, sha256, actor, actor_staff_id)
                    VALUES (?, ?, ?, ?, 'PASSED', 'evening.pdf', 'PDF', 9, 1, sha256('menu-data'::bytea), ?, ?)
                    """, menuFileId, restaurantId, menuId, menuObjectKey, staffAccountId, staffId);
            jdbc.update("""
                    INSERT INTO dining_menu_plan(restaurant_id, voyage_id, plan_date, meal_period, menu_id, revision, updated_by)
                    VALUES (?, ?, ?, 'DINNER', ?, 1, ?)
                    """, restaurantId, voyageId, tomorrow, menuId, staffAccountId);
        });
    }

    @AfterAll
    void cleanUpFixtures() {
        reset(transactionManager);
        reset(menuStorage);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            jdbc.update("DELETE FROM dining_passenger_receipt WHERE passenger_id IN (?, ?)", adaId, benId);
            jdbc.update("DELETE FROM dining_reservation_history WHERE reservation_id IN "
                    + "(SELECT id FROM dining_reservation WHERE session_id IN (?, ?))", sessionId, lastSeatSessionId);
            jdbc.update("DELETE FROM dining_reservation_attendee WHERE session_id IN (?, ?)", sessionId, lastSeatSessionId);
            jdbc.update("DELETE FROM dining_reservation WHERE session_id IN (?, ?)", sessionId, lastSeatSessionId);
            jdbc.update("DELETE FROM dining_menu_plan WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_menu_file WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_menu WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_session WHERE id IN (?, ?)", sessionId, lastSeatSessionId);
            jdbc.update("DELETE FROM restaurant WHERE id = ?", restaurantId);
            jdbc.update("DELETE FROM passenger_session");
            jdbc.update("DELETE FROM passenger_login_failure WHERE guard_id IN "
                    + "(SELECT id FROM passenger_login_guard WHERE login_key = ?)", bookingReference);
            jdbc.update("DELETE FROM passenger_login_guard WHERE login_key = ?", bookingReference);
            jdbc.update("DELETE FROM passenger_credential WHERE passenger_id IN (?, ?)", adaId, benId);
            jdbc.update("DELETE FROM passenger_passenger WHERE id IN (?, ?)", adaId, benId);
            jdbc.update("DELETE FROM passenger_booking_group WHERE id = ?", bookingGroupId);
            jdbc.update("DELETE FROM voyage_voyage WHERE id = ?", voyageId);
            if (createdShip) {
                jdbc.update("DELETE FROM voyage_ship WHERE id = ?", shipId);
            }
        });
    }

    @Test
    void passengerWritesEnforceCsrfReplayRenewalAndCommitFailure(CapturedOutput output) throws Exception {
        String adaCookie = loginPassenger(bookingReference, ADA_PIN);
        String csrf = passengerCsrf(adaCookie);
        String staffCookie = loginStaff(staffId);

        // ARC-06: create reservation — anonymous, staff cookie, non-HTTPS, missing CSRF, body limit.
        var createPayload = Map.of("mutationId", UUID.randomUUID(), "sessionId", sessionId, "attendeeIds", List.of(adaId));
        assertError(send("POST", "/api/v1/passenger/dining/reservations", null, null, createPayload, true), 403, "CSRF_INVALID");
        assertError(send("POST", "/api/v1/passenger/dining/reservations", "STAFF_SESSION=" + staffCookie, null, createPayload, true), 403, "CSRF_INVALID");
        assertError(send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, null, createPayload, true), 403, "CSRF_INVALID");
        assertError(send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, csrf, createPayload, false), 403, "ACCESS_DENIED");
        assertError(send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, csrf,
                Map.of("padding", "a".repeat(9000)), true), 413, "REQUEST_TOO_LARGE");

        // Rejected write (unknown session 404) still renews the passenger session and writes no reservation.
        long older = databaseTime() - 60_000;
        setPassengerLastAction(adaCookie, older);
        var rejectedCreate = send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, csrf,
                Map.of("mutationId", UUID.randomUUID(), "sessionId", UUID.randomUUID(), "attendeeIds", List.of(adaId)), true);
        assertError(rejectedCreate, 404, "SESSION_NOT_FOUND");
        assertThat(passengerLastAction(adaCookie)).isGreaterThan(older);

        // Injected commit failure on create: no 201 leaks, reservation and renewal roll back, one sanitized log line.
        int reservationsBefore = jdbc.queryForObject(
                "SELECT count(*) FROM dining_reservation WHERE session_id = ?", Integer.class, sessionId);
        setPassengerLastAction(adaCookie, older);
        failNextCommit();
        try {
            var failed = send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, csrf,
                    createPayload, true);
            assertError(failed, 503, "SERVICE_UNAVAILABLE");
            assertThat(failed.body()).doesNotContain("MVC Bistro");
            assertThat(passengerLastAction(adaCookie)).isEqualTo(older);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation WHERE session_id = ?", Integer.class, sessionId))
                    .isEqualTo(reservationsBefore);
            String requestId = failed.headers().firstValue("x-request-id").orElseThrow();
            var lines = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId)).toList();
            assertThat(lines).hasSize(1);
            assertThat(lines.getFirst()).contains("route=/api/v1/passenger/dining/reservations")
                    .contains("TransactionSystemException");
            assertThat(lines.getFirst()).doesNotContain(adaCookie).doesNotContain("Simulated commit failure");
        } finally {
            reset(transactionManager);
        }

        // Real create (201) + replay (201, equal JSON) + REQUEST_ID_REUSED (409).
        var created = send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, csrf,
                createPayload, true);
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode createdJson = mapper.readTree(created.body());
        UUID reservationId = UUID.fromString(createdJson.path("id").asString());
        var replayed = send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, csrf,
                createPayload, true);
        assertThat(replayed.statusCode()).isEqualTo(201);
        assertThat(replayed.body()).isEqualTo(created.body());
        assertError(send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, csrf,
                Map.of("mutationId", createPayload.get("mutationId"), "sessionId", sessionId, "attendeeIds", List.of()), true),
                409, "REQUEST_ID_REUSED");

        // ARC-08: add attendee, transfer, remove attendee, cancel — CSRF + replay + rejected write renewal + commit failure.
        String addPath = "/api/v1/passenger/dining/reservations/" + reservationId + "/attendees";
        String transferPath = "/api/v1/passenger/dining/reservations/" + reservationId + "/transfer";
        String removeBenPath = "/api/v1/passenger/dining/reservations/" + reservationId + "/attendees/" + benId + "/remove";
        String cancelPath = "/api/v1/passenger/dining/reservations/" + reservationId + "/cancel";

        var addPayload = Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 0, "attendeeIds", List.of(benId));
        assertError(send("POST", addPath, "PASSENGER_SESSION=" + adaCookie, null, addPayload, true), 403, "CSRF_INVALID");
        setPassengerLastAction(adaCookie, older);
        assertError(send("POST", addPath, "PASSENGER_SESSION=" + adaCookie, csrf,
                Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 99, "attendeeIds", List.of(benId)), true),
                409, "REVISION_CONFLICT");
        assertThat(passengerLastAction(adaCookie)).isGreaterThan(older);
        var added = send("POST", addPath, "PASSENGER_SESSION=" + adaCookie, csrf, addPayload, true);
        assertThat(added.statusCode()).isEqualTo(200);
        assertThat(send("POST", addPath, "PASSENGER_SESSION=" + adaCookie, csrf, addPayload, true).body()).isEqualTo(added.body());

        // Transfer with commit failure rolls back manager change, then succeeds and replays.
        var transferPayload = Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 1, "newManagerId", benId);
        assertError(send("POST", transferPath, "PASSENGER_SESSION=" + adaCookie, null, transferPayload, true), 403, "CSRF_INVALID");
        failNextCommit();
        try {
            assertError(send("POST", transferPath, "PASSENGER_SESSION=" + adaCookie, csrf, transferPayload, true), 503, "SERVICE_UNAVAILABLE");
            assertThat(jdbc.queryForObject("SELECT manager_id FROM dining_reservation WHERE id = ?", UUID.class, reservationId))
                    .isEqualTo(adaId);
        } finally {
            reset(transactionManager);
        }
        var transferred = send("POST", transferPath, "PASSENGER_SESSION=" + adaCookie, csrf, transferPayload, true);
        assertThat(transferred.statusCode()).isEqualTo(200);
        assertThat(send("POST", transferPath, "PASSENGER_SESSION=" + adaCookie, csrf, transferPayload, true).body())
                .isEqualTo(transferred.body());

        // Ben (new manager) transfers back, removes Ben, and cancels.
        String benCookie = loginPassenger(bookingReference, BEN_PIN);
        String benCsrf = passengerCsrf(benCookie);
        var transferBack = send("POST", transferPath, "PASSENGER_SESSION=" + benCookie, benCsrf,
                Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 2, "newManagerId", adaId), true);
        assertThat(transferBack.statusCode()).isEqualTo(200);

        var removePayload = Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 3);
        assertError(send("POST", removeBenPath, "PASSENGER_SESSION=" + adaCookie, null, removePayload, true), 403, "CSRF_INVALID");
        var removed = send("POST", removeBenPath, "PASSENGER_SESSION=" + adaCookie, csrf, removePayload, true);
        assertThat(removed.statusCode()).isEqualTo(200);
        assertThat(send("POST", removeBenPath, "PASSENGER_SESSION=" + adaCookie, csrf, removePayload, true).body())
                .isEqualTo(removed.body());

        var cancelPayload = Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 4);
        assertError(send("POST", cancelPath, "PASSENGER_SESSION=" + adaCookie, null, cancelPayload, true), 403, "CSRF_INVALID");
        var cancelled = send("POST", cancelPath, "PASSENGER_SESSION=" + adaCookie, csrf, cancelPayload, true);
        assertThat(cancelled.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(cancelled.body()).path("reservation").path("status").asString()).isEqualTo("CANCELLED");
        assertThat(send("POST", cancelPath, "PASSENGER_SESSION=" + adaCookie, csrf, cancelPayload, true).body())
                .isEqualTo(cancelled.body());

        logoutPassenger(adaCookie);
        logoutPassenger(benCookie);
        logoutStaff(staffCookie);
    }

    @Test
    void passengerReadsCoverEveryMigratedRouteSecurityRenewalAndMenuFileHeaders() throws Exception {
        byte[] samplePdf = "%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII);
        doAnswer(invocation -> samplePdf).when(menuStorage).get(menuObjectKey.toString());

        String adaCookie = loginPassenger(bookingReference, ADA_PIN);
        String csrf = passengerCsrf(adaCookie);
        String staffCookie = loginStaff(staffId);

        // Create an active reservation so reservation read, itinerary, and managed-reservations return non-empty data.
        var created = send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, csrf,
                Map.of("mutationId", UUID.randomUUID(), "sessionId", sessionId, "attendeeIds", List.of(adaId)), true);
        assertThat(created.statusCode()).isEqualTo(201);
        UUID reservationId = UUID.fromString(mapper.readTree(created.body()).path("id").asString());

        List<String> readPaths = List.of(
                "/api/v1/passenger/me/voyage",
                "/api/v1/passenger/me/itinerary",
                "/api/v1/passenger/me/managed-reservations",
                "/api/v1/passenger/dining/sessions",
                "/api/v1/passenger/dining/group",
                "/api/v1/passenger/dining/sessions/" + sessionId + "/menu",
                "/api/v1/passenger/dining/menu-files/" + menuFileId,
                "/api/v1/passenger/dining/reservations/" + reservationId);

        long older = databaseTime() - 60_000;
        for (String path : readPaths) {
            assertError(send("GET", path, null, null, null, true), 401, "AUTHENTICATION_REQUIRED");
            assertError(send("GET", path, "STAFF_SESSION=" + staffCookie, null, null, true), 401, "AUTHENTICATION_REQUIRED");
            assertError(send("GET", path, "PASSENGER_SESSION=" + adaCookie, null, null, false), 403, "ACCESS_DENIED");
            assertError(send("POST", path, "PASSENGER_SESSION=" + adaCookie, csrf, Map.of(), true), 400, "INVALID_REQUEST");

            setPassengerLastAction(adaCookie, older);
            var ok = send("GET", path, "PASSENGER_SESSION=" + adaCookie, null, null, true);
            assertThat(ok.statusCode()).as("Path: %s", path).isEqualTo(200);
            assertThat(ok.headers().firstValue("x-request-id")).isPresent();
            assertThat(passengerLastAction(adaCookie)).as("Renewal on %s", path).isGreaterThan(older);

            if (path.contains("/menu-files/")) {
                assertThat(ok.headers().firstValue("content-type").orElse("")).isEqualTo("application/pdf");
                assertThat(ok.headers().firstValue("content-disposition").orElse(""))
                        .isEqualTo("inline; filename=\"evening-file-menu.pdf\"");
                assertThat(ok.headers().firstValue("x-content-type-options").orElse("")).isEqualTo("nosniff");
                assertThat(ok.headers().firstValue("content-security-policy").orElse(""))
                        .isEqualTo("sandbox; default-src 'none'");
                assertThat(ok.headers().firstValue("cache-control").orElse("")).isEqualTo("private, no-store");
                assertThat(ok.body()).isEqualTo("%PDF-1.4\n");
            } else {
                assertThat(ok.headers().firstValue("cache-control").orElse("")).isEqualTo("no-store");
                assertThat(ok.headers().firstValue("content-type").orElse("")).contains("application/json");
            }
        }

        // Malformed path UUIDs return 400 INVALID_REQUEST.
        for (String badPath : List.of(
                "/api/v1/passenger/dining/sessions/not-a-uuid/menu",
                "/api/v1/passenger/dining/menu-files/not-a-uuid",
                "/api/v1/passenger/dining/reservations/not-a-uuid")) {
            assertError(send("GET", badPath, "PASSENGER_SESSION=" + adaCookie, null, null, true), 400, "INVALID_REQUEST");
        }

        // Clean up the reservation created in this test so it doesn't interfere with other tests.
        var cancel = send("POST", "/api/v1/passenger/dining/reservations/" + reservationId + "/cancel",
                "PASSENGER_SESSION=" + adaCookie, csrf, Map.of("mutationId", UUID.randomUUID(), "expectedRevision", 0), true);
        assertThat(cancel.statusCode()).isEqualTo(200);

        logoutPassenger(adaCookie);
        logoutStaff(staffCookie);
    }

    @Test
    void twoConcurrentHttpCreateRequestsForLastSeatGiveOneAllocation() throws Exception {
        String adaCookie = loginPassenger(bookingReference, ADA_PIN);
        String benCookie = loginPassenger(bookingReference, BEN_PIN);
        String adaCsrf = passengerCsrf(adaCookie);
        String benCsrf = passengerCsrf(benCookie);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var gate = new CountDownLatch(1);
            var one = executor.submit(() -> {
                assertThat(gate.await(5, TimeUnit.SECONDS)).isTrue();
                return send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + adaCookie, adaCsrf,
                        Map.of("mutationId", UUID.randomUUID(), "sessionId", lastSeatSessionId, "attendeeIds", List.of(adaId)), true);
            });
            var two = executor.submit(() -> {
                assertThat(gate.await(5, TimeUnit.SECONDS)).isTrue();
                return send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + benCookie, benCsrf,
                        Map.of("mutationId", UUID.randomUUID(), "sessionId", lastSeatSessionId, "attendeeIds", List.of(benId)), true);
            });
            gate.countDown();
            var results = List.of(one.get(30, TimeUnit.SECONDS), two.get(30, TimeUnit.SECONDS));
            assertThat(results).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 409);
            var conflict = results.stream().filter(res -> res.statusCode() == 409).findFirst().orElseThrow();
            assertError(conflict, 409, "NOT_ENOUGH_SEATS");
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM dining_reservation_attendee WHERE session_id = ? AND status = 'ACTIVE'",
                    Integer.class, lastSeatSessionId)).isEqualTo(1);
        } finally {
            logoutPassenger(adaCookie);
            logoutPassenger(benCookie);
        }
    }

    private void failNextCommit() {
        doAnswer(invocation -> {
            TransactionStatus status = invocation.getArgument(0);
            if (!status.isNewTransaction()) {
                return invocation.callRealMethod();
            }
            transactionManager.rollback(status);
            throw new TransactionSystemException("Simulated commit failure");
        }).when(transactionManager).commit(any());
    }

    private static String pinLookup(UUID groupId, String pin) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(PIN_KEY, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(("passenger-pin:" + groupId + ":" + pin).getBytes(StandardCharsets.US_ASCII)));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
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

    private String passengerCsrf(String cookie) throws Exception {
        var res = send("GET", "/api/v1/passenger/auth/csrf", "PASSENGER_SESSION=" + cookie, null, null, true);
        assertThat(res.statusCode()).isEqualTo(200);
        return mapper.readTree(res.body()).path("token").asString();
    }

    private void logoutPassenger(String cookie) throws Exception {
        String csrf = passengerCsrf(cookie);
        var res = send("POST", "/api/v1/passenger/auth/logout", "PASSENGER_SESSION=" + cookie, csrf, null, true);
        assertThat(res.statusCode()).isEqualTo(204);
    }

    private String loginStaff(String id) throws Exception {
        var csrfRes = send("GET", "/api/v1/staff/auth/csrf", null, null, null, true);
        String anonCookie = cookieValue(csrfRes, "STAFF_SESSION");
        String csrf = mapper.readTree(csrfRes.body()).path("token").asString();
        var login = send("POST", "/api/v1/staff/auth/login", "STAFF_SESSION=" + anonCookie, csrf,
                Map.of("staffId", id, "password", STAFF_PASSWORD), true);
        assertThat(login.statusCode()).isEqualTo(200);
        return cookieValue(login, "STAFF_SESSION");
    }

    private void logoutStaff(String cookie) throws Exception {
        var csrfRes = send("GET", "/api/v1/staff/auth/csrf", "STAFF_SESSION=" + cookie, null, null, true);
        String csrf = mapper.readTree(csrfRes.body()).path("token").asString();
        var res = send("POST", "/api/v1/staff/auth/logout", "STAFF_SESSION=" + cookie, csrf, null, true);
        assertThat(res.statusCode()).isEqualTo(204);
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

    private void assertError(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as("Body: %s", response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("cache-control").orElse("")).isEqualTo("no-store");
        String requestId = response.headers().firstValue("x-request-id").orElseThrow();
        JsonNode json = mapper.readTree(response.body());
        assertThat(json.path("code").asString()).isEqualTo(code);
        assertThat(json.path("requestId").asString()).isEqualTo(requestId);
    }

    private static String cookieValue(HttpResponse<String> response, String name) {
        String header = response.headers().firstValue("set-cookie").orElseThrow();
        assertThat(header).startsWith(name + "=");
        return header.substring(name.length() + 1, header.indexOf(';'));
    }

    private long databaseTime() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant().toEpochMilli();
    }

    private long passengerLastAction(String cookie) {
        return jdbc.queryForObject("""
                SELECT (convert_from(a.attribute_bytes, 'UTF8')::jsonb->>'long')::bigint
                FROM passenger_session s JOIN passenger_session_attributes a ON a.session_primary_id = s.primary_id
                WHERE s.session_id = ? AND a.attribute_name = 'lastForegroundActionAt'
                """, Long.class, cookie);
    }

    private void setPassengerLastAction(String cookie, long time) {
        jdbc.update("""
                UPDATE passenger_session_attributes SET attribute_bytes = convert_to(?, 'UTF8')
                WHERE attribute_name = 'lastForegroundActionAt'
                  AND session_primary_id = (SELECT primary_id FROM passenger_session WHERE session_id = ?)
                """, "{\"long\":" + time + "}", cookie);
        jdbc.update("UPDATE passenger_session SET last_access_time = ?, expiry_time = ? WHERE session_id = ?",
                time, time + 1_800_000, cookie);
    }
}
