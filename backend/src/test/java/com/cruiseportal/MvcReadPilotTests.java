package com.cruiseportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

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
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import com.cruiseportal.dining.reservation.ReservationQueryService;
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
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end HTTP verification for the ARC-05 Spring MVC read pilot over the real Tomcat servlet container,
 * Spring Security filter chains, DeferredResponse, and PostgreSQL.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class MvcReadPilotTests {
    private static final String STAFF_PASSWORD = "Disposable-Pilot-Password-91";
    private static final String PASSENGER_PIN = "654321";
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
    private ReservationQueryService reservationQueries;

    private final HttpClient http = HttpClient.newHttpClient();
    private boolean createdShip;
    private UUID shipId;
    private UUID voyageId;
    private UUID bookingGroupId;
    private UUID passengerId;
    private String bookingReference;
    private UUID restaurantId;
    private UUID sessionId;
    private String authorizedStaffId;
    private String unauthorizedStaffId;
    private String temporaryStaffId;

    @DynamicPropertySource
    static void disposableKey(DynamicPropertyRegistry properties) throws Exception {
        var file = Files.createTempFile("disposable-arc05-pilot-", ".key");
        Files.writeString(file, Base64.getEncoder().encodeToString(PIN_KEY));
        file.toFile().deleteOnExit();
        properties.add("passenger.pin-lookup-key-file", file::toString);
    }

    @BeforeAll
    void setupFixtures() throws Exception {
        bookingReference = "PILOT-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String pinHash = encoder.encode(PASSENGER_PIN);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kuala_Lumpur"));
        LocalDate tomorrow = today.plusDays(1);
        var startsAt = tomorrow.atTime(18, 0).atZone(ZoneId.of("Asia/Kuala_Lumpur")).toInstant();
        var endsAt = tomorrow.atTime(20, 0).atZone(ZoneId.of("Asia/Kuala_Lumpur")).toInstant();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
            var inserted = jdbc.queryForList(
                    "INSERT INTO voyage_ship(name) VALUES ('Pilot Ship') ON CONFLICT(singleton) DO NOTHING RETURNING id",
                    UUID.class);
            createdShip = !inserted.isEmpty();
            shipId = jdbc.queryForObject("SELECT id FROM voyage_ship", UUID.class);
            voyageId = jdbc.queryForObject("""
                    INSERT INTO voyage_voyage(ship_id, name, start_date, end_date, status, ship_timezone)
                    VALUES (?, ?, ?, ?, 'ACTIVE', 'Asia/Kuala_Lumpur') RETURNING id
                    """, UUID.class, shipId, "Pilot Voyage " + UUID.randomUUID(), today.minusDays(1), today.plusDays(4));
            bookingGroupId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            passengerId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            jdbc.update("""
                    INSERT INTO passenger_booking_group(id, voyage_id, booking_reference, primary_passenger_id)
                    VALUES (?, ?, ?, ?)
                    """, bookingGroupId, voyageId, bookingReference, passengerId);
            jdbc.update("""
                    INSERT INTO passenger_passenger(id, booking_group_id, given_name, surname, birth_date,
                        participation_active, onboard)
                    VALUES (?, ?, 'Pilot', 'Guest', DATE '1990-01-01', true, true)
                    """, passengerId, bookingGroupId);
            jdbc.update("""
                    INSERT INTO passenger_credential(passenger_id, booking_group_id, pin_hash, pin_lookup, state)
                    VALUES (?, ?, ?, ?, 'ACTIVE')
                    """, passengerId, bookingGroupId, pinHash, pinLookup(bookingGroupId, PASSENGER_PIN));

            restaurantId = jdbc.queryForObject(
                    "INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "Pilot Bistro " + UUID.randomUUID());
            sessionId = jdbc.queryForObject("""
                    INSERT INTO dining_session(restaurant_id, voyage_id, session_date, meal_period, local_start, local_end,
                        timezone, starts_at, ends_at, seats, admission_type)
                    VALUES (?, ?, ?, 'DINNER', '18:00', '20:00', 'Asia/Kuala_Lumpur', ?, ?, 20, 'RESERVATION_ONLY')
                    RETURNING id
                    """, UUID.class, restaurantId, voyageId, tomorrow,
                    Timestamp.from(startsAt), Timestamp.from(endsAt));
        });

        authorizedStaffId = createStaff(true, false);
        unauthorizedStaffId = createStaff(false, false);
        temporaryStaffId = createStaff(true, true);

        // Create one active dining reservation so both pilot reads return non-empty data.
        String guestCookie = loginPassenger(bookingReference, PASSENGER_PIN);
        String csrf = passengerCsrf(guestCookie);
        var reserved = send("POST", "/api/v1/passenger/dining/reservations", "PASSENGER_SESSION=" + guestCookie, csrf,
                Map.of("mutationId", UUID.randomUUID(), "sessionId", sessionId, "attendeeIds", List.of(passengerId)), true);
        assertThat(reserved.statusCode()).isEqualTo(201);
        logoutPassenger(guestCookie);
    }

    @AfterAll
    void cleanUpFixtures() {
        reset(transactionManager);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            jdbc.update("DELETE FROM dining_passenger_receipt WHERE passenger_id = ?", passengerId);
            jdbc.update("DELETE FROM dining_reservation_history WHERE reservation_id IN "
                    + "(SELECT id FROM dining_reservation WHERE session_id = ?)", sessionId);
            jdbc.update("DELETE FROM dining_reservation_attendee WHERE session_id = ?", sessionId);
            jdbc.update("DELETE FROM dining_reservation WHERE session_id = ?", sessionId);
            jdbc.update("DELETE FROM dining_session WHERE id = ?", sessionId);
            jdbc.update("DELETE FROM staff_venue_assignment WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM restaurant WHERE id = ?", restaurantId);
            jdbc.update("DELETE FROM passenger_session");
            jdbc.update("DELETE FROM passenger_login_failure WHERE guard_id IN "
                    + "(SELECT id FROM passenger_login_guard WHERE login_key = ?)", bookingReference);
            jdbc.update("DELETE FROM passenger_login_guard WHERE login_key = ?", bookingReference);
            jdbc.update("DELETE FROM passenger_credential WHERE passenger_id = ?", passengerId);
            jdbc.update("DELETE FROM passenger_passenger WHERE id = ?", passengerId);
            jdbc.update("DELETE FROM passenger_booking_group WHERE id = ?", bookingGroupId);
            jdbc.update("DELETE FROM voyage_voyage WHERE id = ?", voyageId);
            if (createdShip) {
                jdbc.update("DELETE FROM voyage_ship WHERE id = ?", shipId);
            }
        });
    }

    @Test
    void passengerItineraryPilotCoversSecurityRoutingRenewalAndCommitFailure(CapturedOutput output) throws Exception {
        String path = "/api/v1/passenger/me/itinerary";

        // Anonymous access.
        var anonymous = send("GET", path, null, null, null, true);
        assertError(anonymous, 401, "AUTHENTICATION_REQUIRED");
        assertThat(anonymous.headers().firstValue("set-cookie")).isEmpty();

        // Non-HTTPS rejected.
        var insecure = send("GET", path, null, null, null, false);
        assertError(insecure, 403, "ACCESS_DENIED");

        // Staff cookie sent to passenger route.
        String staffCookie = loginStaff(authorizedStaffId);
        long staffLastBefore = staffLastAction(staffCookie);
        var crossPortal = send("GET", path, "STAFF_SESSION=" + staffCookie, null, null, true);
        assertError(crossPortal, 401, "AUTHENTICATION_REQUIRED");
        assertThat(staffLastAction(staffCookie)).isEqualTo(staffLastBefore);

        // Signed-in passenger success and renewal.
        String cookie = loginPassenger(bookingReference, PASSENGER_PIN);
        long older = databaseTime() - 60_000;
        setPassengerLastAction(cookie, older);
        var ok = send("GET", path, "PASSENGER_SESSION=" + cookie, null, null, true);
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(ok.headers().firstValue("content-type").orElse("")).contains("application/json");
        assertThat(ok.headers().firstValue("cache-control").orElse("")).isEqualTo("no-store");
        assertThat(ok.headers().firstValue("x-request-id")).isPresent();
        JsonNode body = mapper.readTree(ok.body());
        assertThat(body.path("today").isString()).isTrue();
        assertThat(body.path("viewer").path("passengerId").asString()).isEqualTo(passengerId.toString());
        assertThat(body.path("viewer").path("adult").asBoolean()).isTrue();
        assertThat(body.path("items")).hasSize(1);
        assertThat(body.path("items").get(0).path("restaurantName").asString()).startsWith("Pilot Bistro ");
        assertThat(passengerLastAction(cookie)).isGreaterThan(older);

        // Wrong method (with valid CSRF), unknown path, trailing slash, encoded slash: 400 and no renewal.
        long afterSuccess = databaseTime() - 60_000;
        setPassengerLastAction(cookie, afterSuccess);
        String csrf = passengerCsrf(cookie);
        var wrongMethod = send("POST", path, "PASSENGER_SESSION=" + cookie, csrf, null, true);
        assertError(wrongMethod, 400, "INVALID_REQUEST");
        var unknown = send("GET", "/api/v1/passenger/unknown", "PASSENGER_SESSION=" + cookie, null, null, true);
        assertError(unknown, 400, "INVALID_REQUEST");
        var trailingSlash = send("GET", path + "/", "PASSENGER_SESSION=" + cookie, null, null, true);
        assertError(trailingSlash, 400, "INVALID_REQUEST");
        var encodedSlash = send("GET", "/api/v1/passenger/me%2Fitinerary", "PASSENGER_SESSION=" + cookie, null, null, true);
        assertThat(encodedSlash.statusCode()).isEqualTo(400);
        assertThat(passengerLastAction(cookie)).isEqualTo(afterSuccess);

        // Anonymous unknown path is denied by framework authorization.
        assertError(send("GET", "/api/v1/passenger/unknown", null, null, null, true), 401, "AUTHENTICATION_REQUIRED");

        // Injected commit failure sends no 200 response, rolls back renewal, and logs one sanitized line.
        setPassengerLastAction(cookie, afterSuccess);
        failNextCommit();
        try {
            var failed = send("GET", path, "PASSENGER_SESSION=" + cookie, null, null, true);
            assertError(failed, 503, "SERVICE_UNAVAILABLE");
            assertThat(failed.body()).doesNotContain("Pilot Bistro");
            assertThat(passengerLastAction(cookie)).isEqualTo(afterSuccess);
            String requestId = failed.headers().firstValue("x-request-id").orElseThrow();
            var lines = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId)).toList();
            assertThat(lines).hasSize(1);
            assertThat(lines.getFirst()).contains("route=/api/v1/passenger/me/itinerary")
                    .contains("TransactionSystemException");
            assertThat(lines.getFirst()).doesNotContain(cookie).doesNotContain("Simulated commit failure");
        } finally {
            reset(transactionManager);
        }

        // Expired session returns 401 and deletes the expired row.
        String expiringCookie = loginPassenger(bookingReference, PASSENGER_PIN);
        setPassengerLastAction(expiringCookie, databaseTime() - 1_800_001);
        assertError(send("GET", path, "PASSENGER_SESSION=" + expiringCookie, null, null, true), 401, "AUTHENTICATION_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_session WHERE session_id = ?", Integer.class, expiringCookie))
                .isZero();

        // Revoked session returns 401.
        logoutPassenger(cookie);
        assertError(send("GET", path, "PASSENGER_SESSION=" + cookie, null, null, true), 401, "AUTHENTICATION_REQUIRED");

        // OpenAPI still describes the migrated passenger route.
        var openApi = send("GET", "/api/v1/passenger/openapi", null, null, null, true);
        assertThat(openApi.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(openApi.body()).path("paths").has(path)).isTrue();
    }

    @Test
    void staffReservationsPilotCoversSecurityRoutingRenewalAndCommitFailure(CapturedOutput output) throws Exception {
        String path = "/api/v1/staff/dining/sessions/" + sessionId + "/reservations";

        // Anonymous access.
        var anonymous = send("GET", path, null, null, null, true);
        assertError(anonymous, 401, "AUTHENTICATION_REQUIRED");
        assertThat(anonymous.headers().firstValue("set-cookie")).isEmpty();

        // Non-HTTPS rejected.
        assertError(send("GET", path, null, null, null, false), 403, "ACCESS_DENIED");

        // Passenger cookie sent to staff route.
        String passengerCookie = loginPassenger(bookingReference, PASSENGER_PIN);
        long passengerLastBefore = passengerLastAction(passengerCookie);
        assertError(send("GET", path, "PASSENGER_SESSION=" + passengerCookie, null, null, true), 401, "AUTHENTICATION_REQUIRED");
        assertThat(passengerLastAction(passengerCookie)).isEqualTo(passengerLastBefore);

        // Authorized staff success and renewal.
        String cookie = loginStaff(authorizedStaffId);
        long older = databaseTime() - 60_000;
        setStaffLastAction(cookie, older);
        var ok = send("GET", path, "STAFF_SESSION=" + cookie, null, null, true);
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(ok.headers().firstValue("content-type").orElse("")).contains("application/json");
        assertThat(ok.headers().firstValue("cache-control").orElse("")).isEqualTo("no-store");
        assertThat(ok.headers().firstValue("x-request-id")).isPresent();
        JsonNode body = mapper.readTree(ok.body());
        assertThat(body.path("session").path("id").asString()).isEqualTo(sessionId.toString());
        assertThat(body.path("activePlaces").asInt()).isEqualTo(1);
        assertThat(body.path("seatsLeft").asInt()).isEqualTo(19);
        assertThat(body.path("items")).hasSize(1);
        assertThat(staffLastAction(cookie)).isGreaterThan(older);

        // Venue authorization failure (403) and domain not-found (404) still renew per F-07 Decision 3.
        String unauthorizedCookie = loginStaff(unauthorizedStaffId);
        setStaffLastAction(unauthorizedCookie, older);
        assertError(send("GET", path, "STAFF_SESSION=" + unauthorizedCookie, null, null, true), 403, "ACCESS_DENIED");
        assertThat(staffLastAction(unauthorizedCookie)).isGreaterThan(older);

        setStaffLastAction(cookie, older);
        assertError(send("GET", "/api/v1/staff/dining/sessions/" + UUID.randomUUID() + "/reservations",
                "STAFF_SESSION=" + cookie, null, null, true), 404, "SESSION_NOT_FOUND");
        assertThat(staffLastAction(cookie)).isGreaterThan(older);

        // Malformed UUID returns 400 INVALID_REQUEST.
        assertError(send("GET", "/api/v1/staff/dining/sessions/invalid/reservations",
                "STAFF_SESSION=" + cookie, null, null, true), 400, "INVALID_REQUEST");

        // Temporary staff session returns 403 PASSWORD_CHANGE_REQUIRED and renews.
        String tempCookie = loginStaff(temporaryStaffId);
        setStaffLastAction(tempCookie, older);
        assertError(send("GET", path, "STAFF_SESSION=" + tempCookie, null, null, true), 403, "PASSWORD_CHANGE_REQUIRED");
        assertThat(staffLastAction(tempCookie)).isGreaterThan(older);

        // Wrong method (with valid CSRF), unknown path, trailing slash, encoded slash: 400 and no renewal.
        long afterSuccess = databaseTime() - 60_000;
        setStaffLastAction(cookie, afterSuccess);
        String csrf = staffCsrf(cookie);
        assertError(send("POST", path, "STAFF_SESSION=" + cookie, csrf, null, true), 400, "INVALID_REQUEST");
        assertError(send("GET", "/api/v1/staff/unknown", "STAFF_SESSION=" + cookie, null, null, true), 400, "INVALID_REQUEST");
        assertError(send("GET", path + "/", "STAFF_SESSION=" + cookie, null, null, true), 400, "INVALID_REQUEST");
        var encodedSlash = send("GET", "/api/v1/staff/dining/sessions/bad%2Fid/reservations",
                "STAFF_SESSION=" + cookie, null, null, true);
        assertThat(encodedSlash.statusCode()).isEqualTo(400);
        assertThat(staffLastAction(cookie)).isEqualTo(afterSuccess);

        // Anonymous unknown path is denied by framework authorization.
        assertError(send("GET", "/api/v1/staff/unknown", null, null, null, true), 401, "AUTHENTICATION_REQUIRED");

        // Injected commit failure sends no 200 response, rolls back renewal, and logs one sanitized line.
        setStaffLastAction(cookie, afterSuccess);
        failNextCommit();
        try {
            var failed = send("GET", path, "STAFF_SESSION=" + cookie, null, null, true);
            assertError(failed, 503, "SERVICE_UNAVAILABLE");
            assertThat(failed.body()).doesNotContain(sessionId.toString());
            assertThat(staffLastAction(cookie)).isEqualTo(afterSuccess);
            String requestId = failed.headers().firstValue("x-request-id").orElseThrow();
            var lines = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId)).toList();
            assertThat(lines).hasSize(1);
            assertThat(lines.getFirst()).contains("route=/api/v1/staff/dining/sessions/{sessionId}/reservations")
                    .contains("TransactionSystemException");
            assertThat(lines.getFirst()).doesNotContain(cookie).doesNotContain(sessionId.toString())
                    .doesNotContain("Simulated commit failure");
        } finally {
            reset(transactionManager);
        }

        // Expired session returns 401 and deletes the expired row.
        String expiringCookie = loginStaff(authorizedStaffId);
        setStaffLastAction(expiringCookie, databaseTime() - 1_800_001);
        assertError(send("GET", path, "STAFF_SESSION=" + expiringCookie, null, null, true), 401, "AUTHENTICATION_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE session_id = ?", Integer.class, expiringCookie))
                .isZero();

        // Revoked session returns 401.
        logoutStaff(cookie);
        assertError(send("GET", path, "STAFF_SESSION=" + cookie, null, null, true), 401, "AUTHENTICATION_REQUIRED");

        // OpenAPI still describes the migrated staff route.
        var openApi = send("GET", "/api/v1/staff/openapi", null, null, null, true);
        assertThat(openApi.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(openApi.body()).path("paths")
                .has("/api/v1/staff/dining/sessions/{sessionId}/reservations")).isTrue();
    }

    @Test
    void healthAndPublicRoutesStillWork() throws Exception {
        var health = send("GET", "/api/v1/health", null, null, null, false);
        assertThat(health.statusCode()).isEqualTo(200);
        assertThat(health.body()).isEqualTo("{\"status\":\"UP\"}");

        assertThat(send("GET", "/api/v1/passenger/auth/csrf", null, null, null, true).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/api/v1/staff/auth/csrf", null, null, null, true).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/outside-both-portals", null, null, null, true).statusCode()).isEqualTo(403);
    }

    @Test
    void acceptHeaderContentTypeAndUnexpectedArgumentFailures(CapturedOutput output) throws Exception {
        String passengerCookie = loginPassenger(bookingReference, PASSENGER_PIN);
        String passengerCookieHeader = "PASSENGER_SESSION=" + passengerCookie;
        String passengerCsrf = passengerCsrf(passengerCookie);
        String staffCookie = loginStaff(authorizedStaffId);
        String staffPath = "/api/v1/staff/dining/sessions/" + sessionId + "/reservations";

        // ARC-12.1: a non-JSON Accept header gives 406 with the JSON error body, no renewal and no failure log.
        long passengerOlder = databaseTime() - 60_000;
        setPassengerLastAction(passengerCookie, passengerOlder);
        for (String accept : List.of("text/html", "application/xml", "application/pdf")) {
            var refused = sendWith("GET", "/api/v1/passenger/me/itinerary", passengerCookieHeader, null,
                    Map.of("Accept", accept), null, null);
            assertError(refused, 406, "NOT_ACCEPTABLE");
            assertThat(refused.headers().firstValue("content-type").orElse("")).contains("application/json");
            assertThat(mapper.readTree(refused.body()).path("message").asString())
                    .isEqualTo("This resource is available as JSON only.");
            assertNoFailureLog(output, refused);
        }
        assertThat(passengerLastAction(passengerCookie)).isEqualTo(passengerOlder);
        for (String accept : List.of("application/json", "*/*", "text/html, application/json;q=0.5")) {
            assertThat(sendWith("GET", "/api/v1/passenger/me/itinerary", passengerCookieHeader, null,
                    Map.of("Accept", accept), null, null).statusCode()).as("Accept %s", accept).isEqualTo(200);
        }
        var staffRefused = sendWith("GET", staffPath, "STAFF_SESSION=" + staffCookie, null,
                Map.of("Accept", "text/html"), null, null);
        assertError(staffRefused, 406, "NOT_ACCEPTABLE");
        assertNoFailureLog(output, staffRefused);

        // The route check runs before the handler: an invalid write body gives 406, not 400, and writes nothing.
        int reservationsBefore = jdbc.queryForObject("SELECT count(*) FROM dining_reservation", Integer.class);
        var refusedWrite = sendWith("POST", "/api/v1/passenger/dining/reservations", passengerCookieHeader,
                passengerCsrf, Map.of("Accept", "text/html"), "application/json", "{}");
        assertError(refusedWrite, 406, "NOT_ACCEPTABLE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation", Integer.class))
                .isEqualTo(reservationsBefore);

        // The menu file route sends file types. Its JSON error body still reaches a client that asks for a file.
        String filePath = "/api/v1/passenger/dining/menu-files/" + UUID.randomUUID();
        assertError(sendWith("GET", filePath, passengerCookieHeader, null, Map.of("Accept", "text/html"), null, null),
                406, "NOT_ACCEPTABLE");
        var missingFile = sendWith("GET", filePath, passengerCookieHeader, null,
                Map.of("Accept", "application/pdf"), null, null);
        assertThat(missingFile.statusCode()).as("Body: %s", missingFile.body()).isEqualTo(404);
        assertThat(missingFile.headers().firstValue("content-type").orElse("")).contains("application/json");
        assertNoFailureLog(output, missingFile);

        // A malformed Content-Type header is client input: 400 INVALID_REQUEST without a failure log.
        var malformed = sendWith("POST", "/api/v1/passenger/dining/reservations", passengerCookieHeader,
                passengerCsrf, Map.of(), "not-a-media-type", "{}");
        assertError(malformed, 400, "INVALID_REQUEST");
        assertNoFailureLog(output, malformed);

        // Bean Validation keeps the passenger field error: 400, "Enter a valid value." and the first invalid field
        // in declaration order. The rejected write still restarts the inactivity timer.
        String reservationPath = "/api/v1/passenger/dining/reservations";
        String changePath = reservationPath + "/" + UUID.randomUUID();
        var fieldCases = List.of(
                List.of(reservationPath, "{}", "mutationId"),
                List.of(reservationPath, "{\"mutationId\":\"" + UUID.randomUUID() + "\"}", "sessionId"),
                List.of(reservationPath, "{\"mutationId\":\"" + UUID.randomUUID() + "\",\"sessionId\":\""
                        + UUID.randomUUID() + "\"}", "attendeeIds"),
                List.of(changePath + "/transfer", "{\"mutationId\":\"" + UUID.randomUUID()
                        + "\",\"expectedRevision\":-1}", "expectedRevision"),
                List.of(changePath + "/transfer", "{\"mutationId\":\"" + UUID.randomUUID()
                        + "\",\"expectedRevision\":0}", "newManagerId"),
                List.of(changePath + "/attendees", "{\"expectedRevision\":0}", "mutationId"),
                List.of(changePath + "/attendees/" + UUID.randomUUID() + "/remove", "{\"mutationId\":\""
                        + UUID.randomUUID() + "\"}", "expectedRevision"),
                List.of(changePath + "/cancel", "{\"mutationId\":\"" + UUID.randomUUID()
                        + "\",\"expectedRevision\":null}", "expectedRevision"));
        for (var fieldCase : fieldCases) {
            long fieldOlder = databaseTime() - 60_000;
            setPassengerLastAction(passengerCookie, fieldOlder);
            var invalid = sendWith("POST", fieldCase.get(0), passengerCookieHeader, passengerCsrf, Map.of(),
                    "application/json", fieldCase.get(1));
            assertError(invalid, 400, "INVALID_REQUEST");
            JsonNode invalidBody = mapper.readTree(invalid.body());
            assertThat(invalidBody.path("message").asString()).isEqualTo("Enter a valid value.");
            assertThat(invalidBody.path("fields").toString()).as("Body %s", fieldCase.get(1))
                    .isEqualTo("[\"" + fieldCase.get(2) + "\"]");
            assertThat(passengerLastAction(passengerCookie)).isGreaterThan(fieldOlder);
            assertNoFailureLog(output, invalid);
        }

        // An IllegalArgumentException that reaches the controller is a defect: 503 and one sanitized log line.
        // Stub the spy behind the transactional proxy. The log names the defect as the root cause, not a rollback.
        ReservationQueryService spy = AopTestUtils.getUltimateTargetObject(reservationQueries);
        doThrow(new IllegalArgumentException("Simulated defect")).when(spy).sessionReservations(any());
        try {
            var defect = send("GET", staffPath, "STAFF_SESSION=" + staffCookie, null, null, true);
            assertError(defect, 503, "SERVICE_UNAVAILABLE");
            String requestId = defect.headers().firstValue("x-request-id").orElseThrow();
            var lines = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId)).toList();
            assertThat(lines).hasSize(1);
            assertThat(lines.getFirst()).contains("rootCause=java.lang.IllegalArgumentException")
                    .doesNotContain("Simulated defect");
        } finally {
            reset(spy);
        }
        assertThat(send("GET", staffPath, "STAFF_SESSION=" + staffCookie, null, null, true).statusCode()).isEqualTo(200);
        logoutStaff(staffCookie);
        logoutPassenger(passengerCookie);
    }

    private static void assertNoFailureLog(CapturedOutput output, HttpResponse<String> response) {
        String requestId = response.headers().firstValue("x-request-id").orElseThrow();
        assertThat(output.getAll()).doesNotContain("requestId=" + requestId)
                .doesNotContain("DefaultHandlerExceptionResolver");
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

    private String createStaff(boolean withReservationPermission, boolean temporary) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            var row = jdbc.queryForMap(
                    "INSERT INTO staff_account(state, activated_at) VALUES ('ACTIVE', clock_timestamp()) RETURNING id, staff_id");
            UUID id = (UUID) row.get("id");
            String staffId = (String) row.get("staff_id");
            jdbc.update("""
                    INSERT INTO staff_credential(staff_account_id, password_hash, kind, expires_at)
                    VALUES (?, ?, ?, CASE WHEN ? THEN clock_timestamp() + interval '1 hour' ELSE NULL END)
                    """, id, encoder.encode(STAFF_PASSWORD), temporary ? "TEMPORARY" : "PERMANENT", temporary);
            if (withReservationPermission) {
                UUID roleId = jdbc.queryForObject(
                        "INSERT INTO staff_role(venue_type, name) VALUES ('RESTAURANT', ?) RETURNING id",
                        UUID.class, "Pilot Host " + UUID.randomUUID());
                jdbc.update("INSERT INTO staff_role_permission(role_id, venue_type, permission) VALUES (?, 'RESTAURANT', 'dining.reservations.access')", roleId);
                jdbc.update("""
                        INSERT INTO staff_venue_assignment(staff_account_id, restaurant_id, role_id)
                        VALUES (?, ?, ?)
                        """, id, restaurantId, roleId);
            }
            return staffId;
        });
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

    private void logoutStaff(String cookie) throws Exception {
        String csrf = staffCsrf(cookie);
        var res = send("POST", "/api/v1/staff/auth/logout", "STAFF_SESSION=" + cookie, csrf, null, true);
        assertThat(res.statusCode()).isEqualTo(204);
    }

    private HttpResponse<String> sendWith(String method, String path, String cookie, String csrf,
            Map<String, String> headers, String contentType, String body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
        builder.header("X-Forwarded-Proto", "https");
        if (cookie != null) {
            builder.header("Cookie", cookie);
        }
        if (csrf != null) {
            builder.header("X-CSRF-TOKEN", csrf);
        }
        headers.forEach(builder::header);
        if (body != null) {
            builder.header("Content-Type", contentType);
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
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
}
