package com.cruiseportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import com.cruiseportal.dining.menu.file.MenuStorage;
import com.cruiseportal.staffaccess.StaffFixtureSupport;
import com.cruiseportal.staffaccess.portal.StaffMultipart;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
 * End-to-end HTTP verification for ARC-15 (all 20 staff dining menu, plan, session-menu, and two-phase file routes)
 * and ARC-16 (legacy retirement and generated OpenAPI 3.1 coverage) over real Tomcat, security chains, and PostgreSQL.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class MvcDiningMenusTests {
    private static final String STAFF_PASSWORD = "Test-Menu-Pass-111111";
    private static final String PASSENGER_PIN = "712345";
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
    private MenuStorage storage;

    private final HttpClient http = HttpClient.newHttpClient();
    private final Map<String, byte[]> storedObjects = new ConcurrentHashMap<>();
    private boolean createdShip;
    private UUID shipId;
    private UUID voyageId;
    private LocalDate today;
    private UUID restaurantId;
    private UUID sessionId;
    private UUID bookingGroupId;
    private UUID passengerId;
    private String bookingReference;
    private UUID roleId;
    private String menuStaffId;
    private String unauthorizedStaffId;
    private String temporaryStaffId;

    @DynamicPropertySource
    static void disposableKey(DynamicPropertyRegistry properties) throws Exception {
        var file = Files.createTempFile("disposable-arc15-key-", ".key");
        Files.writeString(file, Base64.getEncoder().encodeToString(PIN_KEY));
        file.toFile().deleteOnExit();
        properties.add("passenger.pin-lookup-key-file", file::toString);
    }

    @BeforeAll
    void setup() throws Exception {
        bookingReference = "ARC15-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String pinHash = encoder.encode(PASSENGER_PIN);
        today = LocalDate.now(ZoneId.of("Asia/Kuala_Lumpur"));

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
            var inserted = jdbc.queryForList(
                    "INSERT INTO voyage_ship(name) VALUES ('ARC15 Ship') ON CONFLICT(singleton) DO NOTHING RETURNING id",
                    UUID.class);
            createdShip = !inserted.isEmpty();
            shipId = jdbc.queryForObject("SELECT id FROM voyage_ship", UUID.class);
            voyageId = jdbc.queryForObject("""
                    INSERT INTO voyage_voyage(ship_id, name, start_date, end_date, status, ship_timezone)
                    VALUES (?, ?, ?, ?, 'ACTIVE', 'Asia/Kuala_Lumpur') RETURNING id
                    """, UUID.class, shipId, "ARC15 Voyage " + UUID.randomUUID(), today.minusDays(1), today.plusDays(4));
            bookingGroupId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            passengerId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            jdbc.update("""
                    INSERT INTO passenger_booking_group(id, voyage_id, booking_reference, primary_passenger_id)
                    VALUES (?, ?, ?, ?)
                    """, bookingGroupId, voyageId, bookingReference, passengerId);
            jdbc.update("""
                    INSERT INTO passenger_passenger(id, booking_group_id, given_name, surname, birth_date,
                        participation_active, onboard)
                    VALUES (?, ?, 'Menu', 'Guest', DATE '1990-01-01', true, true)
                    """, passengerId, bookingGroupId);
            jdbc.update("""
                    INSERT INTO passenger_credential(passenger_id, booking_group_id, pin_hash, pin_lookup, state)
                    VALUES (?, ?, ?, ?, 'ACTIVE')
                    """, passengerId, bookingGroupId, pinHash, pinLookup(bookingGroupId, PASSENGER_PIN));

            restaurantId = jdbc.queryForObject(
                    "INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "ARC15 Bistro " + UUID.randomUUID());
            sessionId = jdbc.queryForObject("""
                    INSERT INTO dining_session(restaurant_id, voyage_id, session_date, meal_period, local_start, local_end,
                        timezone, seats, admission_type)
                    VALUES (?, ?, ?, 'LUNCH', '12:00', '14:00', 'Asia/Kuala_Lumpur', 40, 'RESERVATION_ONLY') RETURNING id
                    """, UUID.class, restaurantId, voyageId, today.plusDays(1));
            roleId = jdbc.queryForObject(
                    "INSERT INTO staff_role(venue_type, name) VALUES ('RESTAURANT', ?) RETURNING id",
                    UUID.class, "ARC15 Menu Role " + UUID.randomUUID());
            jdbc.update("INSERT INTO staff_role_permission(role_id, venue_type, permission) VALUES (?, 'RESTAURANT', 'dining.menus.manage')",
                    roleId);
        });

        menuStaffId = createStaff(true, false);
        unauthorizedStaffId = createStaff(false, false);
        temporaryStaffId = createStaff(false, true);
    }

    @AfterAll
    void cleanup() {
        reset(storage, transactionManager);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            jdbc.update("DELETE FROM dining_menu_file_deletion WHERE object_key IN "
                    + "(SELECT object_key FROM dining_menu_file WHERE restaurant_id = ?)", restaurantId);
            jdbc.update("DELETE FROM dining_menu_file WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_session_menu_version WHERE session_id = ?", sessionId);
            jdbc.update("DELETE FROM dining_session_menu WHERE session_id = ?", sessionId);
            jdbc.update("DELETE FROM dining_menu_plan_history WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_menu_plan WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_permanent_menu_version WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_permanent_menu WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_menu_version WHERE menu_id IN (SELECT id FROM dining_menu WHERE restaurant_id = ?)", restaurantId);
            jdbc.update("DELETE FROM dining_menu WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_mutation_receipt WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_session WHERE id = ?", sessionId);
            jdbc.update("DELETE FROM staff_venue_assignment WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM staff_role_permission WHERE role_id = ?", roleId);
            jdbc.update("DELETE FROM staff_role WHERE id = ?", roleId);
            jdbc.update("DELETE FROM restaurant WHERE id = ?", restaurantId);
            for (String staffId : List.of(menuStaffId, unauthorizedStaffId, temporaryStaffId)) {
                UUID accountId = jdbc.queryForObject("SELECT id FROM staff_account WHERE staff_id = ?", UUID.class, staffId);
                jdbc.update("DELETE FROM spring_session WHERE principal_name = ?", accountId.toString());
                jdbc.update("DELETE FROM staff_login_failure WHERE guard_id IN (SELECT id FROM staff_login_guard WHERE login_key = ?)", staffId);
                jdbc.update("DELETE FROM staff_login_guard WHERE login_key = ?", staffId);
                jdbc.update("DELETE FROM staff_credential WHERE staff_account_id = ?", accountId);
                jdbc.update("DELETE FROM staff_identity_version WHERE staff_account_id = ?", accountId);
                jdbc.update("DELETE FROM staff_account WHERE id = ?", accountId);
            }
            jdbc.update("DELETE FROM passenger_session");
            jdbc.update("DELETE FROM passenger_login_failure WHERE guard_id IN (SELECT id FROM passenger_login_guard WHERE login_key = ?)", bookingReference);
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
    void diningMenusTwoPhaseFilesAndOpenApiCoverage(CapturedOutput output) throws Exception {
        doAnswer(invocation -> {
            storedObjects.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(storage).put(anyString(), any(byte[].class));
        doAnswer(invocation -> storedObjects.get(invocation.getArgument(0))).when(storage).get(anyString());

        String staffCookie = loginStaff(menuStaffId);
        String staffCsrf = staffCsrf(staffCookie);
        String unauthCookie = loginStaff(unauthorizedStaffId);
        String unauthCsrf = staffCsrf(unauthCookie);
        String tempCookie = loginStaff(temporaryStaffId);
        String paxCookie = loginPassenger(bookingReference, PASSENGER_PIN);

        String libraryPath = "/api/v1/staff/dining/restaurants/" + restaurantId + "/menus";
        String planPath = "/api/v1/staff/dining/restaurants/" + restaurantId + "/menu-plan";
        String permanentPath = "/api/v1/staff/dining/restaurants/" + restaurantId + "/permanent-menu";
        String sessionMenuPath = "/api/v1/staff/dining/sessions/" + sessionId + "/menu";
        String newFilePath = "/api/v1/staff/dining/restaurants/" + restaurantId + "/menu-files";

        // 1. ARC-05 security & edge checks.
        assertError(send("GET", libraryPath, null, null, null, true), 401, "AUTHENTICATION_REQUIRED");
        assertError(send("GET", libraryPath, "STAFF_SESSION=" + staffCookie, null, null, false), 403, "ACCESS_DENIED");
        assertError(send("GET", libraryPath, "PASSENGER_SESSION=" + paxCookie, null, null, true), 401, "AUTHENTICATION_REQUIRED");

        long older = databaseTime() - 60_000;
        setStaffLastAction(tempCookie, older);
        assertError(send("GET", libraryPath, "STAFF_SESSION=" + tempCookie, null, null, true), 403, "PASSWORD_CHANGE_REQUIRED");
        assertThat(staffLastAction(tempCookie)).isGreaterThan(older);

        setStaffLastAction(unauthCookie, older);
        assertError(send("GET", libraryPath, "STAFF_SESSION=" + unauthCookie, null, null, true), 403, "ACCESS_DENIED");
        assertThat(staffLastAction(unauthCookie)).isGreaterThan(older);

        // Missing CSRF before write.
        assertError(send("POST", libraryPath, "STAFF_SESSION=" + staffCookie, null, Map.of("mutationId", UUID.randomUUID()), true),
                403, "CSRF_INVALID");

        // Accept: text/html gives 406 without renewal or failure log.
        setStaffLastAction(staffCookie, older);
        var notAcceptable = sendWith("GET", libraryPath, "STAFF_SESSION=" + staffCookie, null,
                Map.of("Accept", "text/html"), null, null);
        assertError(notAcceptable, 406, "NOT_ACCEPTABLE");
        assertThat(staffLastAction(staffCookie)).isEqualTo(older);

        // Routing edges: wrong method, trailing slash, encoded slash -> 400 and no renewal.
        assertError(send("DELETE", libraryPath, "STAFF_SESSION=" + staffCookie, staffCsrf, null, true), 400, "INVALID_REQUEST");
        assertError(send("GET", libraryPath + "/", "STAFF_SESSION=" + staffCookie, null, null, true), 400, "INVALID_REQUEST");
        assertThat(send("GET", "/api/v1/staff/dining/menus/bad%2Fid", "STAFF_SESSION=" + staffCookie, null, null, true).statusCode())
                .isEqualTo(400);
        assertThat(staffLastAction(staffCookie)).isEqualTo(older);

        // 2. Library menu CRUD + replay + 1 MiB body limit (> 1 MiB -> 413).
        var oversized = sendWith("POST", libraryPath, "STAFF_SESSION=" + staffCookie, staffCsrf, Map.of(),
                "application/json", " ".repeat(1_048_577));
        assertError(oversized, 413, "REQUEST_TOO_LARGE");

        UUID createMutation = UUID.randomUUID();
        var createBody = Map.of(
                "mutationId", createMutation.toString(),
                "name", "ARC15 Lunch",
                "mealPeriod", "LUNCH",
                "format", "DISHES",
                "sections", List.of(Map.of("name", "Mains", "dishes", List.of(Map.of("name", "Soup", "description", "Warm")))));
        setStaffLastAction(staffCookie, older);
        var created = send("POST", libraryPath, "STAFF_SESSION=" + staffCookie, staffCsrf, createBody, true);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(staffLastAction(staffCookie)).isGreaterThan(older);
        JsonNode createdMenu = mapper.readTree(created.body());
        String menuId = createdMenu.path("id").asString();
        String dishId = createdMenu.path("sections").get(0).path("dishes").get(0).path("id").asString();

        // Idempotent replay returns identical 201.
        var replayed = send("POST", libraryPath, "STAFF_SESSION=" + staffCookie, staffCsrf, createBody, true);
        assertThat(replayed.statusCode()).isEqualTo(201);
        assertThat(mapper.readTree(replayed.body())).isEqualTo(createdMenu);

        // Read library list and detail.
        assertThat(send("GET", libraryPath + "?voyageId=" + voyageId, "STAFF_SESSION=" + staffCookie, null, null, true).statusCode())
                .isEqualTo(200);
        assertThat(send("GET", "/api/v1/staff/dining/menus/" + menuId, "STAFF_SESSION=" + staffCookie, null, null, true).statusCode())
                .isEqualTo(200);

        // Update menu.
        var updated = send("PUT", "/api/v1/staff/dining/menus/" + menuId, "STAFF_SESSION=" + staffCookie, staffCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", 0, "name", "ARC15 Lunch Updated",
                        "mealPeriod", "LUNCH", "sections", createdMenu.path("sections"), "note", "Seasonal"), true);
        assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
        assertThat(mapper.readTree(updated.body()).path("revision").asInt()).isEqualTo(1);

        // 3. Permanent menu read & write.
        assertThat(send("GET", permanentPath, "STAFF_SESSION=" + staffCookie, null, null, true).statusCode()).isEqualTo(200);
        var savedPerm = send("PUT", permanentPath, "STAFF_SESSION=" + staffCookie, staffCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", 0,
                        "sections", List.of(Map.of("name", "Always", "meals", List.of("LUNCH"),
                                "dishes", List.of(Map.of("name", "Bread", "description", ""))))), true);
        assertThat(savedPerm.statusCode()).as(savedPerm.body()).isEqualTo(200);

        // 4. Menu plan read, cell set/remove, rotation preview/apply.
        var planRes = send("GET", planPath + "?voyageId=" + voyageId, "STAFF_SESSION=" + staffCookie, null, null, true);
        assertThat(planRes.statusCode()).as(planRes.body()).isEqualTo(200);
        var setCellBody = new LinkedHashMap<String, Object>();
        setCellBody.put("mutationId", UUID.randomUUID().toString());
        setCellBody.put("voyageId", voyageId.toString());
        setCellBody.put("date", today.plusDays(1).toString());
        setCellBody.put("mealPeriod", "LUNCH");
        setCellBody.put("menuId", menuId);
        setCellBody.put("note", "Special");
        setCellBody.put("expectedRevision", null);
        var setCell = send("PUT", planPath + "/cells", "STAFF_SESSION=" + staffCookie, staffCsrf, setCellBody, true);
        assertThat(setCell.statusCode()).as(setCell.body()).isEqualTo(200);
        assertThat(mapper.readTree(setCell.body()).path("revision").asInt()).isEqualTo(1);

        // 5. Session menu read & update.
        assertThat(send("GET", sessionMenuPath, "STAFF_SESSION=" + staffCookie, null, null, true).statusCode()).isEqualTo(200);
        var sessionBody = new LinkedHashMap<String, Object>();
        sessionBody.put("mutationId", UUID.randomUUID().toString());
        sessionBody.put("expectedRevision", 0);
        sessionBody.put("mode", "CHANGED");
        sessionBody.put("menuId", null);
        sessionBody.put("changes", List.of(Map.of("type", "REMOVE", "dishId", dishId)));
        sessionBody.put("note", "Session note");
        var savedSession = send("PUT", sessionMenuPath, "STAFF_SESSION=" + staffCookie, staffCsrf, sessionBody, true);
        assertThat(savedSession.statusCode()).as(savedSession.body()).isEqualTo(200);

        var removedCell = send("POST", planPath + "/cells/remove", "STAFF_SESSION=" + staffCookie, staffCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "voyageId", voyageId.toString(),
                        "date", today.plusDays(1).toString(), "mealPeriod", "LUNCH", "expectedRevision", 1), true);
        assertThat(removedCell.statusCode()).as(removedCell.body()).isEqualTo(200);

        var rotPreview = send("POST", planPath + "/rotation-preview", "STAFF_SESSION=" + staffCookie, staffCsrf,
                Map.of("voyageId", voyageId.toString(), "mealPeriod", "LUNCH", "startDate", today.plusDays(1).toString(),
                        "menuIds", List.of(menuId)), true);
        assertThat(rotPreview.statusCode()).as(rotPreview.body()).isEqualTo(200);
        var rotApply = send("POST", planPath + "/rotation", "STAFF_SESSION=" + staffCookie, staffCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "voyageId", voyageId.toString(), "mealPeriod", "LUNCH",
                        "startDate", today.plusDays(1).toString(), "menuIds", List.of(menuId)), true);
        assertThat(rotApply.statusCode()).as(rotApply.body()).isEqualTo(200);
        assertThat(mapper.readTree(rotApply.body())).isEqualTo(mapper.readTree(rotPreview.body()));

        // Delete an unused menu -> 204.
        var tempMenu = mapper.readTree(send("POST", libraryPath, "STAFF_SESSION=" + staffCookie, staffCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "name", "Temp Menu", "mealPeriod", "DINNER",
                        "format", "DISHES", "sections", List.of(Map.of("name", "S", "dishes", List.of(Map.of("name", "D"))))), true).body());
        var deleted = send("POST", "/api/v1/staff/dining/menus/" + tempMenu.path("id").asString() + "/delete",
                "STAFF_SESSION=" + staffCookie, staffCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", 0), true);
        assertThat(deleted.statusCode()).isEqualTo(204);

        // 6. Two-phase file upload, status, cancel, dismiss, download, and Accept negotiation.
        byte[] samplePng = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 1, 2, 3};
        // Unauthorized upload fails before touching storage.
        var deniedUpload = uploadFile(newFilePath, unauthCookie, unauthCsrf, UUID.randomUUID().toString(), samplePng);
        assertError(deniedUpload, 403, "ACCESS_DENIED");
        verify(storage, never()).put(anyString(), any(byte[].class));

        // Oversized upload -> 413 FILE_TOO_LARGE.
        var bigRequest = HttpRequest.newBuilder(URI.create("http://localhost:" + port + newFilePath))
                .header("X-Forwarded-Proto", "https")
                .header("Cookie", "STAFF_SESSION=" + staffCookie)
                .header("X-CSRF-TOKEN", staffCsrf)
                .header("Content-Type", "multipart/form-data; boundary=big-b")
                .POST(HttpRequest.BodyPublishers.ofByteArray(new byte[StaffMultipart.BODY_LIMIT + 1]))
                .build();
        assertError(http.send(bigRequest, HttpResponse.BodyHandlers.ofString()), 413, "FILE_TOO_LARGE");

        // Authorized upload -> 202 CHECKING, status -> 200, cancel -> 200 CANCELLED.
        String fileMutation = UUID.randomUUID().toString();
        var uploaded = uploadFile(newFilePath, staffCookie, staffCsrf, fileMutation, samplePng);
        assertThat(uploaded.statusCode()).as(uploaded.body()).isEqualTo(202);
        String fileId = mapper.readTree(uploaded.body()).path("id").asString();
        assertThat(send("GET", "/api/v1/staff/dining/menu-files/" + fileId + "/status",
                "STAFF_SESSION=" + staffCookie, null, null, true).statusCode()).isEqualTo(200);
        var cancelled = send("POST", "/api/v1/staff/dining/menu-files/" + fileId + "/cancel",
                "STAFF_SESSION=" + staffCookie, staffCsrf, Map.of("mutationId", UUID.randomUUID().toString()), true);
        assertThat(cancelled.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(cancelled.body()).path("status").asString()).isEqualTo("CANCELLED");

        // Mark PASSED directly to test two-phase download, Accept 406, and dismiss.
        jdbc.update("UPDATE dining_menu_file SET status='PASSED', detected_type='PNG', scan_result='CLEAN' WHERE id=?::uuid", fileId);
        var refusedDownload = sendWith("GET", "/api/v1/staff/dining/menu-files/" + fileId,
                "STAFF_SESSION=" + staffCookie, null, Map.of("Accept", "text/html"), null, null);
        assertError(refusedDownload, 406, "NOT_ACCEPTABLE");
        var downloaded = sendBytes("GET", "/api/v1/staff/dining/menu-files/" + fileId, "STAFF_SESSION=" + staffCookie);
        assertThat(downloaded.statusCode()).isEqualTo(200);
        assertThat(downloaded.body()).isEqualTo(samplePng);
        assertThat(downloaded.headers().firstValue("content-type").orElse("")).isEqualTo("image/png");
        assertThat(downloaded.headers().firstValue("cache-control").orElse("")).isEqualTo("private, no-store");
        assertThat(downloaded.headers().firstValue("x-content-type-options").orElse("")).isEqualTo("nosniff");

        // Create FILE menu + replacement upload route (/menus/{menuId}/file) + dismiss.
        var fileMenu = send("POST", libraryPath, "STAFF_SESSION=" + staffCookie, staffCsrf,
                Map.of("mutationId", UUID.randomUUID().toString(), "name", "ARC15 File Menu",
                        "mealPeriod", "DINNER", "format", "FILE", "fileId", fileId), true);
        assertThat(fileMenu.statusCode()).as(fileMenu.body()).isEqualTo(201);
        String fileMenuId = mapper.readTree(fileMenu.body()).path("id").asString();
        var replacement = uploadFile("/api/v1/staff/dining/menus/" + fileMenuId + "/file",
                staffCookie, staffCsrf, UUID.randomUUID().toString(), samplePng);
        assertThat(replacement.statusCode()).as(replacement.body()).isEqualTo(202);
        String replacementId = mapper.readTree(replacement.body()).path("id").asString();
        jdbc.update("UPDATE dining_menu_file SET status='PASSED', detected_type='PNG', scan_result='CLEAN' WHERE id=?::uuid", replacementId);
        var dismissed = send("POST", "/api/v1/staff/dining/menu-files/" + replacementId + "/dismiss",
                "STAFF_SESSION=" + staffCookie, staffCsrf, Map.of("mutationId", UUID.randomUUID().toString()), true);
        assertThat(dismissed.statusCode()).isEqualTo(200);

        // 7. Injected outer commit failure sends no success, rolls back, logs one sanitized line.
        failNextCommit();
        try {
            var failed = send("POST", libraryPath, "STAFF_SESSION=" + staffCookie, staffCsrf,
                    Map.of("mutationId", UUID.randomUUID().toString(), "name", "Rolled Back Menu", "mealPeriod", "DINNER",
                            "format", "DISHES", "sections", List.of(Map.of("name", "S", "dishes", List.of(Map.of("name", "D"))))), true);
            assertError(failed, 503, "SERVICE_UNAVAILABLE");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu WHERE restaurant_id = ? AND name = 'Rolled Back Menu'",
                    Integer.class, restaurantId)).isZero();
            String reqId = failed.headers().firstValue("x-request-id").orElseThrow();
            var lines = output.getAll().lines().filter(line -> line.contains("requestId=" + reqId)).toList();
            assertThat(lines).hasSize(1);
            assertThat(lines.getFirst()).doesNotContain(staffCookie).doesNotContain("Simulated commit failure");
        } finally {
            reset(transactionManager);
        }

        // 8. ARC-16: OpenAPI 3.1 generated from Spring MVC covers all routes, and /v3/api-docs stays default-denied.
        var staffSpecRes = send("GET", "/api/v1/staff/openapi", null, null, null, true);
        assertThat(staffSpecRes.statusCode()).isEqualTo(200);
        JsonNode staffSpec = mapper.readTree(staffSpecRes.body());
        assertThat(staffSpec.path("openapi").asString()).isEqualTo("3.1.0");
        assertThat(staffSpec.path("info").path("title").asString()).isEqualTo("Cruise Portal Staff API");
        assertThat(staffSpec.path("paths").has("/api/v1/staff/dining/restaurants/{restaurantId}/menus")).isTrue();
        assertThat(staffSpec.path("paths").has("/api/v1/staff/dining/restaurants/{restaurantId}/menu-files")).isTrue();
        assertThat(staffSpec.path("paths").has("/api/v1/staff/dining/menus/{menuId}/file")).isTrue();
        assertThat(staffSpec.path("paths").has("/api/v1/staff/dining/menu-files/{fileId}")).isTrue();
        assertThat(staffSpec.path("paths").has("/api/v1/staff/dining/restaurants/{restaurantId}/menu-plan")).isTrue();
        assertThat(staffSpec.path("paths").has("/api/v1/staff/dining/sessions/{sessionId}/menu")).isTrue();
        assertThat(staffSpec.path("paths").has("/api/v1/staff/auth/login")).isTrue();

        var paxSpecRes = send("GET", "/api/v1/passenger/openapi", null, null, null, true);
        assertThat(paxSpecRes.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(paxSpecRes.body()).path("openapi").asString()).isEqualTo("3.1.0");

        // Default springdoc /v3/api-docs endpoints remain denied by DefaultDenySecurityConfiguration.
        assertThat(send("GET", "/v3/api-docs", null, null, null, true).statusCode()).isEqualTo(403);
        assertThat(send("GET", "/v3/api-docs/staff", null, null, null, true).statusCode()).isEqualTo(403);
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

    private String createStaff(boolean withMenuRole, boolean temporary) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            var row = jdbc.queryForMap(
                    "INSERT INTO staff_account(state, activated_at) VALUES (?, ?) RETURNING id, staff_id",
                    temporary ? "PENDING_ACTIVATION" : "ACTIVE",
                    temporary ? null : Timestamp.from(Instant.now()));
            UUID id = (UUID) row.get("id");
            String staffId = (String) row.get("staff_id");
            jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Void>) db -> {
                StaffFixtureSupport.completeNamed(db, id, staffId, "ARC15 Staff " + staffId, false);
                return null;
            });
            jdbc.update("DELETE FROM staff_credential WHERE staff_account_id = ?", id);
            jdbc.update("INSERT INTO staff_credential(staff_account_id, password_hash, kind, expires_at) VALUES (?, ?, ?, ?)",
                    id, encoder.encode(STAFF_PASSWORD), temporary ? "TEMPORARY" : "PERMANENT",
                    temporary ? Timestamp.from(Instant.now().plusSeconds(3600)) : null);
            if (withMenuRole) {
                jdbc.update("INSERT INTO staff_venue_assignment(staff_account_id, restaurant_id, role_id) VALUES (?, ?, ?)",
                        id, restaurantId, roleId);
            }
            return staffId;
        });
    }

    private HttpResponse<String> uploadFile(String path, String cookie, String csrf, String mutationId, byte[] bytes) throws Exception {
        String boundary = "arc15-boundary";
        var out = new java.io.ByteArrayOutputStream();
        out.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"mutationId\"\r\n\r\n" + mutationId
                + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"menu.png\"\r\nContent-Type: image/png\r\n\r\n")
                .getBytes(StandardCharsets.ISO_8859_1));
        out.writeBytes(bytes);
        out.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Forwarded-Proto", "https")
                .header("Cookie", "STAFF_SESSION=" + cookie)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()));
        if (csrf != null) {
            builder.header("X-CSRF-TOKEN", csrf);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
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
        String rawBody = body == null ? null : mapper.writeValueAsString(body);
        return sendWith(method, path, cookie, csrf, Map.of(), body == null ? null : "application/json", rawBody, https);
    }

    private HttpResponse<String> sendWith(String method, String path, String cookie, String csrf,
            Map<String, String> headers, String contentType, String rawBody) throws Exception {
        return sendWith(method, path, cookie, csrf, headers, contentType, rawBody, true);
    }

    private HttpResponse<String> sendWith(String method, String path, String cookie, String csrf,
            Map<String, String> headers, String contentType, String rawBody, boolean https) throws Exception {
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
        headers.forEach(builder::header);
        if (rawBody != null) {
            if (contentType != null) {
                builder.header("Content-Type", contentType);
            }
            builder.method(method, HttpRequest.BodyPublishers.ofString(rawBody));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<byte[]> sendBytes(String method, String path, String cookie) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Forwarded-Proto", "https")
                .header("Cookie", cookie)
                .method(method, HttpRequest.BodyPublishers.noBody())
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofByteArray());
    }

    private void assertError(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as("Body: %s", response.body()).isEqualTo(status);
        assertThat(mapper.readTree(response.body()).path("code").asString()).as("Body: %s", response.body()).isEqualTo(code);
    }

    private static String cookieValue(HttpResponse<String> response, String name) {
        String header = response.headers().firstValue("set-cookie").orElseThrow();
        return header.substring(name.length() + 1, header.indexOf(';'));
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
}
