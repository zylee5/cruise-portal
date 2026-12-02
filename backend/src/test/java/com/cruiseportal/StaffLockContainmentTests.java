package com.cruiseportal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import com.cruiseportal.dining.menu.file.MenuStorage;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end HTTP and PostgreSQL verification for ARC-10 global staff lock containment:
 * object storage outside the staff lock, bounded lock waits returning 503 without starving passenger reads,
 * and entry page reads without a dining_session FOR UPDATE lock (Decision Q8).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "staff.lock.wait-timeout-ms=1000")
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class StaffLockContainmentTests {
    private static final String STAFF_PASSWORD = "Disposable-Lock-Pass-91";
    private static final String PASSENGER_PIN = "612346";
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

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoSpyBean
    private MenuStorage storage;

    private final HttpClient http = HttpClient.newHttpClient();
    private boolean createdShip;
    private UUID shipId;
    private UUID voyageId;
    private UUID bookingGroupId;
    private UUID passengerId;
    private String bookingReference;
    private UUID restaurantId;
    private UUID sessionId;
    private UUID menuFileId;
    private UUID menuFileObjectKey;
    private UUID staffAccountId;
    private UUID unauthorizedStaffAccountId;
    private UUID roleId;
    private String staffId;
    private String unauthorizedStaffId;

    @DynamicPropertySource
    static void disposableKey(DynamicPropertyRegistry properties) throws Exception {
        var file = Files.createTempFile("disposable-arc10-lock-", ".key");
        Files.writeString(file, Base64.getEncoder().encodeToString(PIN_KEY));
        file.toFile().deleteOnExit();
        properties.add("passenger.pin-lookup-key-file", file::toString);
    }

    @BeforeAll
    void setup() throws Exception {
        bookingReference = "LOCK-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String pinHash = encoder.encode(PASSENGER_PIN);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Kuala_Lumpur"));
        var nowUtc = jdbc.queryForObject("SELECT clock_timestamp() AT TIME ZONE 'UTC'", LocalDateTime.class);
        int offset = 12 - nowUtc.getHour();
        String zone = "Etc/GMT" + (offset == 0 ? "" : offset > 0 ? "-" + offset : "+" + -offset);
        var start = nowUtc.plusHours(offset).minusMinutes(5);
        menuFileObjectKey = UUID.randomUUID();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET CONSTRAINTS ALL DEFERRED");
            var inserted = jdbc.queryForList(
                    "INSERT INTO voyage_ship(name) VALUES ('Lock Ship') ON CONFLICT(singleton) DO NOTHING RETURNING id",
                    UUID.class);
            createdShip = !inserted.isEmpty();
            shipId = jdbc.queryForObject("SELECT id FROM voyage_ship", UUID.class);
            voyageId = jdbc.queryForObject("""
                    INSERT INTO voyage_voyage(ship_id, name, start_date, end_date, status, ship_timezone)
                    VALUES (?, ?, ?, ?, 'ACTIVE', 'Asia/Kuala_Lumpur') RETURNING id
                    """, UUID.class, shipId, "Lock Voyage " + UUID.randomUUID(), today.minusDays(1), today.plusDays(4));
            bookingGroupId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            passengerId = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
            jdbc.update("""
                    INSERT INTO passenger_booking_group(id, voyage_id, booking_reference, primary_passenger_id)
                    VALUES (?, ?, ?, ?)
                    """, bookingGroupId, voyageId, bookingReference, passengerId);
            jdbc.update("""
                    INSERT INTO passenger_passenger(id, booking_group_id, given_name, surname, birth_date,
                        participation_active, onboard)
                    VALUES (?, ?, 'Lock', 'Guest', DATE '1990-01-01', true, true)
                    """, passengerId, bookingGroupId);
            jdbc.update("""
                    INSERT INTO passenger_credential(passenger_id, booking_group_id, pin_hash, pin_lookup, state)
                    VALUES (?, ?, ?, ?, 'ACTIVE')
                    """, passengerId, bookingGroupId, pinHash, pinLookup(bookingGroupId, PASSENGER_PIN));

            restaurantId = jdbc.queryForObject(
                    "INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "Lock Bistro " + UUID.randomUUID());
            sessionId = jdbc.queryForObject("""
                    INSERT INTO dining_session(restaurant_id, voyage_id, session_date, meal_period, local_start, local_end,
                        timezone, seats, admission_type)
                    VALUES (?, ?, ?, 'DINNER', ?, ?, ?, 20, 'WALK_IN_ONLY') RETURNING id
                    """, UUID.class, restaurantId, voyageId, start.toLocalDate(), start.toLocalTime(),
                    start.plusMinutes(105).toLocalTime(), zone);

            jdbc.execute("SET LOCAL session_replication_role = replica");
            var staffRow = jdbc.queryForMap(
                    "INSERT INTO staff_account(state, activated_at) VALUES ('ACTIVE', clock_timestamp()) RETURNING id, staff_id");
            staffAccountId = (UUID) staffRow.get("id");
            staffId = (String) staffRow.get("staff_id");
            jdbc.update("INSERT INTO staff_credential(staff_account_id, password_hash, kind) VALUES (?, ?, 'PERMANENT')",
                    staffAccountId, encoder.encode(STAFF_PASSWORD));
            roleId = jdbc.queryForObject(
                    "INSERT INTO staff_role(venue_type, name) VALUES ('RESTAURANT', ?) RETURNING id",
                    UUID.class, "Lock Role " + UUID.randomUUID());
            jdbc.update("INSERT INTO staff_role_permission(role_id, venue_type, permission) VALUES (?, 'RESTAURANT', 'dining.menus.manage')", roleId);
            jdbc.update("INSERT INTO staff_role_permission(role_id, venue_type, permission) VALUES (?, 'RESTAURANT', 'dining.attendance.scan')", roleId);
            jdbc.update("INSERT INTO staff_venue_assignment(staff_account_id, restaurant_id, role_id) VALUES (?, ?, ?)",
                    staffAccountId, restaurantId, roleId);

            var unauthRow = jdbc.queryForMap(
                    "INSERT INTO staff_account(state, activated_at) VALUES ('ACTIVE', clock_timestamp()) RETURNING id, staff_id");
            unauthorizedStaffAccountId = (UUID) unauthRow.get("id");
            unauthorizedStaffId = (String) unauthRow.get("staff_id");
            jdbc.update("INSERT INTO staff_credential(staff_account_id, password_hash, kind) VALUES (?, ?, 'PERMANENT')",
                    unauthorizedStaffAccountId, encoder.encode(STAFF_PASSWORD));

            menuFileId = jdbc.queryForObject("""
                    INSERT INTO dining_menu_file(restaurant_id, object_key, status, detected_type, original_name, size_bytes,
                        sha256, actor, actor_staff_id)
                    VALUES (?, ?, 'PASSED', 'PNG', 'menu.png', 4, sha256('test'::bytea), ?, ?) RETURNING id
                    """, UUID.class, restaurantId, menuFileObjectKey, staffAccountId, staffId);
        });
    }

    @AfterAll
    void cleanup() {
        reset(storage);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            jdbc.update("DELETE FROM dining_menu_file_deletion WHERE object_key IN "
                    + "(SELECT object_key FROM dining_menu_file WHERE restaurant_id = ?)", restaurantId);
            jdbc.update("DELETE FROM dining_menu_file WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_mutation_receipt WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM dining_session WHERE id = ?", sessionId);
            jdbc.update("DELETE FROM staff_venue_assignment WHERE restaurant_id = ?", restaurantId);
            jdbc.update("DELETE FROM staff_role_permission WHERE role_id = ?", roleId);
            jdbc.update("DELETE FROM staff_role WHERE id = ?", roleId);
            jdbc.update("DELETE FROM restaurant WHERE id = ?", restaurantId);
            jdbc.update("DELETE FROM spring_session WHERE principal_name IN (?, ?)",
                    staffAccountId.toString(), unauthorizedStaffAccountId.toString());
            jdbc.update("DELETE FROM staff_login_failure WHERE guard_id IN "
                    + "(SELECT id FROM staff_login_guard WHERE login_key IN (?, ?))", staffId, unauthorizedStaffId);
            jdbc.update("DELETE FROM staff_login_guard WHERE login_key IN (?, ?)", staffId, unauthorizedStaffId);
            jdbc.update("DELETE FROM staff_credential WHERE staff_account_id IN (?, ?)",
                    staffAccountId, unauthorizedStaffAccountId);
            jdbc.update("DELETE FROM staff_account WHERE id IN (?, ?)", staffAccountId, unauthorizedStaffAccountId);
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
    void storageDelaysRunOutsideGlobalStaffLockAndPreserveUploadAndDownloadRules(CapturedOutput output) throws Exception {
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        HikariPoolMXBean pool = hikari.getHikariPoolMXBean();
        String uploaderCookie = loginStaff(staffId);
        String downloaderCookie = loginStaff(staffId);
        String observerCookie = loginStaff(staffId);
        String passengerCookie = loginPassenger(bookingReference, PASSENGER_PIN);
        String uploaderCsrf = staffCsrf(uploaderCookie);

        long older = databaseTime() - 60_000;
        setStaffLastAction(uploaderCookie, older);
        setStaffLastAction(downloaderCookie, older);

        var putEntered = new CountDownLatch(1);
        var getEntered = new CountDownLatch(1);
        var putTxActive = new AtomicBoolean(true);
        var getTxActive = new AtomicBoolean(true);
        byte[] downloadedBytes = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47};
        doAnswer(invocation -> {
            putTxActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            putEntered.countDown();
            Thread.sleep(10_000);
            return null;
        }).when(storage).put(anyString(), any(byte[].class));
        doAnswer(invocation -> {
            getTxActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            getEntered.countDown();
            Thread.sleep(10_000);
            return downloadedBytes;
        }).when(storage).get(anyString());

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var uploadFuture = executor.submit(() -> upload(restaurantId, uploaderCookie, uploaderCsrf));
            var downloadFuture = executor.submit(() -> sendBytes("GET", "/api/v1/staff/dining/menu-files/" + menuFileId,
                    "STAFF_SESSION=" + downloaderCookie, null, null));

            assertThat(putEntered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(getEntered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(putTxActive.get()).isFalse();
            assertThat(getTxActive.get()).isFalse();

            // Neither 10-second storage operation holds a pool connection or the global staff lock.
            int minActiveDuringStorage = Integer.MAX_VALUE;
            for (int sample = 0; sample < 5; sample++) {
                Thread.sleep(40);
                minActiveDuringStorage = Math.min(minActiveDuringStorage, pool.getActiveConnections());
            }
            assertThat(minActiveDuringStorage).isZero();

            long tStaff = System.nanoTime();
            var otherStaff = send("GET", "/api/v1/staff/auth/session", "STAFF_SESSION=" + observerCookie, null, null);
            var restaurants = send("GET", "/api/v1/staff/dining/restaurants", "STAFF_SESSION=" + observerCookie, null, null);
            long staffWaitMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tStaff);

            long tPax = System.nanoTime();
            var paxRes = send("GET", "/api/v1/passenger/me/itinerary", "PASSENGER_SESSION=" + passengerCookie, null, null);
            long paxWaitMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - tPax);

            assertThat(otherStaff.statusCode()).isEqualTo(200);
            assertThat(restaurants.statusCode()).isEqualTo(200);
            assertThat(paxRes.statusCode()).isEqualTo(200);
            assertThat(staffWaitMs).isLessThan(2_000);
            assertThat(paxWaitMs).isLessThan(2_000);
            assertThat(uploadFuture.isDone()).isFalse();
            assertThat(downloadFuture.isDone()).isFalse();

            var uploadRes = uploadFuture.get(15, TimeUnit.SECONDS);
            var downloadRes = downloadFuture.get(15, TimeUnit.SECONDS);

            assertThat(uploadRes.statusCode()).as(uploadRes.body()).isEqualTo(202);
            JsonNode uploaded = mapper.readTree(uploadRes.body());
            assertThat(uploaded.path("status").asString()).isEqualTo("CHECKING");
            UUID createdFileId = UUID.fromString(uploaded.path("id").asString());
            UUID createdKey = jdbc.queryForObject("SELECT object_key FROM dining_menu_file WHERE id=?", UUID.class, createdFileId);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_file_deletion WHERE object_key=?", Integer.class, createdKey))
                    .isZero();
            assertThat(staffLastAction(uploaderCookie)).isGreaterThan(older);

            assertThat(downloadRes.statusCode()).isEqualTo(200);
            assertThat(downloadRes.body()).isEqualTo(downloadedBytes);
            assertThat(downloadRes.headers().firstValue("cache-control").orElse("")).isEqualTo("private, no-store");
            assertThat(downloadRes.headers().firstValue("content-disposition").orElse("")).isEqualTo("inline; filename=\"menu.png\"");
            assertThat(downloadRes.headers().firstValue("x-content-type-options").orElse("")).isEqualTo("nosniff");
            assertThat(downloadRes.headers().firstValue("content-security-policy").orElse("")).isEqualTo("sandbox; default-src 'none'");
            assertThat(staffLastAction(downloaderCookie)).isGreaterThan(older);

            System.out.printf("AFTER S1+S2 (concurrent 10s storage.put + storage.get): upload=%d, download=%d, "
                            + "otherStaffWaitMs=%d, paxWaitMs=%d, poolActiveDuringStorage=%d%n",
                    uploadRes.statusCode(), downloadRes.statusCode(), staffWaitMs, paxWaitMs, minActiveDuringStorage);
        } finally {
            reset(storage);
        }

        // SEC-09: a second concurrent unattached CHECKING upload to the same restaurant returns 409 FILE_CHECK_RUNNING without staging S3 bytes.
        var concurrentUpload = upload(restaurantId, uploaderCookie, uploaderCsrf);
        assertThat(concurrentUpload.statusCode()).isEqualTo(409);
        assertThat(mapper.readTree(concurrentUpload.body()).path("code").asString()).isEqualTo("FILE_CHECK_RUNNING");
        verify(storage, never()).put(anyString(), any(byte[].class));

        // Clear the first CHECKING upload before exercising unauthorized and mid-upload revoked-session flows.
        jdbc.update("UPDATE dining_menu_file SET status='CANCELLED' WHERE restaurant_id=? AND status='CHECKING'", restaurantId);

        // Unauthorized upload fails in phase 1 and never touches storage (D-01-D-02).
        String unauthCookie = loginStaff(unauthorizedStaffId);
        String unauthCsrf = staffCsrf(unauthCookie);
        var deniedUpload = upload(restaurantId, unauthCookie, unauthCsrf);
        assertThat(deniedUpload.statusCode()).isEqualTo(403);
        verify(storage, never()).put(anyString(), any(byte[].class));

        // Session revoked while storage.put is running: phase 2 rechecks session -> 401, no menu_file row, deletion candidate queued immediately.
        String revokedUploadCookie = loginStaff(staffId);
        String revokedUploadCsrf = staffCsrf(revokedUploadCookie);
        var stagedKeyRef = new AtomicReference<String>();
        var putStarted = new CountDownLatch(1);
        var putContinue = new CountDownLatch(1);
        doAnswer(invocation -> {
            stagedKeyRef.set(invocation.getArgument(0));
            putStarted.countDown();
            assertThat(putContinue.await(10, TimeUnit.SECONDS)).isTrue();
            return null;
        }).when(storage).put(anyString(), any(byte[].class));
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pendingUpload = executor.submit(() -> upload(restaurantId, revokedUploadCookie, revokedUploadCsrf));
            assertThat(putStarted.await(5, TimeUnit.SECONDS)).isTrue();
            jdbc.update("DELETE FROM spring_session WHERE session_id=?", revokedUploadCookie);
            putContinue.countDown();
            var res = pendingUpload.get(10, TimeUnit.SECONDS);
            assertThat(res.statusCode()).isEqualTo(401);
            assertThat(mapper.readTree(res.body()).path("code").asString()).isEqualTo("AUTHENTICATION_REQUIRED");
            UUID orphanKey = UUID.fromString(stagedKeyRef.get());
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_file WHERE object_key=?", Integer.class, orphanKey)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_file_deletion WHERE object_key=? AND reset_confirmed=true",
                    Integer.class, orphanKey)).isEqualTo(1);
            jdbc.update("DELETE FROM dining_menu_file_deletion WHERE object_key=?", orphanKey);
        } finally {
            reset(storage);
        }

        // Storage failure during download returns 503, logs one sanitized line, and does not renew session (F-07 Decision 3).
        setStaffLastAction(downloaderCookie, older);
        doThrow(new IllegalStateException("Simulated storage outage")).when(storage).get(anyString());
        try {
            var failedDownload = send("GET", "/api/v1/staff/dining/menu-files/" + menuFileId,
                    "STAFF_SESSION=" + downloaderCookie, null, null);
            assertThat(failedDownload.statusCode()).isEqualTo(503);
            assertThat(mapper.readTree(failedDownload.body()).path("code").asString()).isEqualTo("SERVICE_UNAVAILABLE");
            assertThat(staffLastAction(downloaderCookie)).isEqualTo(older);
            String requestId = failedDownload.headers().firstValue("x-request-id").orElseThrow();
            var lines = output.getAll().lines().filter(line -> line.contains("requestId=" + requestId)).toList();
            assertThat(lines).hasSize(1);
            assertThat(lines.getFirst()).doesNotContain(downloaderCookie).doesNotContain("Simulated storage outage");
        } finally {
            reset(storage);
        }

        // Session revoked while storage.get is running: phase 2 rechecks session -> 401 without returning file bytes.
        String revokedDownloadCookie = loginStaff(staffId);
        var getStarted = new CountDownLatch(1);
        var getContinue = new CountDownLatch(1);
        doAnswer(invocation -> {
            getStarted.countDown();
            assertThat(getContinue.await(10, TimeUnit.SECONDS)).isTrue();
            return downloadedBytes;
        }).when(storage).get(anyString());
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var pendingDownload = executor.submit(() -> send("GET", "/api/v1/staff/dining/menu-files/" + menuFileId,
                    "STAFF_SESSION=" + revokedDownloadCookie, null, null));
            assertThat(getStarted.await(5, TimeUnit.SECONDS)).isTrue();
            jdbc.update("DELETE FROM spring_session WHERE session_id=?", revokedDownloadCookie);
            getContinue.countDown();
            var res = pendingDownload.get(10, TimeUnit.SECONDS);
            assertThat(res.statusCode()).isEqualTo(401);
            assertThat(mapper.readTree(res.body()).path("code").asString()).isEqualTo("AUTHENTICATION_REQUIRED");
        } finally {
            reset(storage);
        }
    }

    @Test
    void lockWaitOverLimitReturns503AndLeavesPassengerReadsUnaffected(CapturedOutput output) throws Exception {
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        HikariPoolMXBean pool = hikari.getHikariPoolMXBean();
        String staffCookie = loginStaff(staffId);
        String passengerCookie = loginPassenger(bookingReference, PASSENGER_PIN);

        try (var holder = DriverManager.getConnection(System.getenv("SPRING_DATASOURCE_URL"),
                System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"));
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            holder.setAutoCommit(false);
            try (var st = holder.createStatement()) {
                st.execute("SELECT pg_advisory_xact_lock(6006, 1)");
            }

            long startStaff = System.nanoTime();
            var staffFutures = new ArrayList<java.util.concurrent.Future<HttpResponse<String>>>();
            for (int i = 0; i < 12; i++) {
                staffFutures.add(executor.submit(() -> send("GET", "/api/v1/staff/auth/session",
                        "STAFF_SESSION=" + staffCookie, null, null)));
            }
            Thread.sleep(300);
            int activeDuringStaffWait = pool.getActiveConnections();
            int awaitingDuringStaffWait = pool.getThreadsAwaitingConnection();

            var paxFutures = new ArrayList<java.util.concurrent.Future<Long>>();
            var paxOk = new AtomicInteger();
            for (int i = 0; i < 5; i++) {
                paxFutures.add(executor.submit(() -> {
                    long t = System.nanoTime();
                    var res = send("GET", "/api/v1/passenger/me/itinerary", "PASSENGER_SESSION=" + passengerCookie, null, null);
                    if (res.statusCode() == 200) {
                        paxOk.incrementAndGet();
                    }
                    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t);
                }));
            }

            long maxPaxMs = 0;
            for (var f : paxFutures) {
                maxPaxMs = Math.max(maxPaxMs, f.get(5, TimeUnit.SECONDS));
            }
            // Passenger reads and anonymous staff CSRF issuance finish quickly while the global staff lock is held externally (SEC-09).
            var anonCsrf = send("GET", "/api/v1/staff/auth/csrf", null, null, null);
            assertThat(anonCsrf.statusCode()).isEqualTo(200);
            assertThat(paxOk.get()).isEqualTo(5);
            assertThat(maxPaxMs).isLessThan(1_000);
            assertThat(activeDuringStaffWait).isLessThanOrEqualTo(2);
            assertThat(awaitingDuringStaffWait).isZero();

            // Wait for all 12 staff requests to time out with 503 while the lock is still held.
            List<HttpResponse<String>> staffResponses = new ArrayList<>();
            for (var f : staffFutures) {
                staffResponses.add(f.get(10, TimeUnit.SECONDS));
            }
            long totalStaffMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startStaff);
            holder.rollback();

            assertThat(staffResponses).hasSize(12);
            for (var res : staffResponses) {
                assertThat(res.statusCode()).as(res.body()).isEqualTo(503);
                assertThat(res.headers().firstValue("cache-control").orElse("")).isEqualTo("no-store");
                String requestId = res.headers().firstValue("x-request-id").orElseThrow();
                JsonNode json = mapper.readTree(res.body());
                assertThat(json.path("code").asString()).isEqualTo("SERVICE_UNAVAILABLE");
                assertThat(json.path("requestId").asString()).isEqualTo(requestId);
                assertThat(output.getAll()).contains("requestId=" + requestId);
            }
            assertThat(output.getAll()).doesNotContain(staffCookie);

            System.out.printf("AFTER S3 (held lock, 12 staff + 5 pax, timeout=1000ms): staff503=%d totalStaffMs=%d, "
                            + "poolActiveDuringWait=%d awaiting=%d, pax200=%d maxPaxMs=%d%n",
                    staffResponses.size(), totalStaffMs, activeDuringStaffWait, awaitingDuringStaffWait,
                    paxOk.get(), maxPaxMs);
        }

        // Once the external lock is released, staff requests succeed immediately.
        var recovered = send("GET", "/api/v1/staff/auth/session", "STAFF_SESSION=" + staffCookie, null, null);
        assertThat(recovered.statusCode()).isEqualTo(200);
    }

    @Test
    void entryPageReadTakesNoSessionRowLockWhileEntryWriteStillLocks() throws Exception {
        String staffCookie = loginStaff(staffId);
        String csrf = staffCsrf(staffCookie);

        // Decision Q8: GET /dining/sessions/{sid}/entry does not acquire dining_session FOR UPDATE.
        try (var holder = DriverManager.getConnection(System.getenv("SPRING_DATASOURCE_URL"),
                System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"));
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            holder.setAutoCommit(false);
            try (var ps = holder.prepareStatement("SELECT id FROM dining_session WHERE id = ? FOR UPDATE")) {
                ps.setObject(1, sessionId);
                ps.executeQuery().close();
            }
            long t0 = System.nanoTime();
            var entryFuture = executor.submit(() -> send("GET", "/api/v1/staff/dining/sessions/" + sessionId + "/entry",
                    "STAFF_SESSION=" + staffCookie, null, null));
            var entryRes = entryFuture.get(1500, TimeUnit.MILLISECONDS);
            long entryWaitMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            boolean doneBeforeRelease = entryFuture.isDone();
            holder.rollback();

            assertThat(doneBeforeRelease).isTrue();
            assertThat(entryRes.statusCode()).isEqualTo(200);
            assertThat(entryWaitMs).isLessThan(1_000);
            System.out.printf("AFTER S4 (2s dining_session FOR UPDATE): entryGetStatus=%d waitMs=%d doneBeforeRelease=%s%n",
                    entryRes.statusCode(), entryWaitMs, doneBeforeRelease);
        }

        // Entry writes (scan) still acquire dining_session FOR UPDATE per D-03-D-05.
        try (var holder = DriverManager.getConnection(System.getenv("SPRING_DATASOURCE_URL"),
                System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"));
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            holder.setAutoCommit(false);
            try (var ps = holder.prepareStatement("SELECT id FROM dining_session WHERE id = ? FOR UPDATE")) {
                ps.setObject(1, sessionId);
                ps.executeQuery().close();
            }
            long t0 = System.nanoTime();
            var scanFuture = executor.submit(() -> send("POST", "/api/v1/staff/dining/sessions/" + sessionId + "/entry/scan",
                    "STAFF_SESSION=" + staffCookie, csrf, Map.of("credential", "CC-UNKNOWN000000001")));
            Thread.sleep(500);
            assertThat(scanFuture.isDone()).isFalse();
            holder.rollback();
            var scanRes = scanFuture.get(5, TimeUnit.SECONDS);
            long scanWaitMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            assertThat(scanRes.statusCode()).isEqualTo(200);
            assertThat(scanWaitMs).isGreaterThanOrEqualTo(450);
        }
    }

    private HttpResponse<String> upload(UUID restaurant, String cookie, String csrf) throws Exception {
        String boundary = "lock-boundary";
        String body = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"mutationId\"\r\n\r\n" + UUID.randomUUID()
                + "\r\n--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"menu.png\"\r\nContent-Type: image/png\r\n\r\n"
                + "PNGDATA\r\n--" + boundary + "--\r\n";
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/staff/dining/restaurants/" + restaurant + "/menu-files"))
                .header("X-Forwarded-Proto", "https")
                .header("Cookie", "STAFF_SESSION=" + cookie)
                .header("X-CSRF-TOKEN", csrf)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.getBytes(StandardCharsets.ISO_8859_1)))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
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
        var csrfRes = send("GET", "/api/v1/passenger/auth/csrf", null, null, null);
        String anonCookie = cookieValue(csrfRes, "PASSENGER_SESSION");
        String csrf = mapper.readTree(csrfRes.body()).path("token").asString();
        var login = send("POST", "/api/v1/passenger/auth/login", "PASSENGER_SESSION=" + anonCookie, csrf,
                Map.of("bookingReference", ref, "pin", pin));
        assertThat(login.statusCode()).isEqualTo(200);
        return cookieValue(login, "PASSENGER_SESSION");
    }

    private String loginStaff(String id) throws Exception {
        var csrfRes = send("GET", "/api/v1/staff/auth/csrf", null, null, null);
        String anonCookie = cookieValue(csrfRes, "STAFF_SESSION");
        String csrf = mapper.readTree(csrfRes.body()).path("token").asString();
        var login = send("POST", "/api/v1/staff/auth/login", "STAFF_SESSION=" + anonCookie, csrf,
                Map.of("staffId", id, "password", STAFF_PASSWORD));
        assertThat(login.statusCode()).isEqualTo(200);
        return cookieValue(login, "STAFF_SESSION");
    }

    private String staffCsrf(String cookie) throws Exception {
        var res = send("GET", "/api/v1/staff/auth/csrf", "STAFF_SESSION=" + cookie, null, null);
        assertThat(res.statusCode()).isEqualTo(200);
        return mapper.readTree(res.body()).path("token").asString();
    }

    private HttpResponse<String> send(String method, String path, String cookie, String csrf, Object body) throws Exception {
        return http.send(buildRequest(method, path, cookie, csrf, body), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<byte[]> sendBytes(String method, String path, String cookie, String csrf, Object body) throws Exception {
        return http.send(buildRequest(method, path, cookie, csrf, body), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpRequest buildRequest(String method, String path, String cookie, String csrf, Object body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Forwarded-Proto", "https");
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
        return builder.build();
    }

    private static String cookieValue(HttpResponse<String> response, String name) {
        String header = response.headers().firstValue("set-cookie").orElseThrow();
        return header.substring(name.length() + 1, header.indexOf(';'));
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
