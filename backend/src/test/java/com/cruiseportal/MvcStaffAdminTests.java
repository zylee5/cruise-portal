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
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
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
 * End-to-end HTTP verification for ARC-11 and ARC-12 staff administration routes over the real Tomcat servlet
 * container, Spring Security filter chains, DeferredResponse, and PostgreSQL.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class MvcStaffAdminTests {
    private static final String STAFF_PASSWORD = "Disposable-Staff-Admin-Mvc-91";
    private static final String REPLACEMENT_PASSWORD = "Disposable-Replacement-Mvc-83";
    private static final String PASSENGER_PIN = "741852";
    private static final byte[] PIN_KEY = new byte[32];

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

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
    private UUID bookingGroupId;
    private UUID passengerId;
    private String bookingReference;
    private UUID restaurantId;
    private UUID activityVenueId;
    private String adminStaffId;
    private String ordinaryStaffId;
    private String temporaryStaffId;

    @DynamicPropertySource
    static void disposableKey(DynamicPropertyRegistry properties) throws Exception {
        var file = Files.createTempFile("disposable-arc11-12-", ".key");
        Files.writeString(file, Base64.getEncoder().encodeToString(PIN_KEY));
        file.toFile().deleteOnExit();
        properties.add("passenger.pin-lookup-key-file", file::toString);
    }

    @BeforeAll
    void setupFixtures() throws Exception {
        bookingReference = "ARC11-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String pinHash = encoder.encode(PASSENGER_PIN);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kuala_Lumpur"));

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
            var inserted = jdbc.queryForList(
                    "INSERT INTO voyage_ship(name) VALUES ('ARC11 Ship') ON CONFLICT(singleton) DO NOTHING RETURNING id",
                    UUID.class);
            createdShip = !inserted.isEmpty();
            shipId = jdbc.queryForObject("SELECT id FROM voyage_ship", UUID.class);
            voyageId = jdbc.queryForObject("""
                    INSERT INTO voyage_voyage(ship_id, name, start_date, end_date, status, ship_timezone)
                    VALUES (?, ?, ?, ?, 'ACTIVE', 'Asia/Kuala_Lumpur') RETURNING id
                    """, UUID.class, shipId, "ARC11 Voyage " + UUID.randomUUID(), today.minusDays(1), today.plusDays(4));
            bookingGroupId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            passengerId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            jdbc.update("""
                    INSERT INTO passenger_booking_group(id, voyage_id, booking_reference, primary_passenger_id)
                    VALUES (?, ?, ?, ?)
                    """, bookingGroupId, voyageId, bookingReference, passengerId);
            jdbc.update("""
                    INSERT INTO passenger_passenger(id, booking_group_id, given_name, surname, birth_date,
                        participation_active, onboard)
                    VALUES (?, ?, 'Cross', 'Guest', DATE '1990-01-01', true, true)
                    """, passengerId, bookingGroupId);
            jdbc.update("""
                    INSERT INTO passenger_credential(passenger_id, booking_group_id, pin_hash, pin_lookup, state)
                    VALUES (?, ?, ?, ?, 'ACTIVE')
                    """, passengerId, bookingGroupId, pinHash, pinLookup(bookingGroupId, PASSENGER_PIN));

            restaurantId = jdbc.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id",
                    UUID.class, "ARC11 Bistro " + UUID.randomUUID());
            activityVenueId = jdbc.queryForObject("INSERT INTO activity_venue(name) VALUES (?) RETURNING id",
                    UUID.class, "ARC11 Studio " + UUID.randomUUID());
        });

        adminStaffId = createStaff(true, false);
        ordinaryStaffId = createStaff(false, false);
        temporaryStaffId = createStaff(false, true);
    }

    @AfterAll
    void cleanUpFixtures() {
        reset(transactionManager);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            jdbc.update("DELETE FROM staff_venue_assignment WHERE restaurant_id = ? OR activity_venue_id = ?",
                    restaurantId, activityVenueId);
            jdbc.update("DELETE FROM restaurant WHERE id = ?", restaurantId);
            jdbc.update("DELETE FROM activity_venue WHERE id = ?", activityVenueId);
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
    void allStaffAdminMvcRoutesPreserveSecurityRenewalReceiptsAndCommitFailure(CapturedOutput output) throws Exception {
        String adminCookie = loginStaff(adminStaffId);
        String adminCsrf = staffCsrf(adminCookie);
        String ordinaryCookie = loginStaff(ordinaryStaffId);
        String tempCookie = loginStaff(temporaryStaffId);
        String passengerCookie = loginPassenger(bookingReference, PASSENGER_PIN);
        long passengerBefore = passengerLastAction(passengerCookie);

        // Security baseline across representative migrated GET & POST routes: anonymous, non-HTTPS, cross-portal, temporary.
        for (String path : List.of("/api/v1/staff/accounts", "/api/v1/staff/roles",
                "/api/v1/staff/accounts/" + adminStaffId + "/assignments",
                "/api/v1/staff/audit/events", "/api/v1/staff/activity/venues")) {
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

        // Unauthorized permanent staff receives 403 ACCESS_DENIED and renews.
        long ordOlder = databaseTime() - 60_000;
        setStaffLastAction(ordinaryCookie, ordOlder);
        assertError(send("GET", "/api/v1/staff/activity/venues", "STAFF_SESSION=" + ordinaryCookie, null, null, true),
                403, "ACCESS_DENIED");
        assertThat(staffLastAction(ordinaryCookie)).isGreaterThan(ordOlder);

        // Routing edge cases: wrong method, malformed staffId, unknown path, trailing slash, encoded slash -> 400 & no renewal.
        long beforeEdge = databaseTime() - 60_000;
        setStaffLastAction(adminCookie, beforeEdge);
        assertError(send("GET", "/api/v1/staff/accounts/search", "STAFF_SESSION=" + adminCookie, null, null, true),
                400, "INVALID_REQUEST");
        assertError(send("POST", "/api/v1/staff/activity/venues", "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(), true),
                400, "INVALID_REQUEST");
        assertError(send("GET", "/api/v1/staff/accounts/not-valid", "STAFF_SESSION=" + adminCookie, null, null, true),
                400, "INVALID_REQUEST");
        assertError(send("GET", "/api/v1/staff/roles/not-a-uuid/preview", "STAFF_SESSION=" + adminCookie, null, null, true),
                400, "INVALID_REQUEST");
        assertError(send("GET", "/api/v1/staff/accounts/", "STAFF_SESSION=" + adminCookie, null, null, true),
                400, "INVALID_REQUEST");
        var encoded = send("GET", "/api/v1/staff/accounts/STAFF%2F000001", "STAFF_SESSION=" + adminCookie, null, null, true);
        assertThat(encoded.statusCode()).isEqualTo(400);
        // Unknown / trailing / wrong-method routes do not match a HandlerMethod and must not renew.
        setStaffLastAction(adminCookie, beforeEdge);
        assertError(send("GET", "/api/v1/staff/accounts/", "STAFF_SESSION=" + adminCookie, null, null, true),
                400, "INVALID_REQUEST");
        assertThat(staffLastAction(adminCookie)).isEqualTo(beforeEdge);

        // CSRF required before every MVC mutation and does not renew.
        assertError(send("POST", "/api/v1/staff/accounts", "STAFF_SESSION=" + adminCookie, null, Map.of(), true),
                403, "CSRF_INVALID");
        assertError(send("POST", "/api/v1/staff/roles", "STAFF_SESSION=" + adminCookie, "bad-token", Map.of(), true),
                403, "CSRF_INVALID");
        assertThat(staffLastAction(adminCookie)).isEqualTo(beforeEdge);

        // Body size limits: > 8 KiB rejected on normal MVC writes; > 8 KiB allowed (up to 32 KiB) on bulk assignments; > 32 KiB rejected.
        assertError(send("POST", "/api/v1/staff/accounts/search", "STAFF_SESSION=" + adminCookie, adminCsrf,
                Map.of("q", "a".repeat(8200)), true), 413, "REQUEST_TOO_LARGE");
        assertThat(staffLastAction(adminCookie)).isEqualTo(beforeEdge);
        assertError(send("PUT", "/api/v1/staff/accounts/" + ordinaryStaffId + "/assignments",
                "STAFF_SESSION=" + adminCookie, adminCsrf,
                Map.of("padding", "a".repeat(33000)), true), 413, "REQUEST_TOO_LARGE");

        // Full ARC-11 & ARC-12 workflow over real HTTP:
        // 1. List accounts, search accounts, create account, replay create.
        assertThat(send("GET", "/api/v1/staff/accounts", "STAFF_SESSION=" + adminCookie, null, null, true)
                .statusCode()).isEqualTo(200);
        var createPayload = Map.of("mutationId", UUID.randomUUID().toString(), "identity", Map.of(
                "fullName", "Fictional ARC11 Staff", "dateOfBirth", "1991-02-03", "documentType", "PASSPORT",
                "issuingCountry", "MY", "documentNumber", "ARC11-" + UUID.randomUUID(), "expirationDate", "2031-05-06"));
        var created = send("POST", "/api/v1/staff/accounts", "STAFF_SESSION=" + adminCookie, adminCsrf, createPayload, true);
        assertThat(created.statusCode()).isEqualTo(201);
        JsonNode createdJson = mapper.readTree(created.body());
        String newStaffId = createdJson.path("staffId").asString();
        String tempPass = createdJson.path("temporaryPassword").asString();
        assertThat(tempPass).isNotBlank();
        var replayed = send("POST", "/api/v1/staff/accounts", "STAFF_SESSION=" + adminCookie, adminCsrf, createPayload, true);
        assertThat(replayed.statusCode()).isEqualTo(201);
        assertThat(mapper.readTree(replayed.body()).has("temporaryPassword")).isFalse();

        // 2. Read detail, identity history, search, update identity, disable, reactivate, recovery.
        assertThat(send("POST", "/api/v1/staff/accounts/search", "STAFF_SESSION=" + adminCookie, adminCsrf,
                Map.of("q", newStaffId), true).statusCode()).isEqualTo(200);
        var detail = send("GET", "/api/v1/staff/accounts/" + newStaffId, "STAFF_SESSION=" + adminCookie, null, null, true);
        assertThat(detail.statusCode()).isEqualTo(200);
        long rev = mapper.readTree(detail.body()).path("revision").asLong();
        assertThat(send("GET", "/api/v1/staff/accounts/" + newStaffId + "/identity-history",
                "STAFF_SESSION=" + adminCookie, null, null, true).statusCode()).isEqualTo(200);

        var editIdentity = send("PUT", "/api/v1/staff/accounts/" + newStaffId + "/identity",
                "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(
                        "mutationId", UUID.randomUUID().toString(), "expectedRevision", rev,
                        "identity", Map.of("fullName", "Fictional ARC11 Updated", "dateOfBirth", "1991-02-03",
                                "documentType", "PASSPORT", "issuingCountry", "MY",
                                "documentNumber", "ARC11-" + UUID.randomUUID(), "expirationDate", "2031-05-06")), true);
        assertThat(editIdentity.statusCode()).isEqualTo(200);
        rev = mapper.readTree(editIdentity.body()).path("revision").asLong();

        var disabled = send("POST", "/api/v1/staff/accounts/" + newStaffId + "/status",
                "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(
                        "mutationId", UUID.randomUUID().toString(), "expectedRevision", rev,
                        "confirmedStaffId", newStaffId, "state", "DISABLED", "reason", "Fictional check"), true);
        assertThat(disabled.statusCode()).isEqualTo(200);
        rev = mapper.readTree(disabled.body()).path("revision").asLong();

        var reactivated = send("POST", "/api/v1/staff/accounts/" + newStaffId + "/status",
                "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(
                        "mutationId", UUID.randomUUID().toString(), "expectedRevision", rev,
                        "confirmedStaffId", newStaffId, "state", "PENDING_ACTIVATION", "accessReviewed", true), true);
        assertThat(reactivated.statusCode()).isEqualTo(200);
        rev = mapper.readTree(reactivated.body()).path("revision").asLong();

        var recovered = send("POST", "/api/v1/staff/accounts/" + newStaffId + "/recovery",
                "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(
                        "mutationId", UUID.randomUUID().toString(), "expectedRevision", rev,
                        "confirmedStaffId", newStaffId), true);
        assertThat(recovered.statusCode()).isEqualTo(200);
        String recoveredPass = mapper.readTree(recovered.body()).path("temporaryPassword").asString();

        // 3. Password change via MVC: commit failure sends no 204 and no Set-Cookie, then real success clears cookie.
        String newStaffTempCookie = loginStaffWithPassword(newStaffId, recoveredPass);
        String newStaffCsrf = staffCsrf(newStaffTempCookie);
        failNextCommit();
        try {
            var failedPw = send("POST", "/api/v1/staff/auth/password", "STAFF_SESSION=" + newStaffTempCookie,
                    newStaffCsrf, Map.of("temporaryPassword", recoveredPass,
                            "newPassword", REPLACEMENT_PASSWORD, "confirmPassword", REPLACEMENT_PASSWORD), true);
            assertError(failedPw, 503, "SERVICE_UNAVAILABLE");
            assertThat(failedPw.headers().firstValue("set-cookie")).isEmpty();
            String requestId = failedPw.headers().firstValue("x-request-id").orElseThrow();
            var lines = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId)).toList();
            assertThat(lines).hasSize(1);
            assertThat(lines.getFirst()).contains("route=/api/v1/staff/auth/password");
        } finally {
            reset(transactionManager);
        }
        var changedPw = send("POST", "/api/v1/staff/auth/password", "STAFF_SESSION=" + newStaffTempCookie,
                newStaffCsrf, Map.of("temporaryPassword", recoveredPass,
                        "newPassword", REPLACEMENT_PASSWORD, "confirmPassword", REPLACEMENT_PASSWORD), true);
        assertThat(changedPw.statusCode()).isEqualTo(204);
        assertThat(changedPw.headers().firstValue("set-cookie").orElse(""))
                .startsWith("STAFF_SESSION=;").contains("Max-Age=0");
        assertError(send("GET", "/api/v1/staff/auth/session", "STAFF_SESSION=" + newStaffTempCookie, null, null, true),
                401, "AUTHENTICATION_REQUIRED");

        // 4. Activity venues, roles CRUD + preview, single + bulk assignments, and audit events.
        var activityVenues = send("GET", "/api/v1/staff/activity/venues", "STAFF_SESSION=" + adminCookie, null, null, true);
        assertThat(activityVenues.statusCode()).isEqualTo(200);
        assertThat(activityVenues.body()).contains(activityVenueId.toString());

        assertThat(send("GET", "/api/v1/staff/roles", "STAFF_SESSION=" + adminCookie, null, null, true)
                .statusCode()).isEqualTo(200);
        var createdRole = send("POST", "/api/v1/staff/roles", "STAFF_SESSION=" + adminCookie, adminCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "venueType", "RESTAURANT",
                        "name", "ARC12 Role " + UUID.randomUUID(), "permissions", List.of("dining.menus.manage")), true);
        assertThat(createdRole.statusCode()).isEqualTo(201);
        String roleId = mapper.readTree(createdRole.body()).path("id").asString();

        var singleAssign = send("PUT", "/api/v1/staff/accounts/" + newStaffId + "/assignments/RESTAURANT/" + restaurantId,
                "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(
                        "mutationId", UUID.randomUUID().toString(), "expectedAssignmentRevision", 0, "roleId", roleId), true);
        assertThat(singleAssign.statusCode()).isEqualTo(200);

        var preview = send("POST", "/api/v1/staff/roles/" + roleId + "/preview",
                "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(
                        "name", "ARC12 Renamed " + UUID.randomUUID(), "permissions", List.of("dining.sessions.manage")), true);
        assertThat(preview.statusCode()).isEqualTo(200);
        JsonNode previewJson = mapper.readTree(preview.body());
        assertThat(previewJson.path("affected")).hasSize(1);
        var roleChangeBody = Map.of(
                "mutationId", UUID.randomUUID().toString(),
                "expectedRevision", previewJson.path("revision").asLong(),
                "confirmed", true,
                "name", "ARC12 Renamed " + UUID.randomUUID(),
                "permissions", List.of("dining.sessions.manage"),
                "impactToken", previewJson.path("impactToken").asString());
        // Mismatched name vs preview produces 409 PREVIEW_STALE.
        assertError(send("PUT", "/api/v1/staff/roles/" + roleId, "STAFF_SESSION=" + adminCookie, adminCsrf,
                roleChangeBody, true), 409, "PREVIEW_STALE");

        String finalRoleName = "ARC12 Final " + UUID.randomUUID();
        var freshPreview = mapper.readTree(send("POST", "/api/v1/staff/roles/" + roleId + "/preview",
                "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(
                        "name", finalRoleName, "permissions", List.of("dining.sessions.manage")), true).body());
        var updatedRole = send("PUT", "/api/v1/staff/roles/" + roleId, "STAFF_SESSION=" + adminCookie, adminCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", freshPreview.path("revision").asLong(),
                        "confirmed", true, "name", finalRoleName, "permissions", List.of("dining.sessions.manage"),
                        "impactToken", freshPreview.path("impactToken").asString()), true);
        assertThat(updatedRole.statusCode()).isEqualTo(200);

        var assignmentsRead = send("GET", "/api/v1/staff/accounts/" + newStaffId + "/assignments",
                "STAFF_SESSION=" + adminCookie, null, null, true);
        assertThat(assignmentsRead.statusCode()).isEqualTo(200);
        long assignRev = mapper.readTree(assignmentsRead.body()).path("assignmentRevision").asLong();

        var bulkClear = send("PUT", "/api/v1/staff/accounts/" + newStaffId + "/assignments",
                "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(
                        "mutationId", UUID.randomUUID().toString(), "expectedAssignmentRevision", assignRev,
                        "assignments", List.of()), true);
        assertThat(bulkClear.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(bulkClear.body()).path("items")).isEmpty();

        var deletedRole = send("POST", "/api/v1/staff/roles/" + roleId + "/delete",
                "STAFF_SESSION=" + adminCookie, adminCsrf, Map.of(
                        "mutationId", UUID.randomUUID().toString(),
                        "expectedRevision", mapper.readTree(updatedRole.body()).path("revision").asLong(),
                        "confirmed", true), true);
        assertThat(deletedRole.statusCode()).isEqualTo(204);

        var auditRead = send("GET", "/api/v1/staff/audit/events?limit=5", "STAFF_SESSION=" + adminCookie, null, null, true);
        assertThat(auditRead.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(auditRead.body()).path("items")).isNotEmpty();

        // 5. Commit failure on account creation rolls back row and session renewal with one sanitized log line.
        int accountsBefore = jdbc.queryForObject("SELECT count(*) FROM staff_account", Integer.class);
        long renewalBefore = databaseTime() - 60_000;
        setStaffLastAction(adminCookie, renewalBefore);
        failNextCommit();
        try {
            var failedCreate = send("POST", "/api/v1/staff/accounts", "STAFF_SESSION=" + adminCookie, adminCsrf,
                    Map.of("mutationId", UUID.randomUUID().toString(), "identity", Map.of(
                            "fullName", "Fictional Rolled Back", "dateOfBirth", "1991-02-03", "documentType", "PASSPORT",
                            "issuingCountry", "MY", "documentNumber", "RB-" + UUID.randomUUID(), "expirationDate", "2031-05-06")), true);
            assertError(failedCreate, 503, "SERVICE_UNAVAILABLE");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_account", Integer.class)).isEqualTo(accountsBefore);
            assertThat(staffLastAction(adminCookie)).isEqualTo(renewalBefore);
            String requestId = failedCreate.headers().firstValue("x-request-id").orElseThrow();
            var lines = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId)).toList();
            assertThat(lines).hasSize(1);
            assertThat(lines.getFirst()).contains("route=/api/v1/staff/accounts").doesNotContain("Rolled Back");
        } finally {
            reset(transactionManager);
        }

        // 6. Expired and revoked sessions rejected on MVC routes.
        String expiringCookie = loginStaff(adminStaffId);
        setStaffLastAction(expiringCookie, databaseTime() - 1_800_001);
        assertError(send("GET", "/api/v1/staff/audit/events", "STAFF_SESSION=" + expiringCookie, null, null, true),
                401, "AUTHENTICATION_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE session_id = ?",
                Integer.class, expiringCookie)).isZero();

        logoutStaff(adminCookie);
        assertError(send("GET", "/api/v1/staff/accounts", "STAFF_SESSION=" + adminCookie, null, null, true),
                401, "AUTHENTICATION_REQUIRED");

        // 7. OpenAPI still covers every migrated route.
        var openApi = mapper.readTree(send("GET", "/api/v1/staff/openapi", null, null, null, true).body()).path("paths");
        for (String path : List.of("/api/v1/staff/auth/password", "/api/v1/staff/accounts",
                "/api/v1/staff/accounts/search", "/api/v1/staff/accounts/{staffId}",
                "/api/v1/staff/accounts/{staffId}/identity-history", "/api/v1/staff/accounts/{staffId}/identity",
                "/api/v1/staff/accounts/{staffId}/status", "/api/v1/staff/accounts/{staffId}/recovery",
                "/api/v1/staff/roles", "/api/v1/staff/roles/{roleId}/preview", "/api/v1/staff/roles/{roleId}/assignments", "/api/v1/staff/roles/{roleId}",
                "/api/v1/staff/roles/{roleId}/delete", "/api/v1/staff/accounts/{staffId}/assignments",
                "/api/v1/staff/accounts/{staffId}/assignments/{venueType}/{venueId}",
                "/api/v1/staff/activity/venues", "/api/v1/staff/audit/events")) {
            assertThat(openApi.has(path)).as("OpenAPI missing %s", path).isTrue();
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

    private String createStaff(boolean allAdmin, boolean temporary) throws Exception {
        var ids = new LinkedHashMap<String, Object>();
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            var row = jdbc.queryForMap(
                    "INSERT INTO staff_account(state, activated_at) VALUES ('ACTIVE', clock_timestamp()) RETURNING id, staff_id");
            UUID id = (UUID) row.get("id");
            String staffId = (String) row.get("staff_id");
            jdbc.update("""
                    INSERT INTO staff_credential(staff_account_id, password_hash, kind, expires_at)
                    VALUES (?, ?, ?, CASE WHEN ? THEN clock_timestamp() + interval '1 hour' ELSE NULL END)
                    """, id, encoder.encode(STAFF_PASSWORD), temporary ? "TEMPORARY" : "PERMANENT", temporary);
            if (allAdmin) {
                for (String perm : List.of("staff.accounts.manage", "staff.roles.manage",
                        "staff.assignments.manage", "audit.read")) {
                    jdbc.update("INSERT INTO staff_admin_permission(staff_account_id, permission) VALUES (?, ?)", id, perm);
                }
            }
            ids.put("id", id);
            ids.put("staffId", staffId);
        });
        try (var connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            StaffFixtureSupport.completeNamed(connection, (UUID) ids.get("id"), (String) ids.get("staffId"),
                    "Fictional ARC11 User " + ids.get("staffId"), false);
            connection.commit();
        }
        return (String) ids.get("staffId");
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

    private String loginStaff(String staffId) throws Exception {
        return loginStaffWithPassword(staffId, STAFF_PASSWORD);
    }

    private String loginStaffWithPassword(String staffId, String password) throws Exception {
        var csrfRes = send("GET", "/api/v1/staff/auth/csrf", null, null, null, true);
        String anonCookie = cookieValue(csrfRes, "STAFF_SESSION");
        String csrf = mapper.readTree(csrfRes.body()).path("token").asString();
        var login = send("POST", "/api/v1/staff/auth/login", "STAFF_SESSION=" + anonCookie, csrf,
                Map.of("staffId", staffId, "password", password), true);
        assertThat(login.statusCode()).as(login.body()).isEqualTo(200);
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
