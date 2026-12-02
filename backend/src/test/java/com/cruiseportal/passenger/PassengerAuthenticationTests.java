package com.cruiseportal.passenger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;

import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.login.PassengerLogin;
import com.cruiseportal.passenger.login.PassengerPinLookup;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PassengerAuthenticationTests {
    private static final String NOVEMBER = "FICTIONAL-NOV-001";
    private static final String DECEMBER = "FICTIONAL-DEC-001";
    private static final String ADA_PIN = "000001";
    private static final String BEN_PIN = "000002";
    private static final String WRONG_PIN = "999999";
    private static final String PREFIX = "/api/v1/passenger";
    private static final String COOKIE = "PASSENGER_SESSION";

    @Autowired private FilterChainProxy security;
    @Autowired private org.springframework.web.context.WebApplicationContext webContext;
    @Autowired private ObjectMapper mapper;
    @MockitoSpyBean private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private PassengerPinLookup lookup;
    @Autowired private PassengerAccess authentication;
    @Autowired private PassengerLogin passengerLogin;

    @DynamicPropertySource
    static void disposableKey(DynamicPropertyRegistry properties) throws Exception {
        var file = Files.createTempFile("disposable-passenger-test-", ".key");
        Files.writeString(file, Base64.getEncoder().encodeToString(new byte[32]));
        file.toFile().deleteOnExit();
        properties.add("passenger.pin-lookup-key-file", file::toString);
    }

    @BeforeAll
    void loadFixturesAndVerifyIssueIsAtomic() throws Exception {
        String foundation = new ClassPathResource("fixtures/F04__fictional_foundation.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        new TransactionTemplate(manager).executeWithoutResult(status -> jdbc.execute(foundation));

        assertThatThrownBy(() -> issue(1)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("20 collisions");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_credential", Integer.class)).isZero();

        var issued = issue(1, 1, 2, 3, 1, 4, 5, 6);
        assertThat(issued).extracting(PassengerFixtureLoader.IssuedPin::pin)
                .containsExactly(ADA_PIN, BEN_PIN, "000003", ADA_PIN, "000004", "000005", "000006");
        assertThatThrownBy(() -> issue(7)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already exist");
        assertThat(jdbc.queryForList("SELECT pin_hash FROM passenger_credential", String.class))
                .allSatisfy(hash -> assertThat(hash).startsWith("$argon2id$v=19$m=65536,t=3,p=1$"));
    }

    private List<PassengerFixtureLoader.IssuedPin> issue(int... digits) {
        var random = new Random(0) {
            private int next;

            @Override
            public int nextInt(int bound) {
                return digits[next++ % digits.length];
            }
        };
        return new TransactionTemplate(manager).execute(status -> jdbc.execute(
                (ConnectionCallback<List<PassengerFixtureLoader.IssuedPin>>) db -> PassengerFixtureLoader.issue(db, lookup, random)));
    }

    @BeforeEach
    void resetAuthentication() {
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            jdbc.update("DELETE FROM passenger_session");
            jdbc.update("DELETE FROM passenger_login_failure");
            jdbc.update("DELETE FROM passenger_login_guard");
            jdbc.update("UPDATE passenger_passenger SET participation_active = (given_name <> 'Cy')");
            jdbc.update("UPDATE voyage_voyage SET status = CASE WHEN name LIKE '%November%' THEN 'ACTIVE' "
                    + "WHEN name LIKE '%October%' THEN 'COMPLETED' ELSE 'PLANNED' END");
        });
    }

    @Autowired private com.cruiseportal.LoginCapacity loginSlots;
    @MockitoSpyBean private org.springframework.security.crypto.argon2.Argon2PasswordEncoder encoder;

    @Test
    void excessLoginWorkIsRefusedBeforeRecordingAFailure() throws Exception {
        var anonymous = csrf(null);
        assertThat(loginSlots.tryAcquirePassenger()).isTrue();
        assertThat(loginSlots.tryAcquirePassenger()).isTrue();
        try {
            assertError(login(anonymous, "CAPACITY-TEST", "123456"), 503, "SERVICE_UNAVAILABLE");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_login_guard WHERE login_key='CAPACITY-TEST'", Integer.class)).isZero();
            // Invalid CSRF and malformed credentials are rejected before consuming a passenger LoginCapacity permit.
            assertError(login(session(anonymous), "wrong-csrf", "CAPACITY-TEST", "123456"), 403, "CSRF_INVALID");
            assertError(login(anonymous, "CAPACITY-TEST", "badpin"), 400, "INVALID_REQUEST");
        } finally {
            loginSlots.releasePassenger();
            loginSlots.releasePassenger();
        }
    }

    @Test
    void passengerArgon2RunsOutsideTransactionAndRechecksCredentialSnapshot() throws Exception {
        var anonymous = csrf(null);
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var txActiveDuringHash = new java.util.concurrent.atomic.AtomicBoolean(true);
        org.mockito.Mockito.doAnswer(invocation -> {
            txActiveDuringHash.set(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            started.countDown();
            assertThat(resume.await(15, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(encoder).matches(org.mockito.ArgumentMatchers.eq(ADA_PIN), org.mockito.ArgumentMatchers.anyString());
        UUID adaId = passengerId("Ada");
        String originalHash = jdbc.queryForObject("SELECT pin_hash FROM passenger_credential WHERE passenger_id=?", String.class, adaId);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = pool.submit(() -> login(anonymous, NOVEMBER, ADA_PIN));
            assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(txActiveDuringHash.get()).isFalse();
            // Rotate credential hash concurrently while Phase 2 Argon2id is running.
            jdbc.update("UPDATE passenger_credential SET pin_hash = ? WHERE passenger_id = ?", originalHash + "x", adaId);
            resume.countDown();
            var response = pending.get(15, TimeUnit.SECONDS);
            assertError(response, 401, "INVALID_CREDENTIALS");
        } finally {
            org.mockito.Mockito.reset(encoder);
            jdbc.update("UPDATE passenger_credential SET pin_hash = ? WHERE passenger_id = ?", originalHash, adaId);
        }
    }

    @Test
    void anonymousPassengerCsrfSessionsExpireInFiveMinutesAndCleanupInBatches() throws Exception {
        var anonymous = csrf(null);
        assertThat(jdbc.queryForObject("SELECT max_inactive_interval FROM passenger_session WHERE session_id=?",
                Integer.class, session(anonymous))).isEqualTo(300);
        var signedIn = login(anonymous, NOVEMBER, ADA_PIN);
        assertThat(signedIn.getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT max_inactive_interval FROM passenger_session WHERE session_id=?",
                Integer.class, session(signedIn))).isEqualTo(1800);

        jdbc.update("""
                INSERT INTO passenger_session(primary_id, session_id, creation_time, last_access_time, max_inactive_interval, expiry_time)
                SELECT 'sec09-pax-' || g, 'sec09-psid-' || g, 1, 1, 300, 1
                FROM generate_series(1, 1050) AS g
                """);
        passengerLogin.cleanup();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_session WHERE primary_id LIKE 'sec09-pax-%'",
                Integer.class)).isZero();
    }

    @Test
    void cardLookupUsesDomainSeparatedHashVoyageRevocationAndParticipation() {
        var tx = new TransactionTemplate(manager);
        tx.executeWithoutResult(status -> {
            UUID ada = passengerId("Ada");
            UUID cy = passengerId("Cy");
            UUID voyage = jdbc.queryForObject("SELECT voyage_id FROM passenger_booking_group WHERE booking_reference=?", UUID.class, NOVEMBER);
            UUID otherVoyage = jdbc.queryForObject("SELECT voyage_id FROM passenger_booking_group WHERE booking_reference=?", UUID.class, DECEMBER);
            String card = "CC-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase(java.util.Locale.ROOT);
            jdbc.update("INSERT INTO passenger_cruise_card(passenger_id,credential_hash) VALUES (?,?)", ada, lookup.cardHash(card));
            assertThat(authentication.findByCard(card, voyage).orElseThrow().givenName()).isEqualTo("Ada");
            assertThat(authentication.findByCard(card, otherVoyage)).isEmpty();
            for (String malformed : List.of("", "x".repeat(129), "line\nfeed", "\u007f", "é")) {
                assertThat(authentication.findByCard(malformed, voyage)).isEmpty();
            }
            assertThat(authentication.findByCard(null, voyage)).isEmpty();
            assertThat(authentication.findByCard("unknown", voyage)).isEmpty();
            UUID adaGroup = jdbc.queryForObject("SELECT booking_group_id FROM passenger_passenger WHERE id = ?", UUID.class, ada);
            assertThat(lookup.cardHash(card)).hasSize(32).isNotEqualTo(java.util.HexFormat.of().parseHex(lookup.lookup(adaGroup, card)));
            jdbc.update("INSERT INTO passenger_cruise_card(passenger_id,credential_hash) VALUES (?,?)", cy, lookup.cardHash("CC-INACTIVE"));
            assertThat(authentication.findByCard("CC-INACTIVE", voyage).orElseThrow().participationActive()).isFalse();
            jdbc.update("UPDATE passenger_cruise_card SET revoked_at=clock_timestamp() WHERE passenger_id=?", ada);
            assertThat(authentication.findByCard(card, voyage)).isEmpty();
            status.setRollbackOnly();
        });
    }

    @Test
    void rotatesSessionAndReturnsOnlyTheSignedInPassengersVoyage() throws Exception {
        var anonymous = csrf(null);
        var ada = login(anonymous, "  fictional-nov-001  ", " " + ADA_PIN + " ");
        var ben = login(csrf(null), NOVEMBER, BEN_PIN);
        assertThat(ada.getStatus()).isEqualTo(200);
        assertThat(ben.getStatus()).isEqualTo(200);
        assertThat(body(ada)).isEqualTo(mapper.valueToTree(Map.of("givenName", "Ada")));
        assertThat(body(ben)).isEqualTo(mapper.valueToTree(Map.of("givenName", "Ben")));
        assertThat(session(ada)).isNotEqualTo(session(anonymous)).isNotEqualTo(session(ben));
        assertThat(ada.getHeader("Set-Cookie")).contains("Path=/", "Secure", "HttpOnly", "SameSite=Lax")
                .doesNotContain("Domain=", "Max-Age=");
        assertError(call("GET", "/auth/session", session(anonymous), null, null), 401, "AUTHENTICATION_REQUIRED");

        var response = request("GET", PREFIX + "/me/voyage", new Cookie(COOKIE, session(ada)), null, null,
                Map.of("passengerId", passengerId("Ben").toString()));
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(body(response)).isEqualTo(mapper.valueToTree(Map.of(
                "givenName", "Ada", "surname", "Fictional", "bookingReference", NOVEMBER,
                "shipName", "Fictional Demonstrator", "voyageName", "Fictional November voyage",
                "startDate", jdbc.queryForObject("SELECT start_date::text FROM voyage_voyage WHERE status='ACTIVE'", String.class),
                "endDate", jdbc.queryForObject("SELECT end_date::text FROM voyage_voyage WHERE status='ACTIVE'", String.class), "shipTimezone", "Asia/Kuala_Lumpur",
                "cabinLabel", "DEMO-101")));
        assertThat(body(call("GET", "/me/voyage", session(ben), null, null)).path("givenName").asString()).isEqualTo("Ben");
        assertThat(body(csrf(session(ada))).path("token").asString()).isNotEqualTo(token(anonymous));
        assertError(login(session(ada), token(csrf(session(ada))), NOVEMBER, ADA_PIN), 409, "ALREADY_AUTHENTICATED");
        assertAudit(ada, "PASSENGER_LOGIN", "SUCCESS", "PASSENGER", passengerId("Ada").toString());
    }

    @Test
    void treatsWrongUnknownAndIneligibleCredentialsAlikeAndAllowsEligibleMinors() throws Exception {
        var anonymous = csrf(null);
        var unknown = login(anonymous, "UNKNOWN-001", ADA_PIN);
        assertError(unknown, 401, "INVALID_CREDENTIALS");
        assertAudit(unknown, "PASSENGER_LOGIN", "FAILURE", "BOOKING_GROUP", null);

        for (var attempt : List.of(Map.entry(NOVEMBER, WRONG_PIN), Map.entry(NOVEMBER, "000003"),
                Map.entry(DECEMBER, ADA_PIN), Map.entry(DECEMBER, "000004"))) {
            var rejected = login(anonymous, attempt.getKey(), attempt.getValue());
            assertError(rejected, 401, "INVALID_CREDENTIALS");
            assertThat(body(rejected).path("message")).isEqualTo(body(unknown).path("message"));
            UUID group = jdbc.queryForObject("SELECT id FROM passenger_booking_group WHERE booking_reference = ?",
                    UUID.class, attempt.getKey());
            assertAudit(rejected, "PASSENGER_LOGIN", "FAILURE", "BOOKING_GROUP", group.toString());
        }
        assertThat(body(login(csrf(null), NOVEMBER, "000005")).path("givenName").asString()).isEqualTo("Faye");
        assertThat(body(login(csrf(null), NOVEMBER, "000006")).path("givenName").asString()).isEqualTo("Gus");
        jdbc.update("UPDATE voyage_voyage SET status = 'COMPLETED' WHERE name LIKE '%December%'");
        assertError(login(anonymous, DECEMBER, "000004"), 401, "INVALID_CREDENTIALS");
        jdbc.update("UPDATE voyage_voyage SET status = 'ACTIVE' WHERE name LIKE '%December%'");
        var eli = login(anonymous, DECEMBER, "000004");
        assertThat(eli.getStatus()).isEqualTo(200);
        assertThat(body(call("GET", "/me/voyage", session(eli), null, null)).path("cabinLabel").isNull()).isTrue();
    }

    @Test
    void rejectsMalformedRequestsWithoutCountingFailuresAndValidatesCsrf() throws Exception {
        var anonymous = csrf(null);
        for (var attempt : List.of(Map.entry("NÖV-001", ADA_PIN), Map.entry(NOVEMBER, "１２３４５６"),
                Map.entry(NOVEMBER, "12345"), Map.entry("A".repeat(65), ADA_PIN))) {
            assertError(login(anonymous, attempt.getKey(), attempt.getValue()), 400, "INVALID_REQUEST");
        }
        assertError(call("POST", "/auth/login", session(anonymous), token(anonymous), null), 400, "INVALID_REQUEST");
        assertError(call("POST", "/auth/login", session(anonymous), null, Map.of("bookingReference", NOVEMBER, "pin", ADA_PIN)),
                403, "CSRF_INVALID");
        assertError(call("POST", "/auth/login", session(anonymous), token(anonymous),
                Map.of("bookingReference", NOVEMBER, "pin", "1".repeat(8192))), 413, "REQUEST_TOO_LARGE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_login_failure", Integer.class)).isZero();
    }

    @Test
    void retainsFailuresOnSuccessAndEnforcesUniformLimitWithProgressiveBackoff() throws Exception {
        // SEC-08: multi-member group (NOVEMBER has 5 active credentials) still restricts at 10 failures (no group-size oracle).
        seedFailures(NOVEMBER, 8, "1 minute");
        seedFailures(NOVEMBER, 4, "15 minutes");
        var ada = login(csrf(null), NOVEMBER, ADA_PIN);
        assertThat(ada.getStatus()).isEqualTo(200);

        var first = csrf(null);
        var second = csrf(null);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var left = executor.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return login(first, NOVEMBER.toLowerCase(java.util.Locale.ROOT), WRONG_PIN).getStatus();
            });
            var right = executor.submit(() -> {
                assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
                return login(second, NOVEMBER, WRONG_PIN).getStatus();
            });
            start.countDown();
            assertThat(List.of(left.get(10, TimeUnit.SECONDS), right.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(401, 429);
        }
        var until = jdbc.queryForObject("SELECT restricted_until FROM passenger_login_guard WHERE login_key = ?",
                java.sql.Timestamp.class, NOVEMBER);
        assertThat(jdbc.queryForObject("SELECT restriction_count FROM passenger_login_guard WHERE login_key = ?",
                Integer.class, NOVEMBER)).isEqualTo(1);
        var restricted = login(first, NOVEMBER, BEN_PIN);
        assertError(restricted, 429, "LOGIN_RESTRICTED");
        assertThat(Long.parseLong(restricted.getHeader("Retry-After"))).isBetween(1L, 300L);
        assertThat(jdbc.queryForObject("SELECT restricted_until FROM passenger_login_guard WHERE login_key = ?",
                java.sql.Timestamp.class, NOVEMBER)).isEqualTo(until);
        assertThat(jdbc.queryForObject("SELECT restriction_count FROM passenger_login_guard WHERE login_key = ?",
                Integer.class, NOVEMBER)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM passenger_login_failure WHERE failed_at > clock_timestamp() - interval '15 minutes'
                """, Integer.class)).isEqualTo(10);

        // Expire tier 1 restriction: successful login works and does NOT clear failures or restriction_count.
        jdbc.update("UPDATE passenger_login_guard SET restricted_until = clock_timestamp() WHERE login_key = ?", NOVEMBER);
        assertThat(login(csrf(null), NOVEMBER, BEN_PIN).getStatus()).isEqualTo(200);
        // Trigger tier 2 (15 min = 900s) within 24 hours.
        var tier2 = login(first, NOVEMBER, WRONG_PIN);
        assertError(tier2, 429, "LOGIN_RESTRICTED");
        assertThat(tier2.getHeader("Retry-After")).isEqualTo("900");
        assertThat(jdbc.queryForObject("SELECT restriction_count FROM passenger_login_guard WHERE login_key = ?",
                Integer.class, NOVEMBER)).isEqualTo(2);

        // Trigger tier 3 (60 min = 3600s) within 24 hours.
        jdbc.update("UPDATE passenger_login_guard SET restricted_until = clock_timestamp() WHERE login_key = ?", NOVEMBER);
        var tier3 = login(first, NOVEMBER, WRONG_PIN);
        assertError(tier3, 429, "LOGIN_RESTRICTED");
        assertThat(tier3.getHeader("Retry-After")).isEqualTo("3600");
        assertThat(jdbc.queryForObject("SELECT restriction_count FROM passenger_login_guard WHERE login_key = ?",
                Integer.class, NOVEMBER)).isEqualTo(3);

        // Cleanup preserves guard while last_restricted_at is within 24 hours.
        jdbc.update("UPDATE passenger_login_failure SET failed_at = clock_timestamp() - interval '15 minutes'");
        jdbc.update("UPDATE passenger_login_guard SET restricted_until = clock_timestamp() WHERE login_key = ?", NOVEMBER);
        passengerLogin.cleanup();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_login_guard WHERE login_key = ?",
                Integer.class, NOVEMBER)).isEqualTo(1);

        // After 24-hour quiet period, cleanup removes the guard and next restriction restarts at tier 1 (300s).
        jdbc.update("UPDATE passenger_login_guard SET last_restricted_at = clock_timestamp() - interval '25 hours' WHERE login_key = ?", NOVEMBER);
        passengerLogin.cleanup();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_login_guard WHERE login_key = ?",
                Integer.class, NOVEMBER)).isZero();
        seedFailures(NOVEMBER, 9, "1 minute");
        var resetTier1 = login(first, NOVEMBER, WRONG_PIN);
        assertError(resetTier1, 429, "LOGIN_RESTRICTED");
        assertThat(resetTier1.getHeader("Retry-After")).isEqualTo("300");
    }

    @Test
    void unknownReferencesAreRestrictedAtTenAndOldGuardsAreCleaned() throws Exception {
        String reference = "UNKNOWN-002";
        seedFailures(reference, 9, "1 minute");
        var restricted = login(csrf(null), reference, WRONG_PIN);
        assertError(restricted, 429, "LOGIN_RESTRICTED");
        assertThat(restricted.getHeader("Retry-After")).isEqualTo("300");
        assertAudit(restricted, "PASSENGER_LOGIN", "RESTRICTED", "BOOKING_GROUP", null);

        jdbc.update("UPDATE passenger_login_failure SET failed_at = clock_timestamp() - interval '15 minutes'");
        jdbc.update("UPDATE passenger_login_guard SET restricted_until = clock_timestamp(), last_restricted_at = clock_timestamp() - interval '25 hours'");
        passengerLogin.cleanup();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_login_guard", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_login_failure", Integer.class)).isZero();
    }

    @Test
    void groupsWithoutCredentialsUseTheUnknownReferenceLimit() {
        // F-09.1: before PIN issue, one failure restricted the group (limit 10 x 0). The rollback restores the PINs.
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            try {
                jdbc.update("""
                        DELETE FROM passenger_credential WHERE booking_group_id =
                            (SELECT id FROM passenger_booking_group WHERE booking_reference = ?)
                        """, DECEMBER);
                var anonymous = csrf(null);
                var first = login(anonymous, DECEMBER, WRONG_PIN);
                assertError(first, 401, "INVALID_CREDENTIALS");
                assertThat(body(first).path("message")).isEqualTo(body(login(anonymous, "UNKNOWN-003", WRONG_PIN)).path("message"));
                seedFailures(DECEMBER, 8, "1 minute");
                var restricted = login(anonymous, DECEMBER, WRONG_PIN);
                assertError(restricted, 429, "LOGIN_RESTRICTED");
                assertThat(restricted.getHeader("Retry-After")).isEqualTo("300");
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            } finally {
                status.setRollbackOnly();
            }
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_credential", Integer.class)).isEqualTo(7);
    }

    @Test
    void publishesTheGeneratedApiDescriptionWithoutASession() throws Exception {
        var response = call("GET", "/openapi", null, null, null);
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("Set-Cookie")).isNull();
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        var description = body(response);
        assertThat(description.path("openapi").asString()).isEqualTo("3.1.0");
        assertThat(description.path("info").path("title").asString()).isEqualTo("Cruise Portal Passenger API");
        var paths = description.path("paths");
        assertThat(paths.propertyNames()).containsExactlyInAnyOrder(PREFIX + "/auth/csrf", PREFIX + "/auth/login",
                PREFIX + "/auth/session", PREFIX + "/auth/logout", PREFIX + "/me/voyage", PREFIX + "/me/itinerary",
                PREFIX + "/me/managed-reservations", PREFIX + "/dining/sessions",
                PREFIX + "/dining/sessions/{sessionId}/menu", PREFIX + "/dining/menu-files/{fileId}",
                PREFIX + "/dining/group", PREFIX + "/dining/reservations", PREFIX + "/dining/reservations/{reservationId}",
                PREFIX + "/dining/reservations/{reservationId}/transfer", PREFIX + "/dining/reservations/{reservationId}/attendees",
                PREFIX + "/dining/reservations/{reservationId}/attendees/{passengerId}/remove", PREFIX + "/dining/reservations/{reservationId}/cancel");
        var login = paths.path(PREFIX + "/auth/login").path("post");
        assertThat(login.path("parameters").get(0).path("name").asString()).isEqualTo("X-CSRF-TOKEN");
        assertThat(login.path("requestBody").path("content").path("application/json").path("schema").path("required"))
                .extracting(JsonNode::asString).containsExactly("bookingReference", "pin");
        assertThat(paths.path(PREFIX + "/auth/logout").path("post").path("responses").has("204")).isTrue();
        assertThat(resolveSchema(description, paths.path(PREFIX + "/me/voyage").path("get").path("responses").path("200").path("content")
                .path("application/json").path("schema")).path("properties").propertyNames())
                .containsExactlyInAnyOrder("givenName", "surname", "bookingReference", "shipName", "voyageName",
                        "startDate", "endDate", "shipTimezone", "cabinLabel");
        assertThat(description.path("components").path("securitySchemes").path("passengerSession").path("name").asString())
                .isEqualTo("PASSENGER_SESSION");
        for (String path : List.of("/me/itinerary", "/me/managed-reservations")) {
            var operation = paths.path(PREFIX + path).path("get");
            assertThat(operation.path("security").get(0).has("passengerSession")).isTrue();
            assertThat(operation.has("parameters")).isFalse();
            var schema = resolveSchema(description, operation.path("responses").path("200").path("content").path("application/json").path("schema"));
            var itemSchema = resolveSchema(description, schema.path("properties").path("items").path("items"));
            var attendeeSchema = resolveSchema(description, itemSchema.path("properties").path("attendees").path("items"));
            assertThat(attendeeSchema.path("required")).extracting(JsonNode::asString)
                    .containsExactlyInAnyOrder("passengerId", "givenName", "surname", "minor", "status", "releasedAt");
            if (path.equals("/me/itinerary")) {
                assertThat(schema.path("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("today", "viewer", "items");
                assertThat(resolveSchema(description, schema.path("properties").path("viewer")).path("required"))
                        .extracting(JsonNode::asString).containsExactlyInAnyOrder("passengerId", "adult");
            }
        }
        var dining = paths.path(PREFIX + "/dining/sessions").path("get");
        assertThat(dining.path("security").get(0).has("passengerSession")).isTrue();
        var window = resolveSchema(description, dining.path("responses").path("200").path("content").path("application/json").path("schema"));
        assertThat(window.path("required")).extracting(JsonNode::asString)
                .containsExactlyInAnyOrder("timezone", "today", "dates", "items", "viewer");
        var reserve = paths.path(PREFIX + "/dining/reservations").path("post");
        assertThat(reserve.path("parameters").get(0).path("name").asString()).isEqualTo("X-CSRF-TOKEN");
        assertThat(reserve.path("security").get(0).has("passengerSession")).isTrue();
        var attendees = resolveSchema(description, reserve.path("requestBody").path("content").path("application/json").path("schema"))
                .path("properties").path("attendeeIds");
        assertThat(attendees.path("minItems").asInt()).isEqualTo(1);
        assertThat(attendees.path("maxItems").asInt()).isEqualTo(20);
        assertThat(attendees.path("uniqueItems").asBoolean()).isTrue();
        var group = paths.path(PREFIX + "/dining/group").path("get");
        assertThat(group.path("security").get(0).has("passengerSession")).isTrue();
        var groupSchema = resolveSchema(description, group.path("responses").path("200").path("content").path("application/json").path("schema"));
        assertThat(resolveSchema(description, groupSchema.path("properties").path("items").path("items")).path("required")).extracting(JsonNode::asString)
                .containsExactlyInAnyOrder("passengerId", "givenName", "surname", "minor", "onboard", "viewer");
        var result = resolveSchema(description, reserve.path("responses").path("201").path("content").path("application/json").path("schema"));
        assertThat(result.path("required")).extracting(JsonNode::asString).containsExactlyInAnyOrder("id", "status", "revision",
                "session", "createdBy", "manager", "attendees", "viewer", "addUntilLocal", "changeUntilLocal");
        assertThat(paths.path(PREFIX + "/dining/reservations/{reservationId}").path("get").path("parameters")
                .get(0).path("name").asString()).isEqualTo("reservationId");
        var sessionItemSchema = resolveSchema(description, window.path("properties").path("items").path("items"));
        assertThat(sessionItemSchema.path("properties").path("availability").path("enum"))
                .extracting(JsonNode::asString).containsExactly("WALK_IN_ONLY", "NOT_YET_OPEN", "CLOSED", "FULL", "OPEN");
        var transfer = paths.path(PREFIX + "/dining/reservations/{reservationId}/transfer").path("post");
        assertThat(transfer.path("security").get(0).has("passengerSession")).isTrue();
        assertThat(transfer.path("parameters")).extracting(parameter -> parameter.path("name").asString())
                .containsExactly("X-CSRF-TOKEN", "reservationId");
        assertThat(resolveSchema(description, transfer.path("requestBody").path("content").path("application/json").path("schema")).path("required"))
                .extracting(JsonNode::asString).containsExactlyInAnyOrder("mutationId", "expectedRevision", "newManagerId");
        assertThat(transfer.path("responses").has("200")).isTrue();
        assertThat(resolveSchema(description, transfer.path("responses").path("409").path("content").path("application/json")
                .path("schema")).path("properties").has("reservation")).isTrue();
        assertThat(resolveSchema(description, result.path("properties").path("attendees").path("items")).path("required"))
                .extracting(JsonNode::asString).containsExactlyInAnyOrder("passengerId", "givenName", "surname", "minor", "canManage", "status", "releasedAt", "entered");
        assertThat(resolveSchema(description, result.path("properties").path("leavePreview")).path("required")).extracting(JsonNode::asString)
                .containsExactlyInAnyOrder("successor", "cancels", "losing");
        for (String suffix : List.of("/attendees", "/attendees/{passengerId}/remove", "/cancel")) {
            var operation = paths.path(PREFIX + "/dining/reservations/{reservationId}" + suffix).path("post");
            assertThat(operation.path("security").get(0).has("passengerSession")).isTrue();
            assertThat(operation.path("parameters")).extracting(p -> p.path("name").asString())
                    .contains("X-CSRF-TOKEN", "reservationId");
            var schema = resolveSchema(description, operation.path("requestBody").path("content").path("application/json").path("schema"));
            assertThat(schema.path("required")).extracting(JsonNode::asString).contains("mutationId", "expectedRevision");
            if (suffix.equals("/attendees")) {
                assertThat(schema.path("properties").path("attendeeIds").path("maxItems").asInt()).isEqualTo(20);
            } else if (suffix.contains("{passengerId}")) {
                assertThat(operation.path("parameters")).extracting(p -> p.path("name").asString()).contains("passengerId");
            }
            assertThat(resolveSchema(description, operation.path("responses").path("200").path("content").path("application/json").path("schema"))
                    .path("required")).extracting(JsonNode::asString).containsExactly("reservation");
            assertThat(resolveSchema(description, operation.path("responses").path("409").path("content").path("application/json").path("schema"))
                    .path("properties").has("reservation")).isTrue();
        }
        var insecure = new MockHttpServletRequest("GET", PREFIX + "/openapi");
        var refused = new MockHttpServletResponse();
        security.doFilter(insecure, refused, (req, res) -> { throw new AssertionError("Escaped the security chain"); });
        assertThat(refused.getStatus()).isEqualTo(403);
    }

    private static JsonNode resolveSchema(JsonNode root, JsonNode node) {
        String ref = node.path("$ref").asString("");
        if (ref.startsWith("#/components/schemas/")) {
            return root.path("components").path("schemas").path(ref.substring("#/components/schemas/".length()));
        }
        return node;
    }

    @Test
    void voyageAndDiningReadsRenewTheTimerAndExpiredSessionsCannotReturn() throws Exception {
        var ada = login(csrf(null), NOVEMBER, ADA_PIN);
        String cookie = session(ada);
        long before = accessTime(cookie);
        assertThat(call("GET", "/auth/session", cookie, null, null).getStatus()).isEqualTo(200);
        assertThat(csrf(cookie).getStatus()).isEqualTo(200);
        assertThat(call("GET", "/openapi", cookie, null, null).getStatus()).isEqualTo(200);
        assertThat(accessTime(cookie)).isEqualTo(before);
        assertThat(call("GET", "/me/voyage", cookie, null, null).getStatus()).isEqualTo(200);
        assertThat(accessTime(cookie)).isGreaterThan(before);

        jdbc.update("""
                UPDATE passenger_session SET expiry_time = floor(extract(epoch FROM clock_timestamp()) * 1000)::bigint,
                    last_access_time = expiry_time - 1800000 WHERE session_id = ?
                """, cookie);
        assertError(call("GET", "/me/voyage", cookie, null, null), 401, "AUTHENTICATION_REQUIRED");
        assertError(call("GET", "/auth/session", cookie, null, null), 401, "AUTHENTICATION_REQUIRED");
        assertThat(session(csrf(cookie))).isNotEqualTo(cookie);
    }

    @Test
    void rechecksEligibilityAndKeepsPassengerAndStaffCookiesSeparate() throws Exception {
        var ada = login(csrf(null), NOVEMBER, ADA_PIN);
        var ben = login(csrf(null), NOVEMBER, BEN_PIN);
        var staff = request("GET", "/api/v1/staff/auth/csrf", null, null, null, Map.of());
        assertThat(staff.getStatus()).isEqualTo(200);
        assertError(request("GET", PREFIX + "/auth/session", new Cookie("STAFF_SESSION", session(staff)), null, null,
                Map.of()), 401, "AUTHENTICATION_REQUIRED");
        assertError(request("GET", "/api/v1/staff/auth/session", new Cookie(COOKIE, session(ada)), null, null, Map.of()),
                401, "AUTHENTICATION_REQUIRED");
        assertError(call("GET", "/auth/session", session(staff), null, null), 401, "AUTHENTICATION_REQUIRED");

        jdbc.update("UPDATE passenger_passenger SET participation_active = false WHERE id = ?", passengerId("Ada"));
        assertError(csrf(session(ada)), 401, "AUTHENTICATION_REQUIRED");
        assertThat(call("GET", "/auth/session", session(ben), null, null).getStatus()).isEqualTo(200);
        jdbc.update("UPDATE voyage_voyage SET status = 'COMPLETED' WHERE status = 'ACTIVE'");
        assertError(call("GET", "/me/voyage", session(ben), null, null), 401, "AUTHENTICATION_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_session", Integer.class)).isZero();
    }

    @Test
    void logsOutWithCsrfAndWithoutRepeatingTheAuditOnRetry() throws Exception {
        var ada = login(csrf(null), NOVEMBER, ADA_PIN);
        String cookie = session(ada);
        assertError(call("POST", "/auth/logout", cookie, null, null), 403, "CSRF_INVALID");
        var ended = call("POST", "/auth/logout", cookie, token(csrf(cookie)), null);
        assertThat(ended.getStatus()).isEqualTo(204);
        assertThat(ended.getHeader("Set-Cookie")).contains("Max-Age=0");
        assertAudit(ended, "PASSENGER_LOGOUT", "SUCCESS", "PASSENGER", passengerId("Ada").toString());
        assertError(call("GET", "/auth/session", cookie, null, null), 401, "AUTHENTICATION_REQUIRED");

        var anonymous = csrf(null);
        var retry = call("POST", "/auth/logout", session(anonymous), token(anonymous), null);
        assertThat(retry.getStatus()).isEqualTo(204);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE request_id = ?",
                Integer.class, requestId(retry))).isZero();
    }

    @Test
    void rollsBackSessionRotationFailureCountersAndLogoutIfAuditingFails() throws Exception {
        var anonymous = csrf(null);
        var ada = login(csrf(null), NOVEMBER, ADA_PIN);
        jdbc.execute("""
                ALTER TABLE audit_event ADD CONSTRAINT passenger_test_reject_audit
                CHECK (action NOT IN ('PASSENGER_LOGIN', 'PASSENGER_LOGOUT')) NOT VALID
                """);
        try {
            for (String pin : List.of(ADA_PIN, WRONG_PIN)) {
                var failed = login(anonymous, NOVEMBER, pin);
                assertError(failed, 503, "SERVICE_UNAVAILABLE");
                assertThat(failed.getHeader("Set-Cookie")).isNull();
            }
            var logout = call("POST", "/auth/logout", session(ada), token(csrf(session(ada))), null);
            assertError(logout, 503, "SERVICE_UNAVAILABLE");
            assertThat(logout.getHeader("Set-Cookie")).isNull();
            assertThat(call("GET", "/auth/session", session(ada), null, null).getStatus()).isEqualTo(200);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_login_failure", Integer.class)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT passenger_test_reject_audit");
        }
        assertThat(login(anonymous, NOVEMBER, ADA_PIN).getStatus()).isEqualTo(200);
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void unexpectedFailureLogsOneSanitizedLine(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        var anonymous = csrf(null);
        jdbc.execute("""
                ALTER TABLE audit_event ADD CONSTRAINT arc01_passenger_log_failure
                CHECK (action <> 'PASSENGER_LOGIN') NOT VALID
                """);
        MockHttpServletResponse failed;
        try {
            failed = login(anonymous, NOVEMBER, ADA_PIN);
            assertError(failed, 503, "SERVICE_UNAVAILABLE");
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT arc01_passenger_log_failure");
        }
        var lines = output.getAll().lines().filter(line -> line.contains("Request failed")).toList();
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst()).matches(".*Request failed requestId=" + requestId(failed)
                + " route=/api/v1/passenger/auth/login exception=\\S+ rootCause=\\S+ sqlState=23514$");
        // The SQL message names the constraint. The message, the credentials and the cookie must stay out of the log.
        assertThat(output.getAll()).doesNotContain("arc01_passenger_log_failure").doesNotContain(NOVEMBER)
                .doesNotContain(ADA_PIN).doesNotContain(session(anonymous)).doesNotContain("\tat ");
    }

    @Test
    void databasePreventsConcurrentDuplicateLookupsWithinOneGroupAndIsolatesAcrossGroups() throws Exception {
        UUID ada = passengerId("Ada");
        UUID ben = passengerId("Ben");
        UUID novGroup = jdbc.queryForObject("SELECT booking_group_id FROM passenger_passenger WHERE id = ?", UUID.class, ada);
        UUID decGroup = jdbc.queryForObject("SELECT booking_group_id FROM passenger_passenger WHERE id = ?", UUID.class, passengerId("Dee"));
        String sameLookup = lookup.lookup(novGroup, "246810");
        // SEC-08: identical PIN in two different booking groups produces distinct group-bound digests.
        assertThat(lookup.lookup(decGroup, "246810")).isNotEqualTo(sameLookup);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> setLookup(start, ada, sameLookup));
            var second = executor.submit(() -> setLookup(start, ben, sameLookup));
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            jdbc.update("UPDATE passenger_credential SET pin_lookup = ? WHERE passenger_id = ?", lookup.lookup(novGroup, ADA_PIN), ada);
            jdbc.update("UPDATE passenger_credential SET pin_lookup = ? WHERE passenger_id = ?", lookup.lookup(novGroup, BEN_PIN), ben);
        }
    }

    @Test
    void diningListsOnlyOwnVoyageWindowInRestaurantAndStartOrder() throws Exception {
        withPassengerDining((voyage, now) -> {
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            LocalDate today = now.toLocalDate();
            UUID alpha = diningRestaurant("alpha");
            UUID beta = diningRestaurant("Beta");
            UUID late = diningSession(alpha, voyage, today.plusDays(1).atTime(12, 0), today.plusDays(1).atTime(13, 0));
            UUID early = diningSession(alpha, voyage, today.plusDays(1).atTime(10, 0), today.plusDays(1).atTime(11, 0));
            UUID secondDay = diningSession(beta, voyage, today.plusDays(2).atTime(9, 0), today.plusDays(2).atTime(10, 0));
            diningSession(beta, voyage, today.plusDays(3).atTime(9, 0), today.plusDays(3).atTime(10, 0));
            diningSession(beta, voyage, today.minusDays(1).atTime(9, 0), today.minusDays(1).atTime(10, 0));
            UUID otherVoyage = jdbc.queryForObject("SELECT id FROM voyage_voyage WHERE name LIKE '%December%'", UUID.class);
            diningSession(diningRestaurant("Other voyage"), otherVoyage, today.atTime(9, 0), today.atTime(10, 0));

            long access = accessTime(cookie);
            // A passenger cannot select another voyage with a query parameter.
            var response = request("GET", PREFIX + "/dining/sessions", new Cookie(COOKIE, cookie), null, null,
                    Map.of("voyageId", otherVoyage.toString()));
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
            assertThat(accessTime(cookie)).isGreaterThanOrEqualTo(access);
            var window = body(response);
            assertThat(window.propertyNames()).containsExactlyInAnyOrder("timezone", "today", "dates", "items", "viewer");
            assertThat(window.path("timezone").asString()).isEqualTo("Asia/Kuala_Lumpur");
            assertThat(window.path("today").asString()).isEqualTo(today.toString());
            assertThat(window.path("dates")).extracting(JsonNode::asString)
                    .containsExactly(today.toString(), today.plusDays(1).toString(), today.plusDays(2).toString());
            assertThat(window.path("items")).extracting(item -> item.path("id").asString())
                    .containsExactly(early.toString(), late.toString(), secondDay.toString());
            for (var item : window.path("items")) {
                assertThat(item.propertyNames()).containsExactlyInAnyOrder("id", "restaurantId", "restaurantName", "priceType",
                        "sessionDate", "mealPeriod", "localStart", "localEnd", "timezone", "startsAt", "endsAt", "admissionType",
                        "seats", "seatsLeft", "bookingOpensLocal", "bookingClosesLocal", "availability", "mine", "ownConflict");
                assertThat(item.path("seatsLeft").asInt()).isEqualTo(42);
                assertThat(item.path("seats").asInt()).isEqualTo(42);
                assertThat(item.path("priceType").asString()).isEqualTo("COMPLIMENTARY");
            }
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event WHERE request_id=?", Integer.class, requestId(response))).isZero();
        });
    }

    @Test
    void diningClipsBothVoyageBoundariesAndKeepsEmptyWindowDates() throws Exception {
        withPassengerDining((voyage, now) -> {
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            LocalDate today = now.toLocalDate();
            UUID restaurant = diningRestaurant("Window");
            diningSession(restaurant, voyage, today.plusDays(2).atTime(12, 0), today.plusDays(2).atTime(13, 0));
            for (int days : List.of(1, 0)) {
                jdbc.update("UPDATE voyage_voyage SET end_date=? WHERE id=?", today.plusDays(days), voyage);
                var window = body(call("GET", "/dining/sessions", cookie, null, null));
                assertThat(window.path("dates")).extracting(JsonNode::asString)
                        .containsExactlyElementsOf(today.datesUntil(today.plusDays(days + 1)).map(Object::toString).toList());
                assertThat(window.path("items")).isEmpty();
            }
            jdbc.update("UPDATE voyage_voyage SET start_date=?,end_date=? WHERE id=?", today.plusDays(1), today.plusDays(4), voyage);
            var window = body(call("GET", "/dining/sessions", cookie, null, null));
            assertThat(window.path("dates")).extracting(JsonNode::asString)
                    .containsExactly(today.plusDays(1).toString(), today.plusDays(2).toString());
        });
    }

    @Test
    void diningExcludesEndedSessionsAndUsesEffectiveBookingTimesAtExactBoundaries() throws Exception {
        withPassengerDining((voyage, now) -> {
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID ended = diningSession(diningRestaurant("Ended"), voyage, now.minusMinutes(2), now);
            UUID progress = diningSession(diningRestaurant("In progress"), voyage, now.minusMinutes(1), now.plusMinutes(1));
            var future = now.toLocalDate().plusDays(1).atTime(12, 0);
            UUID open = diningSession(diningRestaurant("Open"), voyage, future, future.plusHours(1));
            UUID notYet = diningSession(diningRestaurant("Not yet"), voyage, future, future.plusHours(1));
            UUID closed = diningSession(diningRestaurant("Closed"), voyage, future, future.plusHours(1));
            UUID walkIn = diningSession(diningRestaurant("Walk in"), voyage, future, future.plusHours(1));
            jdbc.update("UPDATE dining_session SET booking_opens_local=?,booking_closes_local=? WHERE id=?",
                    now, now.plusHours(1), open);
            jdbc.update("UPDATE dining_session SET booking_opens_local=? WHERE id=?", now.plusMinutes(1), notYet);
            jdbc.update("UPDATE dining_session SET booking_closes_local=? WHERE id=?", now, closed);
            jdbc.update("UPDATE dining_session SET admission_type='WALK_IN_ONLY' WHERE id=?", walkIn);
            var items = body(call("GET", "/dining/sessions", cookie, null, null)).path("items");
            assertThat(items).extracting(item -> item.path("id").asString()).doesNotContain(ended.toString()).hasSize(5);
            for (var entry : Map.of(progress, "CLOSED", open, "OPEN", notYet, "NOT_YET_OPEN", closed, "CLOSED", walkIn, "WALK_IN_ONLY").entrySet()) {
                var item = diningItem(items, entry.getKey());
                assertThat(item.path("availability").asString()).isEqualTo(entry.getValue());
                assertThat(item.path("seatsLeft").asInt()).isEqualTo(item.path("seats").asInt());
            }
            assertThat(diningItem(items, open).path("bookingOpensLocal").asString()).isEqualTo(now.toString());
            assertThat(diningItem(items, open).path("bookingClosesLocal").asString()).isEqualTo(now.plusHours(1).toString());
            assertThat(diningItem(items, progress).path("bookingOpensLocal").asString())
                    .isEqualTo(now.toLocalDate().minusDays(2) + "T00:00");
            assertThat(diningItem(items, progress).path("bookingClosesLocal").asString()).isEqualTo(now.minusMinutes(31).toString());
            assertThat(diningItem(items, walkIn).path("bookingOpensLocal").isNull()).isTrue();
            assertThat(diningItem(items, walkIn).path("bookingClosesLocal").isNull()).isTrue();
        });
    }

    @Test
    void diningUsesVoyageTodayButPreservesStoredSessionTimezoneAndLocalTimes() throws Exception {
        withPassengerDining((voyage, now) -> {
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            var starts = now.toLocalDate().plusDays(1).atTime(12, 0);
            UUID id = diningSession(diningRestaurant("Timezone"), voyage, starts, starts.plusHours(1));
            var before = diningItem(body(call("GET", "/dining/sessions", cookie, null, null)).path("items"), id);
            jdbc.update("UPDATE voyage_voyage SET ship_timezone='Pacific/Honolulu' WHERE id=?", voyage);
            var after = body(call("GET", "/dining/sessions", cookie, null, null));
            assertThat(after.path("timezone").asString()).isEqualTo("Pacific/Honolulu");
            assertThat(after.path("today").asString()).isEqualTo(now.atZone(ZoneId.of("Asia/Kuala_Lumpur"))
                    .withZoneSameInstant(ZoneId.of("Pacific/Honolulu")).toLocalDate().toString());
            assertThat(diningItem(after.path("items"), id)).isEqualTo(before);
            assertThat(before.path("localStart").asString()).isEqualTo("12:00");
            assertThat(before.path("localEnd").asString()).isEqualTo("13:00");
            assertThat(before.path("timezone").asString()).isEqualTo("Asia/Kuala_Lumpur");
            assertThat(before.path("startsAt").asString()).isEqualTo(starts.toLocalDate() + "T04:00:00Z");
        });
    }

    @Test
    void diningRequiresAuthenticationRenewsActivityAndEndsIneligibleSessions() throws Exception {
        assertError(call("GET", "/dining/sessions", null, null, null), 401, "AUTHENTICATION_REQUIRED");
        var ada = login(csrf(null), NOVEMBER, ADA_PIN);
        String cookie = session(ada);
        jdbc.update("UPDATE passenger_session SET last_access_time=last_access_time-1000 WHERE session_id=?", cookie);
        long before = accessTime(cookie);
        assertThat(call("GET", "/dining/sessions", cookie, null, null).getStatus()).isEqualTo(200);
        assertThat(accessTime(cookie)).isGreaterThan(before);
        jdbc.update("UPDATE passenger_passenger SET participation_active=false WHERE id=?", passengerId("Ada"));
        var rejected = call("GET", "/dining/sessions", cookie, null, null);
        assertError(rejected, 401, "AUTHENTICATION_REQUIRED");
        assertThat(rejected.getHeader("Set-Cookie")).contains("Max-Age=0");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM passenger_session WHERE session_id=?", Integer.class, cookie)).isZero();
        assertError(call("GET", "/dining/sessions", cookie, null, null), 401, "AUTHENTICATION_REQUIRED");
    }

    @Test
    void reservationCreateReadAndRetryReturnTheSavedShapeAndCurrentSessionCounts() {
        withPassengerDining((voyage, now) -> {
            UUID ada = passengerId("Ada");
            UUID session = diningSession(diningRestaurant("Reservation"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            var input = reservationRequest(session, ada);
            long auditBefore = jdbc.queryForObject("SELECT count(*) FROM audit_event", Long.class);
            long before = accessTime(cookie);
            var response = reserve(cookie, input);
            assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(201);
            var saved = body(response);
            assertThat(saved.propertyNames()).containsExactlyInAnyOrder("id", "status", "revision", "session", "createdBy",
                    "manager", "attendees", "viewer", "addUntilLocal", "changeUntilLocal", "leavePreview");
            assertThat(saved.path("status").asString()).isEqualTo("ACTIVE");
            assertThat(saved.path("revision").asLong()).isZero();
            assertThat(saved.path("createdBy")).isEqualTo(mapper.valueToTree(Map.of("passengerId", ada,
                    "givenName", "Ada", "surname", "Fictional")));
            assertThat(saved.path("manager")).isEqualTo(saved.path("createdBy"));
            var expectedAttendee = new java.util.LinkedHashMap<String, Object>(Map.of("passengerId", ada,
                    "givenName", "Ada", "surname", "Fictional", "minor", false, "canManage", true, "status", "ACTIVE", "entered", false));
            expectedAttendee.put("releasedAt", null);
            assertThat(saved.path("attendees")).isEqualTo(mapper.valueToTree(List.of(expectedAttendee)));
            assertThat(saved.path("viewer")).isEqualTo(mapper.valueToTree(Map.of("passengerId", ada, "manager", true, "attendee", true)));
            assertThat(saved.path("session").path("seatsLeft").asInt()).isEqualTo(41);
            assertThat(saved.path("addUntilLocal").asString()).isEqualTo(now.toLocalDate().plusDays(1) + "T17:30");
            assertThat(saved.path("changeUntilLocal").asString()).isEqualTo(now.toLocalDate().plusDays(1) + "T18:00");
            assertThat(accessTime(cookie)).isGreaterThanOrEqualTo(before);
            String path = "/dining/reservations/" + saved.path("id").asString();
            assertThat(body(call("GET", path, cookie, null, null))).isEqualTo(saved);
            assertThat(body(reserve(cookie, input))).isEqualTo(saved);
            jdbc.update("UPDATE dining_session SET seats=43,booking_closes_local=? WHERE id=?",
                    now.toLocalDate().plusDays(1).atTime(17, 45), session);
            var current = body(call("GET", path, cookie, null, null));
            assertThat(current.path("session").path("seatsLeft").asInt()).isEqualTo(42);
            assertThat(current.path("addUntilLocal").asString()).endsWith("T17:45");
            assertThat(body(reserve(cookie, input))).isEqualTo(saved);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation WHERE session_id=?", Integer.class, session)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_attendee WHERE session_id=?", Integer.class, session)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?::uuid", Integer.class,
                    saved.path("id").asString())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT snapshot->'header'->>'status' FROM dining_reservation_history WHERE reservation_id=?::uuid",
                    String.class, saved.path("id").asString())).isEqualTo("ACTIVE");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?", Integer.class,
                    input.get("mutationId"))).isEqualTo(1);
            input.put("sessionId", UUID.randomUUID());
            assertError(reserve(cookie, input), 409, "REQUEST_ID_REUSED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event", Long.class)).isEqualTo(auditBefore);
        });
    }

    @Test
    void reservationRejectsMinorsInvalidAttendeeListsAndUnknownOrOtherVoyageSessions() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Eligibility"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            UUID gus = passengerId("Gus");
            String minor = session(login(csrf(null), NOVEMBER, "000006"));
            assertError(reserve(minor, reservationRequest(session, gus)), 403, "ADULT_REQUIRED");
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID ada = passengerId("Ada");
            var other = reservationRequest(session, ada);
            for (var attendees : List.of(List.of(), List.of(ada, ada),
                    java.util.stream.IntStream.range(0, 21).mapToObj(i -> UUID.randomUUID()).toList(), List.of("invalid"), List.of(1))) {
                other.put("attendeeIds", attendees);
                var invalid = reserve(cookie, other);
                assertError(invalid, 400, "INVALID_REQUEST");
                assertThat(body(invalid).path("fields").get(0).asString()).isEqualTo("attendeeIds");
            }
            assertError(reserve(cookie, reservationRequest(UUID.randomUUID(), ada)), 404, "SESSION_NOT_FOUND");
            UUID anotherVoyage = jdbc.queryForObject("SELECT voyage_id FROM passenger_booking_group WHERE booking_reference=?", UUID.class, DECEMBER);
            UUID otherSession = diningSession(diningRestaurant("Other voyage reservation"), anotherVoyage,
                    now.toLocalDate().plusDays(1).atTime(18, 0), now.toLocalDate().plusDays(1).atTime(20, 0));
            assertError(reserve(cookie, reservationRequest(otherSession, ada)), 404, "SESSION_NOT_FOUND");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation WHERE session_id=?", Integer.class, session)).isZero();
        });
    }

    @Test
    void passengerEligibilityUsesVoyageStartAndIgnoresLocation() {
        withPassengerDining((voyage, now) -> {
            UUID ada = passengerId("Ada");
            LocalDate start = now.toLocalDate().minusDays(1);
            jdbc.update("UPDATE passenger_passenger SET birth_date=? WHERE id=?", start.minusYears(18), ada);
            var people = authentication.eligibility(List.of(ada, passengerId("Ben"), passengerId("Cy"), passengerId("Faye"), passengerId("Gus")));
            assertThat(people).extracting(com.cruiseportal.passenger.api.PassengerAccess.Eligibility::adult)
                    .containsExactly(true, true, false, true, false);
            assertThat(people).extracting(com.cruiseportal.passenger.api.PassengerAccess.Eligibility::eligible)
                    .containsExactly(true, true, false, true, true);
            assertThat(people).allSatisfy(person -> assertThat(person.voyageId()).isEqualTo(voyage));
            jdbc.update("UPDATE passenger_passenger SET birth_date=? WHERE id=?", start.minusYears(18).plusDays(1), ada);
            assertThat(authentication.eligibility(List.of(ada)).getFirst().adult()).isFalse();
            jdbc.update("UPDATE voyage_voyage SET status='COMPLETED' WHERE id=?", voyage);
            assertThat(authentication.eligibility(List.of(ada, passengerId("Ben"))))
                    .allSatisfy(person -> assertThat(person.eligible()).isFalse());
        });
    }

    @Test
    void reservationBookingErrorsCarryAvailabilityAndEffectiveTimesAndSaveNothing() {
        withPassengerDining((voyage, now) -> {
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID ada = passengerId("Ada");
            for (String state : List.of("NOT_YET_OPEN", "CLOSED", "WALK_IN_ONLY", "STARTED")) {
                var start = "STARTED".equals(state) ? now.minusMinutes(1) : now.toLocalDate().plusDays(1).atTime(18, 0);
                var end = "STARTED".equals(state) ? now.plusMinutes(1) : start.plusHours(2);
                UUID session = diningSession(diningRestaurant(state), voyage, start, end);
                if ("NOT_YET_OPEN".equals(state)) {
                    jdbc.update("UPDATE dining_session SET booking_opens_local=? WHERE id=?", now.plusMinutes(1), session);
                } else if ("CLOSED".equals(state)) {
                    jdbc.update("UPDATE dining_session SET booking_closes_local=? WHERE id=?", now, session);
                } else if ("WALK_IN_ONLY".equals(state)) {
                    jdbc.update("UPDATE dining_session SET admission_type='WALK_IN_ONLY' WHERE id=?", session);
                }
                var input = reservationRequest(session, ada);
                var response = reserve(cookie, input);
                assertError(response, 409, "BOOKING_NOT_OPEN");
                assertThat(body(response).path("availability").asString()).isEqualTo("STARTED".equals(state) ? "CLOSED" : state);
                assertThat(body(response).has("bookingOpensLocal")).isTrue();
                assertThat(body(response).has("bookingClosesLocal")).isTrue();
                assertNoReservation(session, input.get("mutationId"));
            }
        });
    }

    @Test
    void reservationDiningLimitsUseReasonPrecedenceAndAllowBackToBackDifferentMeals() {
        withPassengerDining((voyage, now) -> {
            UUID ada = passengerId("Ada");
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            LocalDate day = now.toLocalDate().plusDays(1);
            UUID first = diningSession(diningRestaurant("First"), voyage, day.atTime(12, 0), day.atTime(14, 0));
            assertThat(reserve(cookie, reservationRequest(first, ada)).getStatus()).isEqualTo(201);
            assertDiningLimit(reserve(cookie, reservationRequest(first, ada)), ada, "ALREADY_IN_SESSION");
            UUID overlap = diningSession(diningRestaurant("Overlap"), voyage, day.atTime(13, 0), day.atTime(15, 0));
            assertDiningLimit(reserve(cookie, reservationRequest(overlap, ada)), ada, "OVERLAP");
            UUID later = diningSession(diningRestaurant("Later"), voyage, day.atTime(16, 0), day.atTime(17, 0));
            var rejectedInput = reservationRequest(later, ada);
            assertDiningLimit(reserve(cookie, rejectedInput), ada, "MEAL_LIMIT");
            assertNoReservation(later, rejectedInput.get("mutationId"));
            UUID backToBack = diningSession(diningRestaurant("Back to back"), voyage, day.atTime(14, 0), day.atTime(15, 0));
            jdbc.update("UPDATE dining_session SET meal_period='DINNER' WHERE id=?", backToBack);
            assertThat(reserve(cookie, reservationRequest(backToBack, ada)).getStatus()).isEqualTo(201);
            // Paid places do not count toward the complimentary meal limit.
            UUID paidRestaurant = diningRestaurant("Paid later");
            jdbc.update("UPDATE restaurant SET price_type='PAID' WHERE id=?", paidRestaurant);
            UUID paid = diningSession(paidRestaurant, voyage, day.atTime(17, 0), day.atTime(18, 0));
            UUID paidReservation = jdbc.queryForObject(
                    "INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id",
                    UUID.class, paid, ada, ada);
            jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                    paidReservation, paid, passengerId("Ben"));
            UUID complimentary = diningSession(diningRestaurant("Complimentary later"), voyage, day.atTime(18, 0), day.atTime(19, 0));
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            assertThat(reserve(ben, reservationRequest(complimentary, passengerId("Ben"))).getStatus()).isEqualTo(201);
        });
    }

    @Test
    void reservationReadIsPrivateAndListShowsMineAndOwnConflicts() {
        withPassengerDining((voyage, now) -> {
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            LocalDate day = now.toLocalDate().plusDays(1);
            UUID first = diningSession(diningRestaurant("Mine"), voyage, day.atTime(12, 0), day.atTime(14, 0));
            UUID overlap = diningSession(diningRestaurant("Own overlap"), voyage, day.atTime(13, 0), day.atTime(15, 0));
            UUID later = diningSession(diningRestaurant("Own meal limit"), voyage, day.atTime(16, 0), day.atTime(17, 0));
            var saved = body(reserve(ada, reservationRequest(first, passengerId("Ada"))));
            String path = "/dining/reservations/" + saved.path("id").asString();
            assertError(call("GET", path, ben, null, null), 404, "RESERVATION_NOT_FOUND");
            assertError(call("GET", "/dining/reservations/" + UUID.randomUUID(), ben, null, null), 404, "RESERVATION_NOT_FOUND");
            var window = body(call("GET", "/dining/sessions", ada, null, null));
            assertThat(window.path("viewer")).isEqualTo(mapper.valueToTree(Map.of("passengerId", passengerId("Ada"), "adult", true, "eligible", true)));
            var mine = diningItem(window.path("items"), first);
            assertThat(mine.path("mine")).isEqualTo(mapper.valueToTree(Map.of("reservationId", saved.path("id").asString(),
                    "manager", true, "attending", true, "attendeeNames", List.of(), "managerGivenName", "Ada")));
            assertThat(mine.path("seatsLeft").asInt()).isEqualTo(41);
            assertThat(mine.path("ownConflict").isNull()).isTrue();
            assertThat(diningItem(window.path("items"), overlap).path("ownConflict").path("reason").asString()).isEqualTo("OVERLAP");
            assertThat(diningItem(window.path("items"), later).path("ownConflict").path("reason").asString()).isEqualTo("MEAL_LIMIT");
            assertThat(diningItem(body(call("GET", "/dining/sessions", ben, null, null)).path("items"), first).path("mine").isNull()).isTrue();
            // Ben is ashore and remains eligible to reserve.
            assertThat(reserve(ben, reservationRequest(first, passengerId("Ben"))).getStatus()).isEqualTo(201);
            assertThat(body(call("GET", path, ada, null, null)).path("session").path("seatsLeft").asInt()).isEqualTo(40);
        });
    }

    @Test
    void reservationReadOrdersActiveAttendeesAndKeepsCancellationAccessPrivate() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Read roles"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            String gus = session(login(csrf(null), NOVEMBER, "000006"));
            var saved = body(reserve(ada, reservationRequest(session, passengerId("Ada"))));
            UUID id = UUID.fromString(saved.path("id").asString());
            String path = "/dining/reservations/" + id;
            // Prepare later-state rows directly. R-03 adds no group, transfer, or cancellation writes.
            for (String name : List.of("Faye", "Gus")) {
                jdbc.update("""
                        INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id,added_at)
                        VALUES (?,?,?,clock_timestamp() + ?::interval)
                        """, id, session, passengerId(name), "Faye".equals(name) ? "1 hour" : "-1 hour");
            }
            jdbc.update("UPDATE dining_reservation SET manager_id=? WHERE id=?", passengerId("Ben"), id);
            var read = body(call("GET", path, ben, null, null));
            assertThat(read.path("attendees")).extracting(person -> person.path("givenName").asString()).containsExactly("Ada", "Faye", "Gus");
            assertThat(read.path("attendees")).extracting(person -> person.path("minor").asBoolean()).containsExactly(false, false, true);
            assertThat(read.path("createdBy").path("givenName").asString()).isEqualTo("Ada");
            assertThat(read.path("manager").path("givenName").asString()).isEqualTo("Ben");
            assertThat(read.path("viewer").path("attendee").asBoolean()).isFalse();
            var mine = diningItem(body(call("GET", "/dining/sessions", ben, null, null)).path("items"), session).path("mine");
            assertThat(mine.path("manager").asBoolean()).isTrue();
            assertThat(mine.path("attending").asBoolean()).isFalse();
            assertThat(mine.path("attendeeNames")).extracting(JsonNode::asString).containsExactly("Ada", "Faye", "Gus");
            jdbc.update("UPDATE dining_reservation_attendee SET status='REMOVED',removed_at=clock_timestamp() WHERE reservation_id=? AND passenger_id=?",
                    id, passengerId("Ada"));
            assertError(call("GET", path, ada, null, null), 404, "RESERVATION_NOT_FOUND");
            jdbc.update("UPDATE dining_reservation SET status='CANCELLED',cancelled_at=clock_timestamp() WHERE id=?", id);
            jdbc.update("UPDATE dining_reservation_attendee SET status='CANCELLED' WHERE reservation_id=? AND status='ACTIVE'", id);
            for (String cookie : List.of(ben, faye, gus)) {
                var cancelled = call("GET", path, cookie, null, null);
                assertThat(cancelled.getStatus()).isEqualTo(200);
                assertThat(body(cancelled).path("status").asString()).isEqualTo("CANCELLED");
                assertThat(body(cancelled).path("attendees").size()).isZero();
            }
            assertError(call("GET", path, ada, null, null), 404, "RESERVATION_NOT_FOUND");
            assertThat(diningItem(body(call("GET", "/dining/sessions", ben, null, null)).path("items"), session).path("mine").isNull()).isTrue();
        });
    }

    @Test
    void reservationUniqueIndexFailureMapsToDiningLimitAndRollsBackTheNewHeader() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Duplicate guard"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            var saved = body(reserve(ada, reservationRequest(session, passengerId("Ada"))));
            // An inconsistent header/attendee state bypasses the rule query, but must still hit the final unique guard.
            jdbc.update("UPDATE dining_reservation SET status='CANCELLED',cancelled_at=clock_timestamp() WHERE id=?::uuid",
                    saved.path("id").asString());
            var input = reservationRequest(session, passengerId("Ada"));
            assertDiningLimit(reserve(ada, input), passengerId("Ada"), "ALREADY_IN_SESSION");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation WHERE session_id=?", Integer.class, session)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_attendee WHERE session_id=?", Integer.class, session)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?::uuid",
                    Integer.class, saved.path("id").asString())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?", Integer.class, input.get("mutationId"))).isZero();
        });
    }

    @Test
    void reservationFailureRollsBackAllRowsAndCapacityCountsOnlyActivePlaces() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Atomic"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            jdbc.update("UPDATE dining_session SET seats=1 WHERE id=?", session);
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            var input = reservationRequest(session, passengerId("Ada"));
            jdbc.execute("ALTER TABLE dining_passenger_receipt ADD CONSTRAINT r03_test_receipt_failure CHECK (result_status <> 201) NOT VALID");
            try {
                // The HTTP transaction marks its enclosing transaction for rollback on the injected database error.
                var failedRequest = new TransactionTemplate(manager);
                failedRequest.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
                var failed = failedRequest.execute(status -> {
                    try {
                        var unavailable = reserve(ada, input);
                        // Check the production rollback before the test rolls back its own savepoint.
                        assertNoReservation(session, input.get("mutationId"));
                        return unavailable;
                    } catch (Exception failure) {
                        throw new IllegalStateException(failure);
                    } finally {
                        status.setRollbackOnly();
                    }
                });
                assertError(failed, 503, "SERVICE_UNAVAILABLE");
            } finally {
                jdbc.execute("ALTER TABLE dining_passenger_receipt DROP CONSTRAINT r03_test_receipt_failure");
            }
            assertNoReservation(session, input.get("mutationId"));
            var response = reserve(ada, input);
            assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(201);
            var saved = body(response);
            assertThat(saved.path("session").path("availability").asString()).isEqualTo("FULL");
            var rejected = reservationRequest(session, passengerId("Ben"));
            var full = reserve(ben, rejected);
            assertError(full, 409, "NOT_ENOUGH_SEATS");
            assertThat(body(full).path("seatsLeft").asInt()).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?", Integer.class, rejected.get("mutationId"))).isZero();
            // Prepare later-state data without adding a cancellation route in R-03.
            jdbc.update("UPDATE dining_reservation_attendee SET status='REMOVED',removed_at=clock_timestamp() WHERE session_id=?", session);
            var current = body(call("GET", "/dining/reservations/" + saved.path("id").asString(), ada, null, null));
            assertThat(current.path("attendees").size()).isZero();
            assertThat(current.path("session").path("seatsLeft").asInt()).isEqualTo(1);
            assertThat(reserve(ben, rejected).getStatus()).isEqualTo(201);
        });
    }

    @Test
    void reservationRoutesRequireAuthenticationAndPostCsrfAndRenewReads() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Secure"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            var input = reservationRequest(session, passengerId("Ada"));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            assertError(call("POST", "/dining/reservations", ada, null, input), 403, "CSRF_INVALID");
            var anonymous = csrf(null);
            assertError(call("POST", "/dining/reservations", session(anonymous), token(anonymous), input), 401, "AUTHENTICATION_REQUIRED");
            assertError(call("GET", "/dining/reservations/" + UUID.randomUUID(), null, null, null), 401, "AUTHENTICATION_REQUIRED");
            var saved = body(reserve(ada, input));
            jdbc.update("UPDATE passenger_session SET last_access_time=last_access_time-1000 WHERE session_id=?", ada);
            long before = accessTime(ada);
            assertThat(call("GET", "/dining/reservations/" + saved.path("id").asString(), ada, null, null).getStatus()).isEqualTo(200);
            assertThat(accessTime(ada)).isGreaterThan(before);
            jdbc.update("UPDATE passenger_passenger SET participation_active=false WHERE id=?", passengerId("Ada"));
            assertError(call("GET", "/dining/reservations/" + saved.path("id").asString(), ada, null, null), 401, "AUTHENTICATION_REQUIRED");
        });
    }

    @Test
    void groupReservationStoresAttendeesInRequestOrderWithHistoryAndRetryReceipt() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Group"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            UUID ada = passengerId("Ada");
            UUID faye = passengerId("Faye");
            UUID gus = passengerId("Gus");
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            var input = reservationRequest(session, ada, faye, gus);
            var response = reserve(cookie, input);
            assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(201);
            var saved = body(response);
            assertThat(saved.path("createdBy").path("passengerId").asString()).isEqualTo(ada.toString());
            assertThat(saved.path("manager")).isEqualTo(saved.path("createdBy"));
            assertThat(saved.path("attendees")).extracting(person -> person.path("passengerId").asString())
                    .containsExactly(ada.toString(), faye.toString(), gus.toString());
            assertThat(saved.path("attendees")).extracting(person -> person.path("minor").asBoolean()).containsExactly(false, false, true);
            assertThat(saved.path("session").path("seatsLeft").asInt()).isEqualTo(39);
            UUID reservation = UUID.fromString(saved.path("id").asString());
            assertThat(jdbc.queryForList("SELECT passenger_id FROM dining_reservation_attendee WHERE reservation_id=? ORDER BY added_order",
                    UUID.class, reservation)).containsExactly(ada, faye, gus);
            assertThat(jdbc.queryForList("SELECT added_order FROM dining_reservation_attendee WHERE reservation_id=? ORDER BY added_order",
                    Long.class, reservation)).hasSize(3).isSorted().doesNotHaveDuplicates();
            assertThat(jdbc.queryForObject("SELECT jsonb_array_length(snapshot->'attendees') FROM dining_reservation_history WHERE reservation_id=?",
                    Integer.class, reservation)).isEqualTo(3);
            assertThat(body(reserve(cookie, input))).isEqualTo(saved);
            assertThat(body(call("GET", "/dining/reservations/" + reservation, cookie, null, null))).isEqualTo(saved);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation WHERE session_id=?", Integer.class, session)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?", Integer.class, reservation)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?",
                    Integer.class, input.get("mutationId"))).isEqualTo(1);
            input.put("attendeeIds", List.of(gus, faye, ada));
            assertError(reserve(cookie, input), 409, "REQUEST_ID_REUSED");
            input.put("attendeeIds", List.of());
            assertError(reserve(cookie, input), 409, "REQUEST_ID_REUSED");
        });
    }

    @Test
    void groupReservationAcceptsTwentyDistinctAttendeesAndRetainsTheirUnsortedRequestOrder() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Twenty attendees"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            UUID ada = passengerId("Ada");
            UUID group = authentication.eligibility(List.of(ada)).getFirst().bookingGroupId();
            var attendees = new java.util.ArrayList<>(jdbc.queryForList("""
                    INSERT INTO passenger_passenger(booking_group_id,given_name,surname,birth_date,participation_active,onboard)
                    SELECT ?,'Fictional ' || n,'Group member',DATE '1990-01-01',true,true FROM generate_series(1,19) n RETURNING id
                    """, UUID.class, group));
            attendees.add(ada);
            attendees.sort(java.util.Comparator.reverseOrder());
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            var input = reservationRequest(session, attendees.toArray(UUID[]::new));
            var response = reserve(cookie, input);
            assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(201);
            var saved = body(response);
            assertThat(saved.path("attendees")).extracting(person -> UUID.fromString(person.path("passengerId").asString()))
                    .containsExactlyElementsOf(attendees);
            assertThat(saved.path("session").path("seatsLeft").asInt()).isEqualTo(22);
            assertThat(jdbc.queryForList("SELECT passenger_id FROM dining_reservation_attendee WHERE reservation_id=?::uuid ORDER BY added_order",
                    UUID.class, saved.path("id").asString())).containsExactlyElementsOf(attendees);
        });
    }

    @Test
    void managerWithoutASeatCanReadAndManageWhileOnlyAttendeesConsumeCapacityAndDiningLimits() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Manager only"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            UUID ada = passengerId("Ada");
            UUID faye = passengerId("Faye");
            UUID gus = passengerId("Gus");
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            // A manager's existing dinner must not prevent a reservation for other people.
            UUID own = diningSession(diningRestaurant("Manager dinner"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            assertThat(reserve(cookie, reservationRequest(own, ada)).getStatus()).isEqualTo(201);
            jdbc.update("UPDATE dining_session SET seats=2 WHERE id=?", session);
            var response = reserve(cookie, reservationRequest(session, faye, gus));
            assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(201);
            var saved = body(response);
            assertThat(saved.path("viewer")).isEqualTo(mapper.valueToTree(Map.of("passengerId", ada, "manager", true, "attendee", false)));
            assertThat(saved.path("attendees")).extracting(person -> person.path("passengerId").asString())
                    .containsExactly(faye.toString(), gus.toString());
            assertThat(saved.path("session").path("seatsLeft").asInt()).isZero();
            var list = body(call("GET", "/dining/sessions", cookie, null, null));
            var mine = diningItem(list.path("items"), session).path("mine");
            assertThat(mine.path("manager").asBoolean()).isTrue();
            assertThat(mine.path("attending").asBoolean()).isFalse();
            assertThat(mine.path("attendeeNames")).extracting(JsonNode::asString).containsExactly("Faye", "Gus");
            String path = "/dining/reservations/" + saved.path("id").asString();
            assertThat(body(call("GET", path, cookie, null, null))).isEqualTo(saved);
            String minor = session(login(csrf(null), NOVEMBER, "000006"));
            var attendeeRead = call("GET", path, minor, null, null);
            assertThat(attendeeRead.getStatus()).isEqualTo(200);
            assertThat(body(attendeeRead).path("viewer").path("manager").asBoolean()).isFalse();
            assertThat(body(attendeeRead).path("viewer").path("attendee").asBoolean()).isTrue();
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            assertError(call("GET", path, ben, null, null), 404, "RESERVATION_NOT_FOUND");
        });
    }

    @Test
    void groupReservationAllowsAshoreAndMinorOnlyAttendees() {
        withPassengerDining((voyage, now) -> {
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            for (String name : List.of("Ben", "Gus")) {
                UUID session = diningSession(diningRestaurant("Eligible " + name), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                        now.toLocalDate().plusDays(1).atTime(20, 0));
                var response = reserve(cookie, reservationRequest(session, passengerId(name)));
                assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(201);
                assertThat(body(response).path("viewer").path("attendee").asBoolean()).isFalse();
                assertThat(body(response).path("attendees")).hasSize(1);
                assertThat(body(response).path("attendees").get(0).path("givenName").asString()).isEqualTo(name);
            }
        });
    }

    @Test
    void groupEligibilityReportsEveryFailureBeforeDiningLimitsAndCapacityAndSavesNothing() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Group eligibility"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID ada = passengerId("Ada");
            UUID dee = passengerId("Dee");
            UUID cy = passengerId("Cy");
            UUID unknown = UUID.randomUUID();
            jdbc.update("UPDATE dining_session SET seats=1 WHERE id=?", session);
            assertThat(reserve(cookie, reservationRequest(session, ada)).getStatus()).isEqualTo(201);
            UUID target = diningSession(diningRestaurant("Rejected group"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            jdbc.update("UPDATE dining_session SET seats=1 WHERE id=?", target);
            var input = reservationRequest(target, ada, dee, cy, unknown);
            var response = reserve(cookie, input);
            assertError(response, 409, "ATTENDEE_NOT_ELIGIBLE");
            assertThat(body(response).path("attendees")).isEqualTo(mapper.valueToTree(List.of(
                    Map.of("passengerId", dee, "reason", "NOT_IN_GROUP"), Map.of("passengerId", cy, "reason", "NOT_ELIGIBLE"),
                    Map.of("passengerId", unknown, "reason", "NOT_IN_GROUP"))));
            assertNoReservation(target, input.get("mutationId"));
        });
    }

    @Test
    void groupDiningLimitsReportAllConflictingAttendeesBeforeCapacityAndSaveNothing() {
        withPassengerDining((voyage, now) -> {
            UUID existing = diningSession(diningRestaurant("Existing group dinner"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(19, 0));
            UUID target = diningSession(diningRestaurant("Later group dinner"), voyage, now.toLocalDate().plusDays(1).atTime(20, 0),
                    now.toLocalDate().plusDays(1).atTime(21, 0));
            jdbc.update("UPDATE dining_session SET meal_period='DINNER' WHERE id IN (?,?)", existing, target);
            jdbc.update("UPDATE dining_session SET seats=1 WHERE id=?", target);
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID ada = passengerId("Ada");
            UUID faye = passengerId("Faye");
            UUID gus = passengerId("Gus");
            assertThat(reserve(cookie, reservationRequest(existing, faye)).getStatus()).isEqualTo(201);
            var input = reservationRequest(target, ada, faye, gus);
            var response = reserve(cookie, input);
            assertDiningLimit(response, faye, "MEAL_LIMIT");
            assertThat(body(response).path("attendees")).hasSize(1);
            assertNoReservation(target, input.get("mutationId"));
            assertThat(reserve(cookie, reservationRequest(existing, gus)).getStatus()).isEqualTo(201);
            input.put("mutationId", UUID.randomUUID());
            response = reserve(cookie, input);
            assertError(response, 409, "DINING_LIMIT");
            assertThat(body(response).path("attendees")).extracting(person -> person.path("passengerId").asString())
                    .containsExactly(faye.toString(), gus.toString());
            assertThat(body(response).path("attendees")).extracting(person -> person.path("reason").asString())
                    .containsExactly("MEAL_LIMIT", "MEAL_LIMIT");
            assertNoReservation(target, input.get("mutationId"));
        });
    }

    @Test
    void groupReservationRejectsThreePeopleWhenTwoSeatsRemainAndSavesNothing() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Group capacity"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            jdbc.update("UPDATE dining_session SET seats=3 WHERE id=?", session);
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            assertThat(reserve(cookie, reservationRequest(session, passengerId("Ben"))).getStatus()).isEqualTo(201);
            var input = reservationRequest(session, passengerId("Ada"), passengerId("Faye"), passengerId("Gus"));
            var response = reserve(cookie, input);
            assertError(response, 409, "NOT_ENOUGH_SEATS");
            assertThat(body(response).path("seatsLeft").asInt()).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation WHERE session_id=?", Integer.class, session)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_attendee WHERE session_id=?", Integer.class, session)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE snapshot->'header'->>'session_id'=?",
                    Integer.class, session.toString())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?",
                    Integer.class, input.get("mutationId"))).isZero();
        });
    }

    @Test
    void diningGroupReturnsOnlyEligibleGroupMembersWithFlagsActorFirstAndNoOtherReservationDetails() {
        withPassengerDining((voyage, now) -> {
            String cookie = session(login(csrf(null), NOVEMBER, BEN_PIN));
            long before = accessTime(cookie);
            var response = call("GET", "/dining/group", cookie, null, null);
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
            assertThat(accessTime(cookie)).isGreaterThanOrEqualTo(before);
            var items = body(response).path("items");
            assertThat(items).extracting(person -> person.path("givenName").asString()).containsExactly("Ben", "Ada", "Faye", "Gus");
            assertThat(items).allSatisfy(person -> assertThat(person.propertyNames())
                    .containsExactlyInAnyOrder("passengerId", "givenName", "surname", "minor", "onboard", "viewer"));
            assertThat(items).extracting(person -> person.path("viewer").asBoolean()).containsExactly(true, false, false, false);
            assertThat(items).extracting(person -> person.path("minor").asBoolean()).containsExactly(false, false, false, true);
            assertThat(items.get(0).path("onboard").asBoolean()).isFalse();
            assertThat(items.get(1).path("onboard").asBoolean()).isTrue();
            UUID faye = passengerId("Faye");
            UUID gus = passengerId("Gus");
            jdbc.update("UPDATE passenger_passenger SET given_name='Same',surname='Zulu' WHERE id=?", faye);
            jdbc.update("UPDATE passenger_passenger SET given_name='Same',surname='Alpha' WHERE id=?", gus);
            assertThat(body(call("GET", "/dining/group", cookie, null, null)).path("items"))
                    .extracting(person -> person.path("passengerId").asString())
                    .containsExactly(passengerId("Ben").toString(), passengerId("Ada").toString(), gus.toString(), faye.toString());
            String minor = session(login(csrf(null), NOVEMBER, "000006"));
            assertError(call("GET", "/dining/group", minor, null, null), 403, "ADULT_REQUIRED");
            assertError(call("GET", "/dining/group", null, null, null), 401, "AUTHENTICATION_REQUIRED");
            jdbc.update("UPDATE passenger_passenger SET participation_active=false WHERE id=?", passengerId("Ben"));
            assertError(call("GET", "/dining/group", cookie, null, null), 401, "AUTHENTICATION_REQUIRED");
        });
    }

    @Test
    void transferUpdatesManagerRetainsCreatorAndAttendeesAndRecordsHistory() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Transfer"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            UUID ada = passengerId("Ada");
            UUID faye = passengerId("Faye");
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String fayeCookie = session(login(csrf(null), NOVEMBER, "000005"));
            var saved = body(reserve(cookie, reservationRequest(session, ada, faye, passengerId("Gus"))));
            UUID id = UUID.fromString(saved.path("id").asString());
            var input = transferRequest(0, faye);
            var response = transfer(cookie, id, input);
            assertThat(response.getStatus()).isEqualTo(200);
            var result = body(response);
            assertThat(result.path("revision").asLong()).isEqualTo(1);
            assertThat(result.path("createdBy").path("passengerId").asString()).isEqualTo(ada.toString());
            assertThat(result.path("manager").path("passengerId").asString()).isEqualTo(faye.toString());
            assertThat((Object) result.path("attendees")).isEqualTo(saved.path("attendees"));
            assertThat(result.path("attendees")).extracting(person -> person.path("canManage").asBoolean())
                    .containsExactly(true, true, false);
            assertThat(result.path("viewer").path("manager").asBoolean()).isFalse();
            assertThat(result.path("viewer").path("attendee").asBoolean()).isTrue();
            assertThat(result.path("session").path("seatsLeft").asInt()).isEqualTo(saved.path("session").path("seatsLeft").asInt());
            assertThat((Object) body(call("GET", "/dining/reservations/" + id, cookie, null, null))).isEqualTo(result);
            var newManager = body(call("GET", "/dining/reservations/" + id, fayeCookie, null, null));
            assertThat(newManager.path("viewer").path("manager").asBoolean()).isTrue();
            assertThat(jdbc.queryForList("SELECT action FROM dining_reservation_history WHERE reservation_id=? ORDER BY revision",
                    String.class, id)).containsExactly("CREATE", "TRANSFER");
            var history = mapper.readTree(jdbc.queryForObject("""
                    SELECT snapshot FROM dining_reservation_history WHERE reservation_id=? AND revision=1 AND actor_passenger_id=?
                    """, String.class, id, ada));
            assertThat(history.path("header").path("manager_id").asString()).isEqualTo(faye.toString());
            assertThat(history.path("header").path("created_by").asString()).isEqualTo(ada.toString());
            assertThat(history.path("attendees").size()).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT operation FROM dining_passenger_receipt WHERE passenger_id=? AND mutation_id=?",
                    String.class, ada, input.get("mutationId"))).isEqualTo("TRANSFER_RESERVATION");
        });
    }

    @Test
    void transferRejectsMinorNonAttendeeInactiveSelfUnknownAndRemovedCandidatesWithCurrentReservation() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Transfer eligibility"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            var saved = body(reserve(cookie, reservationRequest(session, passengerId("Ada"), passengerId("Faye"), passengerId("Gus"))));
            UUID id = UUID.fromString(saved.path("id").asString());
            jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                    id, session, passengerId("Cy"));
            for (UUID candidate : List.of(passengerId("Gus"), passengerId("Ben"), passengerId("Cy"), passengerId("Ada"), UUID.randomUUID())) {
                var input = transferRequest(0, candidate);
                var response = transfer(cookie, id, input);
                assertError(response, 409, "MANAGER_NOT_ELIGIBLE");
                var current = body(call("GET", "/dining/reservations/" + id, cookie, null, null));
                assertThat((Object) body(response).path("reservation")).isEqualTo(current);
                assertThat(current.path("attendees")).extracting(person -> person.path("canManage").asBoolean())
                        .containsExactly(true, true, false, false);
                assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?",
                        Integer.class, input.get("mutationId"))).isZero();
            }
            jdbc.update("UPDATE dining_reservation_attendee SET status='REMOVED',removed_at=clock_timestamp() WHERE reservation_id=? AND passenger_id=?",
                    id, passengerId("Faye"));
            var removed = transfer(cookie, id, transferRequest(0, passengerId("Faye")));
            assertError(removed, 409, "MANAGER_NOT_ELIGIBLE");
            assertThat(body(removed).path("reservation").path("attendees")).extracting(person -> person.path("givenName").asString())
                    .containsExactly("Ada", "Gus", "Cy");
            assertThat(jdbc.queryForObject("SELECT revision FROM dining_reservation WHERE id=?", Long.class, id)).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?", Integer.class, id)).isEqualTo(1);
        });
    }

    @Test
    void transferRequiresAnAdultManagerAndPreservesReadPrivacy() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Transfer permission"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            String gus = session(login(csrf(null), NOVEMBER, "000006"));
            var saved = body(reserve(ada, reservationRequest(session, passengerId("Ada"), passengerId("Faye"), passengerId("Gus"))));
            UUID id = UUID.fromString(saved.path("id").asString());
            assertError(transfer(faye, id, transferRequest(0, passengerId("Ada"))), 403, "NOT_MANAGER");
            assertError(transfer(ben, id, transferRequest(0, passengerId("Faye"))), 404, "RESERVATION_NOT_FOUND");
            assertError(transfer(ada, UUID.randomUUID(), transferRequest(0, passengerId("Faye"))), 404, "RESERVATION_NOT_FOUND");
            jdbc.update("UPDATE dining_reservation SET manager_id=? WHERE id=?", passengerId("Gus"), id);
            assertError(transfer(gus, id, transferRequest(0, passengerId("Faye"))), 403, "NOT_MANAGER");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?", Integer.class, id)).isEqualTo(1);
            jdbc.update("UPDATE dining_reservation SET manager_id=? WHERE id=?", passengerId("Ada"), id);
            String csrfToken = token(csrf(ada));
            jdbc.update("UPDATE passenger_passenger SET participation_active=false WHERE id=?", passengerId("Ada"));
            assertError(call("POST", "/dining/reservations/" + id + "/transfer", ada, csrfToken,
                    transferRequest(0, passengerId("Faye"))), 401, "AUTHENTICATION_REQUIRED");
        });
    }

    @Test
    void transferRejectsCancelledReservationsAndClosesAtScheduledStart() {
        withPassengerDining((voyage, now) -> {
            var start = now.toLocalDate().plusDays(1).atTime(18, 0);
            UUID session = diningSession(diningRestaurant("Transfer cutoff"), voyage, start, start.plusHours(2));
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            var saved = body(reserve(cookie, reservationRequest(session, passengerId("Ada"), passengerId("Faye"))));
            UUID id = UUID.fromString(saved.path("id").asString());
            jdbc.update("UPDATE dining_reservation SET status='CANCELLED',cancelled_at=clock_timestamp() WHERE id=?", id);
            assertError(transfer(cookie, id, transferRequest(0, passengerId("Faye"))), 409, "RESERVATION_CANCELLED");
            jdbc.update("UPDATE dining_reservation SET status='ACTIVE',cancelled_at=null WHERE id=?", id);
            // Move the fixture schedule to the test clock so authentication sessions stay within their expiry window.
            jdbc.update("UPDATE dining_session SET session_date=?,local_start=?,local_end=? WHERE id=?",
                    now.toLocalDate(), now.toLocalTime(), now.plusMinutes(1).toLocalTime(), session);
            var instant = now.atZone(ZoneId.of("Asia/Kuala_Lumpur")).toInstant();
            doReturn(Timestamp.from(instant)).when(jdbc).queryForObject("SELECT clock_timestamp()", Timestamp.class);
            assertError(transfer(cookie, id, transferRequest(0, passengerId("Faye"))), 409, "CHANGE_CLOSED");
            doReturn(Timestamp.from(instant.plusSeconds(1))).when(jdbc).queryForObject("SELECT clock_timestamp()", Timestamp.class);
            assertError(transfer(cookie, id, transferRequest(0, passengerId("Faye"))), 409, "CHANGE_CLOSED");
            doReturn(Timestamp.from(instant.minusSeconds(1))).when(jdbc).queryForObject("SELECT clock_timestamp()", Timestamp.class);
            assertThat(transfer(cookie, id, transferRequest(0, passengerId("Faye"))).getStatus()).isEqualTo(200);
        });
    }

    @Test
    void transferReturnsCurrentRevisionAndReplaysStoredBodyAfterFurtherChanges() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Transfer retries"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            UUID ada = passengerId("Ada");
            UUID faye = passengerId("Faye");
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String fayeCookie = session(login(csrf(null), NOVEMBER, "000005"));
            var create = reservationRequest(session, ada, faye);
            UUID id = UUID.fromString(body(reserve(cookie, create)).path("id").asString());
            var input = transferRequest(0, faye);
            var response = transfer(cookie, id, input);
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(transfer(fayeCookie, id, transferRequest(1, ada)).getStatus()).isEqualTo(200);
            var replay = transfer(cookie, id, input);
            assertThat(replay.getStatus()).isEqualTo(200);
            assertThat(replay.getContentAsString()).isEqualTo(response.getContentAsString());
            var current = body(call("GET", "/dining/reservations/" + id, cookie, null, null));
            var staleInput = transferRequest(0, faye);
            var stale = transfer(cookie, id, staleInput);
            assertError(stale, 409, "REVISION_CONFLICT");
            assertThat((Object) body(stale).path("reservation")).isEqualTo(current);
            assertThat(current.path("revision").asLong()).isEqualTo(2);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?",
                    Integer.class, staleInput.get("mutationId"))).isZero();
            input.put("expectedRevision", 2);
            assertError(transfer(cookie, id, input), 409, "REQUEST_ID_REUSED");
            input.put("expectedRevision", 0);
            input.put("newManagerId", ada);
            assertError(transfer(cookie, id, input), 409, "REQUEST_ID_REUSED");
            input.put("newManagerId", faye);
            assertError(transfer(cookie, UUID.randomUUID(), input), 409, "REQUEST_ID_REUSED");
            input.put("mutationId", create.get("mutationId"));
            assertError(transfer(cookie, id, input), 409, "REQUEST_ID_REUSED");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?", Integer.class, id)).isEqualTo(3);
            staleInput.put("expectedRevision", 2);
            assertThat(transfer(cookie, id, staleInput).getStatus()).isEqualTo(200);
        });
    }

    @Test
    void nonAttendingManagerGetsTransferResultAndReceiptButLosesLaterReadAccess() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Transfer without seat"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID id = UUID.fromString(body(reserve(cookie, reservationRequest(session, passengerId("Ben")))).path("id").asString());
            // Ben is ashore but remains eligible to manage an active place.
            var input = transferRequest(0, passengerId("Ben"));
            var response = transfer(cookie, id, input);
            assertThat(response.getStatus()).isEqualTo(200);
            var result = body(response);
            assertThat(result.path("viewer").path("manager").asBoolean()).isFalse();
            assertThat(result.path("viewer").path("attendee").asBoolean()).isFalse();
            assertThat(result.path("session").path("mine").isNull()).isTrue();
            assertError(call("GET", "/dining/reservations/" + id, cookie, null, null), 404, "RESERVATION_NOT_FOUND");
            var replay = transfer(cookie, id, input);
            assertThat(replay.getStatus()).isEqualTo(200);
            assertThat(replay.getContentAsString()).isEqualTo(response.getContentAsString());
            assertError(transfer(cookie, id, transferRequest(1, passengerId("Ben"))), 404, "RESERVATION_NOT_FOUND");
        });
    }

    @Test
    void transferRequiresAuthenticationCsrfAndValidRequestFields() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Transfer validation"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID id = UUID.fromString(body(reserve(cookie, reservationRequest(session, passengerId("Ada"), passengerId("Faye"))))
                    .path("id").asString());
            String path = "/dining/reservations/" + id + "/transfer";
            var input = transferRequest(0, passengerId("Faye"));
            assertError(call("POST", path, cookie, null, input), 403, "CSRF_INVALID");
            var anonymous = csrf(null);
            assertError(call("POST", path, session(anonymous), token(anonymous), input), 401, "AUTHENTICATION_REQUIRED");
            for (Object invalid : List.of(-1, 0.5, "0")) {
                input.put("expectedRevision", invalid);
                assertError(transfer(cookie, id, input), 400, "INVALID_REQUEST");
            }
            for (String field : List.of("mutationId", "expectedRevision", "newManagerId")) {
                var missing = transferRequest(0, passengerId("Faye"));
                missing.remove(field);
                assertError(transfer(cookie, id, missing), 400, "INVALID_REQUEST");
            }
            input = transferRequest(0, passengerId("Faye"));
            input.put("newManagerId", "invalid");
            assertError(transfer(cookie, id, input), 400, "INVALID_REQUEST");
            assertError(call("POST", "/dining/reservations/invalid/transfer", cookie, token(csrf(cookie)), input), 400, "INVALID_REQUEST");
        });
    }

    @Test
    void transferReceiptFailureRollsBackHeaderRevisionAndHistoryAndAllowsRetry() {
        withPassengerDining((voyage, now) -> {
            UUID session = diningSession(diningRestaurant("Atomic transfer"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String cookie = session(login(csrf(null), NOVEMBER, ADA_PIN));
            var saved = body(reserve(cookie, reservationRequest(session, passengerId("Ada"), passengerId("Faye"))));
            UUID id = UUID.fromString(saved.path("id").asString());
            var input = transferRequest(0, passengerId("Faye"));
            jdbc.execute("ALTER TABLE dining_passenger_receipt ADD CONSTRAINT r05_test_receipt_failure CHECK (result_status <> 200) NOT VALID");
            try {
                var failedRequest = new TransactionTemplate(manager);
                failedRequest.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
                var failed = failedRequest.execute(status -> {
                    try {
                        var unavailable = transfer(cookie, id, input);
                        assertThat((Object) body(call("GET", "/dining/reservations/" + id, cookie, null, null))).isEqualTo(saved);
                        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE reservation_id=?",
                                Integer.class, id)).isEqualTo(1);
                        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?",
                                Integer.class, input.get("mutationId"))).isZero();
                        return unavailable;
                    } catch (Exception failure) {
                        throw new IllegalStateException(failure);
                    } finally {
                        status.setRollbackOnly();
                    }
                });
                assertError(failed, 503, "SERVICE_UNAVAILABLE");
            } finally {
                jdbc.execute("ALTER TABLE dining_passenger_receipt DROP CONSTRAINT r05_test_receipt_failure");
            }
            assertThat(transfer(cookie, id, input).getStatus()).isEqualTo(200);
        });
    }

    @Test
    void addAcceptsAnAshoreAdultAndClosesBeforeRemovalAndCancellation() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Add cutoff"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"))));
            var added = change(ada, id, "/attendees", addRequest(0, passengerId("Ben")));
            assertThat(added.getStatus()).isEqualTo(200);
            assertThat(body(added).propertyNames()).containsExactly("reservation");
            assertThat(body(added).path("reservation").path("attendees")).extracting(p -> p.path("givenName").asString())
                    .containsExactly("Ada", "Ben");
            assertThat(body(added).path("reservation").path("session").path("seatsLeft").asInt()).isEqualTo(40);
            jdbc.update("UPDATE dining_session SET booking_closes_local=? WHERE id=?", now, slot);
            var failed = addRequest(1, passengerId("Faye"));
            assertError(change(ada, id, "/attendees", failed), 409, "ADD_CLOSED");
            assertNoReceipt(failed);
            assertThat(change(ada, id, removePath("Ben"), changeRequest(1)).getStatus()).isEqualTo(200);
            assertThat(change(ada, id, "/cancel", changeRequest(2)).getStatus()).isEqualTo(200);
            assertHistory(id, "CREATE", "ADD", "REMOVE", "CANCEL");
        });
    }

    @Test
    void removingAnAttendeeReleasesTheSeatAndReadAccessImmediately() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Remove"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String gus = session(login(csrf(null), NOVEMBER, "000006"));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"), passengerId("Gus"))));
            var response = change(ada, id, removePath("Gus"), changeRequest(0));
            assertThat(response.getStatus()).isEqualTo(200);
            var current = body(response).path("reservation");
            assertThat(current.path("attendees")).extracting(p -> p.path("givenName").asString()).containsExactly("Ada");
            assertThat(current.path("session").path("seatsLeft").asInt()).isEqualTo(41);
            var listed = diningItem(body(call("GET", "/dining/sessions", gus, null, null)).path("items"), slot);
            assertThat(listed.path("mine").isNull()).isTrue();
            assertThat(listed.path("seatsLeft").asInt()).isEqualTo(41);
            assertError(call("GET", "/dining/reservations/" + id, gus, null, null), 404, "RESERVATION_NOT_FOUND");
            assertThat(jdbc.queryForObject("SELECT status FROM dining_reservation_attendee WHERE reservation_id=? AND passenger_id=?",
                    String.class, id, passengerId("Gus"))).isEqualTo("REMOVED");
            assertThat(jdbc.queryForObject("SELECT removed_at IS NOT NULL FROM dining_reservation_attendee WHERE reservation_id=? AND passenger_id=?",
                    Boolean.class, id, passengerId("Gus"))).isTrue();
            assertHistory(id, "CREATE", "REMOVE");
        });
    }

    @Test
    void adultAttendeesCanLeaveButMinorsAndNonManagersCannotChangeOthers() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Leave permissions"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            String gus = session(login(csrf(null), NOVEMBER, "000006"));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"), passengerId("Faye"), passengerId("Gus"))));
            var preview = body(call("GET", "/dining/reservations/" + id, faye, null, null)).path("leavePreview");
            assertThat(preview.path("successor").isNull()).isTrue();
            assertThat(preview.path("cancels").asBoolean()).isFalse();
            assertThat(preview.path("losing").isEmpty()).isTrue();
            assertError(change(gus, id, removePath("Gus"), changeRequest(0)), 403, "ADULT_REQUIRED");
            assertError(change(faye, id, removePath("Gus"), changeRequest(0)), 403, "NOT_MANAGER");
            assertError(change(faye, id, "/attendees", addRequest(0, passengerId("Ben"))), 403, "NOT_MANAGER");
            assertError(change(faye, id, "/cancel", changeRequest(0)), 403, "NOT_MANAGER");
            var input = changeRequest(0);
            var left = change(faye, id, removePath("Faye"), input);
            assertThat(left.getStatus()).isEqualTo(200);
            assertThat(body(left).has("reservation")).isTrue();
            assertThat(body(left).path("reservation").isNull()).isTrue();
            assertThat(change(faye, id, removePath("Faye"), input).getContentAsString()).isEqualTo(left.getContentAsString());
            assertError(call("GET", "/dining/reservations/" + id, faye, null, null), 404, "RESERVATION_NOT_FOUND");
            assertHistory(id, "CREATE", "LEAVE");
        });
    }

    @Test
    void managerLeaveSelectsTheEarliestAddedEligibleAdultAndKeepsMinorPlaces() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Succession"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            var created = reserve(ada, reservationRequest(slot, passengerId("Ada"), passengerId("Gus"), passengerId("Faye"), passengerId("Ben")));
            UUID id = reservationId(created);
            assertThat(body(created).path("leavePreview").path("successor").path("givenName").asString()).isEqualTo("Faye");
            assertThat(body(created).path("leavePreview").path("cancels").asBoolean()).isFalse();
            assertThat(body(created).path("leavePreview").path("losing").size()).isZero();
            var result = change(ada, id, removePath("Ada"), changeRequest(0));
            assertThat(result.getStatus()).isEqualTo(200);
            assertThat(body(result).path("reservation").isNull()).isTrue();
            var current = body(call("GET", "/dining/reservations/" + id, faye, null, null));
            assertThat(current.path("manager").path("givenName").asString()).isEqualTo("Faye");
            assertThat(current.path("createdBy").path("givenName").asString()).isEqualTo("Ada");
            assertThat(current.path("attendees")).extracting(p -> p.path("givenName").asString()).containsExactly("Gus", "Faye", "Ben");
            assertThat(current.path("revision").asLong()).isEqualTo(2);
            assertHistory(id, "CREATE", "LEAVE", "SUCCESSION");
            assertThat(jdbc.queryForList("SELECT actor_passenger_id FROM dining_reservation_history WHERE reservation_id=? ORDER BY revision",
                    UUID.class, id)).containsOnly(passengerId("Ada"));
            assertThat(jdbc.queryForList("SELECT snapshot->'header'->>'manager_id' FROM dining_reservation_history WHERE reservation_id=? ORDER BY revision",
                    String.class, id)).containsExactly(passengerId("Ada").toString(), passengerId("Ada").toString(), passengerId("Faye").toString());
        });
    }

    @Test
    void managerLeavePrefersTheCreatorOverAnEarlierAddedEligibleAdult() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Creator first"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ben"), passengerId("Faye"), passengerId("Ada"))));
            assertThat(transfer(ada, id, transferRequest(0, passengerId("Faye"))).getStatus()).isEqualTo(200);
            var preview = body(call("GET", "/dining/reservations/" + id, faye, null, null)).path("leavePreview");
            assertThat(preview.path("successor").path("givenName").asString()).isEqualTo("Ada");
            assertThat(change(faye, id, removePath("Faye"), changeRequest(1)).getStatus()).isEqualTo(200);
            assertThat(body(call("GET", "/dining/reservations/" + id, ada, null, null)).path("manager").path("givenName").asString()).isEqualTo("Ada");
            assertHistory(id, "CREATE", "TRANSFER", "LEAVE", "SUCCESSION");
        });
    }

    @Test
    void managerLeaveSkipsIneligibleAdultsWhenSelectingTheSuccessor() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Eligible successor"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"), passengerId("Faye"), passengerId("Ben"), passengerId("Gus"))));
            jdbc.update("UPDATE passenger_passenger SET participation_active=false WHERE id=?", passengerId("Faye"));
            var preview = body(call("GET", "/dining/reservations/" + id, ada, null, null)).path("leavePreview");
            assertThat(preview.path("successor").path("givenName").asString()).isEqualTo("Ben");
            assertThat(change(ada, id, removePath("Ada"), changeRequest(0)).getStatus()).isEqualTo(200);
            assertThat(body(call("GET", "/dining/reservations/" + id, ben, null, null)).path("manager").path("givenName").asString()).isEqualTo("Ben");
        });
    }

    @Test
    void managerLeaveWithoutASuccessorCancelsRemainingPlacesAndNamesThemInThePreview() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("No successor"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String gus = session(login(csrf(null), NOVEMBER, "000006"));
            var created = reserve(ada, reservationRequest(slot, passengerId("Ada"), passengerId("Gus")));
            UUID id = reservationId(created);
            var preview = body(created).path("leavePreview");
            assertThat(preview.path("successor").isNull()).isTrue();
            assertThat(preview.path("cancels").asBoolean()).isTrue();
            assertThat(preview.path("losing")).extracting(p -> p.path("givenName").asString()).containsExactly("Gus");
            var response = change(ada, id, removePath("Ada"), changeRequest(0));
            assertThat(response.getStatus()).isEqualTo(200);
            // The creator remains the manager of this cancelled reservation and can still read it.
            assertThat(body(response).path("reservation").path("status").asString()).isEqualTo("CANCELLED");
            var cancelled = body(call("GET", "/dining/reservations/" + id, gus, null, null));
            assertThat(cancelled.path("status").asString()).isEqualTo("CANCELLED");
            assertThat(cancelled.has("leavePreview")).isFalse();
            assertThat(jdbc.queryForList("SELECT status FROM dining_reservation_attendee WHERE reservation_id=? ORDER BY added_order",
                    String.class, id)).containsExactly("REMOVED", "CANCELLED");
            assertThat(jdbc.queryForObject("SELECT cancelled_at IS NOT NULL FROM dining_reservation WHERE id=?", Boolean.class, id)).isTrue();
            assertThat(cancelled.path("session").path("seatsLeft").asInt()).isEqualTo(42);
            assertHistory(id, "CREATE", "LEAVE", "AUTO_CANCEL");
        });
    }

    @Test
    void removingOrLeavingTheLastAttendeeCancelsAlsoWithANonAttendingManager() {
        withPassengerDining((voyage, now) -> {
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            for (String mode : List.of("manager-remove", "attendee-leave", "manager-leave")) {
                UUID slot = diningSession(diningRestaurant(mode), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                        now.toLocalDate().plusDays(1).atTime(20, 0));
                String person = "manager-remove".equals(mode) ? "Gus" : "attendee-leave".equals(mode) ? "Faye" : "Ada";
                UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId(person))));
                String actor = "attendee-leave".equals(mode) ? faye : ada;
                var current = body(call("GET", "/dining/reservations/" + id, actor, null, null));
                if (!"manager-remove".equals(mode)) {
                    assertThat(current.path("leavePreview").path("cancels").asBoolean()).isTrue();
                    assertThat(current.path("leavePreview").path("losing").size()).isZero();
                } else {
                    assertThat(current.has("leavePreview")).isFalse();
                }
                var response = change(actor, id, removePath(person), changeRequest(0));
                assertThat(response.getStatus()).isEqualTo(200);
                var cancelled = body(call("GET", "/dining/reservations/" + id, ada, null, null));
                assertThat(cancelled.path("status").asString()).isEqualTo("CANCELLED");
                assertThat(cancelled.path("session").path("seatsLeft").asInt()).isEqualTo(42);
                assertHistory(id, "CREATE", "manager-remove".equals(mode) ? "REMOVE" : "LEAVE", "AUTO_CANCEL");
            }
        });
    }

    @Test
    void cancellationReleasesEverySeatRetainsRowsAndPreservesOnlyAuthorizedReads() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Cancel"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            String gus = session(login(csrf(null), NOVEMBER, "000006"));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Faye"), passengerId("Gus"), passengerId("Ben"))));
            assertThat(change(ada, id, removePath("Ben"), changeRequest(0)).getStatus()).isEqualTo(200);
            var input = changeRequest(1);
            var response = change(ada, id, "/cancel", input);
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(body(response).path("reservation").path("status").asString()).isEqualTo("CANCELLED");
            assertThat(change(ada, id, "/cancel", input).getContentAsString()).isEqualTo(response.getContentAsString());
            for (String cookie : List.of(ada, faye, gus)) {
                assertThat(call("GET", "/dining/reservations/" + id, cookie, null, null).getStatus()).isEqualTo(200);
                var listed = diningItem(body(call("GET", "/dining/sessions", cookie, null, null)).path("items"), slot);
                assertThat(listed.path("mine").isNull()).isTrue();
                assertThat(listed.path("seatsLeft").asInt()).isEqualTo(42);
            }
            assertError(call("GET", "/dining/reservations/" + id, ben, null, null), 404, "RESERVATION_NOT_FOUND");
            assertThat(jdbc.queryForList("SELECT status FROM dining_reservation_attendee WHERE reservation_id=? ORDER BY added_order",
                    String.class, id)).containsExactly("CANCELLED", "CANCELLED", "REMOVED");
            for (String path : List.of("/attendees", removePath("Faye"), "/cancel")) {
                var request = path.equals("/attendees") ? addRequest(2, passengerId("Ben")) : changeRequest(2);
                assertError(change(ada, id, path, request), 409, "RESERVATION_CANCELLED");
                assertNoReceipt(request);
            }
            assertHistory(id, "CREATE", "REMOVE", "CANCEL");
            assertThat(reserve(ben, reservationRequest(slot, passengerId("Ben"))).getStatus()).isEqualTo(201);
        });
    }

    @Test
    void everyChangeClosesAtTheScheduledStartIncludingAdd() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Start cutoff"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"), passengerId("Faye"))));
            jdbc.update("UPDATE dining_session SET session_date=?,local_start=?,local_end=?,booking_closes_local=null WHERE id=?",
                    now.toLocalDate(), now.toLocalTime(), now.plusMinutes(2).toLocalTime(), slot);
            Instant starts = now.atZone(ZoneId.of("Asia/Kuala_Lumpur")).toInstant();
            for (Instant instant : List.of(starts, starts.plusSeconds(1))) {
                doReturn(Timestamp.from(instant)).when(jdbc).queryForObject("SELECT clock_timestamp()", Timestamp.class);
                assertError(change(ada, id, "/attendees", addRequest(0, passengerId("Ben"))), 409, "CHANGE_CLOSED");
                assertError(change(ada, id, removePath("Faye"), changeRequest(0)), 409, "CHANGE_CLOSED");
                assertError(change(faye, id, removePath("Faye"), changeRequest(0)), 409, "CHANGE_CLOSED");
                assertError(change(ada, id, "/cancel", changeRequest(0)), 409, "CHANGE_CLOSED");
            }
            assertHistory(id, "CREATE");
        });
    }

    @Test
    void staleChangesAndTransferReturnTheCurrentReservationWithoutSavingAnything() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Revision conflict"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"), passengerId("Faye"))));
            assertThat(change(ada, id, "/attendees", addRequest(0, passengerId("Ben"))).getStatus()).isEqualTo(200);
            for (String path : List.of("/attendees", removePath("Faye"), "/cancel", "/transfer")) {
                var input = path.equals("/attendees") ? addRequest(0, passengerId("Gus"))
                        : path.equals("/transfer") ? transferRequest(0, passengerId("Faye")) : changeRequest(0);
                var result = change(ada, id, path, input);
                assertError(result, 409, "REVISION_CONFLICT");
                var current = body(call("GET", "/dining/reservations/" + id, ada, null, null));
                assertThat((Object) body(result).path("reservation")).isEqualTo(current);
                assertNoReceipt(input);
            }
            var staleLeave = change(faye, id, removePath("Faye"), changeRequest(0));
            assertError(staleLeave, 409, "REVISION_CONFLICT");
            assertThat(body(staleLeave).path("reservation").path("viewer").path("manager").asBoolean()).isFalse();
            assertHistory(id, "CREATE", "ADD");
        });
    }

    @Test
    void addAppliesGroupEligibilityLimitsAndCapacityAtomicallyAndAllowsReaddingRemovedPeople() {
        withPassengerDining((voyage, now) -> {
            LocalDate day = now.toLocalDate().plusDays(1);
            UUID slot = diningSession(diningRestaurant("Add rules"), voyage, day.atTime(18, 0), day.atTime(20, 0));
            UUID overlap = diningSession(diningRestaurant("Overlap"), voyage, day.atTime(19, 0), day.atTime(21, 0));
            UUID later = diningSession(diningRestaurant("Same meal"), voyage, day.atTime(21, 0), day.atTime(22, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"))));
            var invalid = addRequest(0, passengerId("Cy"), passengerId("Dee"), UUID.randomUUID());
            var rejected = change(ada, id, "/attendees", invalid);
            assertError(rejected, 409, "ATTENDEE_NOT_ELIGIBLE");
            assertThat(body(rejected).path("attendees")).extracting(p -> p.path("reason").asString())
                    .containsExactly("NOT_ELIGIBLE", "NOT_IN_GROUP", "NOT_IN_GROUP");
            assertNoReceipt(invalid);
            assertDiningLimit(change(ada, id, "/attendees", addRequest(0, passengerId("Ada"))), passengerId("Ada"), "ALREADY_IN_SESSION");
            assertThat(reserve(ada, reservationRequest(overlap, passengerId("Faye"))).getStatus()).isEqualTo(201);
            assertDiningLimit(change(ada, id, "/attendees", addRequest(0, passengerId("Faye"))), passengerId("Faye"), "OVERLAP");
            assertThat(reserve(ada, reservationRequest(later, passengerId("Ben"))).getStatus()).isEqualTo(201);
            assertDiningLimit(change(ada, id, "/attendees", addRequest(0, passengerId("Ben"))), passengerId("Ben"), "MEAL_LIMIT");
            jdbc.update("UPDATE dining_session SET seats=1 WHERE id=?", slot);
            var full = change(ada, id, "/attendees", addRequest(0, passengerId("Gus")));
            assertError(full, 409, "NOT_ENOUGH_SEATS");
            assertThat(body(full).path("seatsLeft").asInt()).isZero();
            assertHistory(id, "CREATE");
            jdbc.update("UPDATE dining_session SET seats=3 WHERE id=?", slot);
            assertThat(change(ada, id, "/attendees", addRequest(0, passengerId("Gus"))).getStatus()).isEqualTo(200);
            assertThat(change(ada, id, removePath("Gus"), changeRequest(1)).getStatus()).isEqualTo(200);
            assertThat(change(ada, id, "/attendees", addRequest(2, passengerId("Gus"))).getStatus()).isEqualTo(200);
            assertThat(jdbc.queryForList("SELECT status FROM dining_reservation_attendee WHERE reservation_id=? AND passenger_id=? ORDER BY added_order",
                    String.class, id, passengerId("Gus"))).containsExactly("REMOVED", "ACTIVE");
            assertHistory(id, "CREATE", "ADD", "REMOVE", "ADD");
        });
    }

    @Test
    void changeReceiptsReplayIdenticalBodiesAfterLaterChangesAndBindTheRouteAndTarget() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Change retries"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"))));
            var addInput = addRequest(0, passengerId("Ben"));
            var added = change(ada, id, "/attendees", addInput);
            assertThat(added.getStatus()).isEqualTo(200);
            var removeInput = changeRequest(1);
            var removed = change(ada, id, removePath("Ben"), removeInput);
            assertThat(removed.getStatus()).isEqualTo(200);
            assertThat(change(ada, id, "/cancel", changeRequest(2)).getStatus()).isEqualTo(200);
            assertThat(change(ada, id, "/attendees", addInput).getContentAsString()).isEqualTo(added.getContentAsString());
            assertThat(change(ada, id, removePath("Ben"), removeInput).getContentAsString()).isEqualTo(removed.getContentAsString());
            assertError(change(ada, id, removePath("Ada"), removeInput), 409, "REQUEST_ID_REUSED");
            assertError(change(ada, id, "/cancel", removeInput), 409, "REQUEST_ID_REUSED");
            assertError(change(ada, UUID.randomUUID(), "/attendees", addInput), 409, "REQUEST_ID_REUSED");
            addInput.put("attendeeIds", List.of(passengerId("Gus")));
            assertError(change(ada, id, "/attendees", addInput), 409, "REQUEST_ID_REUSED");
            assertHistory(id, "CREATE", "ADD", "REMOVE", "CANCEL");
        });
    }

    @Test
    void changeRoutesRequireAuthenticationCsrfAndValidFieldsAndProtectReadPrivacy() {
        withPassengerDining((voyage, now) -> {
            UUID slot = diningSession(diningRestaurant("Change validation"), voyage, now.toLocalDate().plusDays(1).atTime(18, 0),
                    now.toLocalDate().plusDays(1).atTime(20, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"))));
            for (String path : List.of("/attendees", removePath("Ada"), "/cancel")) {
                var input = path.equals("/attendees") ? addRequest(0, passengerId("Ben")) : changeRequest(0);
                String full = "/dining/reservations/" + id + path;
                assertError(call("POST", full, ada, null, input), 403, "CSRF_INVALID");
                var anonymous = csrf(null);
                assertError(call("POST", full, session(anonymous), token(anonymous), input), 401, "AUTHENTICATION_REQUIRED");
                assertError(change(ben, id, path, input), 404, "RESERVATION_NOT_FOUND");
                assertError(change(ada, UUID.randomUUID(), path, input), 404, "RESERVATION_NOT_FOUND");
                for (String field : List.of("mutationId", "expectedRevision")) {
                    var missing = new java.util.LinkedHashMap<>(input);
                    missing.remove(field);
                    assertError(change(ada, id, path, missing), 400, "INVALID_REQUEST");
                }
                for (Object revision : List.of(-1, 0.5, "0")) {
                    input.put("expectedRevision", revision);
                    assertError(change(ada, id, path, input), 400, "INVALID_REQUEST");
                }
            }
            for (Object ids : List.of(List.of(), List.of(passengerId("Ben"), passengerId("Ben")), List.of("bad-id"),
                    java.util.stream.IntStream.range(0, 21).mapToObj(i -> UUID.randomUUID()).toList(), "bad")) {
                var input = changeRequest(0);
                input.put("attendeeIds", ids);
                assertError(change(ada, id, "/attendees", input), 400, "INVALID_REQUEST");
            }
            assertError(call("POST", "/dining/reservations/invalid/cancel", ada, token(csrf(ada)), changeRequest(0)), 400, "INVALID_REQUEST");
            assertError(change(ada, id, "/attendees/invalid/remove", changeRequest(0)), 400, "INVALID_REQUEST");
            assertHistory(id, "CREATE");
        });
    }

    @Test
    void itineraryIncludesAttendanceAndManagedIncludesOwnershipWithoutInventingASeat() {
        withPassengerDining((voyage, now) -> {
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String faye = session(login(csrf(null), NOVEMBER, "000005"));
            var day = now.toLocalDate().plusDays(1);
            UUID attendingSession = diningSession(diningRestaurant("Attending"), voyage, day.atTime(12, 0), day.atTime(13, 0));
            UUID managedSession = diningSession(diningRestaurant("Managing"), voyage, day.plusDays(1).atTime(12, 0), day.plusDays(1).atTime(13, 0));
            UUID invitedSession = diningSession(diningRestaurant("Invited"), voyage, day.plusDays(1).atTime(18, 0), day.plusDays(1).atTime(19, 0));
            UUID own = reservationId(reserve(ada, reservationRequest(attendingSession, passengerId("Ada"), passengerId("Gus"))));
            UUID managed = reservationId(reserve(ada, reservationRequest(managedSession, passengerId("Gus"))));
            UUID invited = reservationId(reserve(faye, reservationRequest(invitedSession, passengerId("Ada"), passengerId("Faye"))));
            var itinerary = body(call("GET", "/me/itinerary", ada, null, null));
            assertThat(itinerary.propertyNames()).containsExactlyInAnyOrder("today", "viewer", "items");
            assertThat(itinerary.path("today").asString()).isEqualTo(now.toLocalDate().toString());
            assertThat(itinerary.path("viewer")).isEqualTo(mapper.valueToTree(Map.of("passengerId", passengerId("Ada"), "adult", true)));
            assertThat(itinerary.path("items")).extracting(item -> item.path("reservationId").asString())
                    .containsExactly(own.toString(), invited.toString());
            var item = itinerary.path("items").get(1);
            assertThat(item.propertyNames()).containsExactlyInAnyOrder("reservationId", "sessionDate", "mealPeriod", "localStart",
                    "localEnd", "startsAt", "endsAt", "restaurantName", "ended", "attendees", "manager", "viewerManages");
            assertThat(item.path("manager").path("givenName").asString()).isEqualTo("Faye");
            assertThat(item.path("manager").propertyNames()).containsExactlyInAnyOrder("passengerId", "givenName", "surname", "minor");
            assertThat(item.path("attendees")).allSatisfy(person -> {
                assertThat(person.path("status").asString()).isEqualTo("ACTIVE");
                assertThat(person.path("releasedAt").isNull()).isTrue();
            });
            assertThat(item.path("viewerManages").asBoolean()).isFalse();
            assertThat(item.path("ended").asBoolean()).isFalse();
            var list = body(call("GET", "/me/managed-reservations", ada, null, null)).path("items");
            assertThat(list).extracting(row -> row.path("reservationId").asString()).containsExactly(own.toString(), managed.toString());
            assertThat(list.get(0).path("viewerAttends").asBoolean()).isTrue();
            assertThat(list.get(1).propertyNames()).containsExactlyInAnyOrder("reservationId", "sessionDate", "mealPeriod",
                    "localStart", "localEnd", "restaurantName", "attendees", "viewerAttends");
            assertThat(list.get(1).path("viewerAttends").asBoolean()).isFalse();
            assertThat(list.get(1).path("attendees")).extracting(person -> person.path("givenName").asString()).containsExactly("Gus");
        });
    }

    @Test
    void minorItineraryNamesTheManagerAndMinorManagedListIsEmpty() {
        withPassengerDining((voyage, now) -> {
            var day = now.toLocalDate().plusDays(1);
            UUID slot = diningSession(diningRestaurant("Minor plans"), voyage, day.atTime(12, 0), day.atTime(13, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Gus"))));
            String gus = session(login(csrf(null), NOVEMBER, "000006"));
            var itinerary = body(call("GET", "/me/itinerary", gus, null, null));
            assertThat(itinerary.path("viewer").path("adult").asBoolean()).isFalse();
            assertThat(itinerary.path("items")).hasSize(1);
            var item = itinerary.path("items").get(0);
            assertThat(item.path("reservationId").asString()).isEqualTo(id.toString());
            assertThat(item.path("manager").path("givenName").asString()).isEqualTo("Ada");
            assertThat(item.path("attendees").get(0).path("minor").asBoolean()).isTrue();
            assertThat(call("GET", "/me/managed-reservations", gus, null, null).getStatus()).isEqualTo(200);
            assertThat(body(call("GET", "/me/managed-reservations", gus, null, null)).path("items")).isEmpty();
        });
    }

    @Test
    void removalAndCancellationImmediatelyRemovePlanItems() {
        withPassengerDining((voyage, now) -> {
            var day = now.toLocalDate().plusDays(1);
            UUID slot = diningSession(diningRestaurant("Plan changes"), voyage, day.atTime(12, 0), day.atTime(13, 0));
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String gus = session(login(csrf(null), NOVEMBER, "000006"));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"), passengerId("Gus"))));
            assertThat(body(call("GET", "/me/itinerary", gus, null, null)).path("items")).hasSize(1);
            assertThat(change(ada, id, removePath("Gus"), changeRequest(0)).getStatus()).isEqualTo(200);
            assertThat(body(call("GET", "/me/itinerary", gus, null, null)).path("items")).isEmpty();
            assertThat(body(call("GET", "/me/itinerary", ada, null, null)).path("items").get(0).path("attendees"))
                    .extracting(person -> person.path("givenName").asString()).containsExactly("Ada");
            assertThat(change(ada, id, "/cancel", changeRequest(1)).getStatus()).isEqualTo(200);
            assertThat(body(call("GET", "/me/itinerary", ada, null, null)).path("items")).isEmpty();
            assertThat(body(call("GET", "/me/managed-reservations", ada, null, null)).path("items")).isEmpty();
        });
    }

    @Test
    void plansUseAllVoyageDatesAndServerEndTimeAndSortPastDatesDescending() {
        withPassengerDining((voyage, now) -> {
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            UUID restaurant = diningRestaurant("All dates");
            var today = now.toLocalDate();
            UUID yesterday = seedPlanReservation(diningSession(restaurant, voyage, today.minusDays(1).atTime(12, 0),
                    today.minusDays(1).atTime(13, 0)), passengerId("Ada"), passengerId("Ada"));
            UUID ended = seedPlanReservation(diningSession(restaurant, voyage, now.minusMinutes(1), now), passengerId("Ada"), passengerId("Ada"));
            UUID tomorrow = seedPlanReservation(diningSession(restaurant, voyage, today.plusDays(1).atTime(12, 0),
                    today.plusDays(1).atTime(13, 0)), passengerId("Ada"), passengerId("Ada"));
            UUID lastDay = seedPlanReservation(diningSession(restaurant, voyage, today.plusDays(4).atTime(12, 0),
                    today.plusDays(4).atTime(13, 0)), passengerId("Ada"), passengerId("Ada"));
            // A session that started but has not ended remains managed.
            UUID ongoing = seedPlanReservation(diningSession(diningRestaurant("Ongoing"), voyage, now.minusMinutes(1), now.plusMinutes(1)),
                    passengerId("Ada"), passengerId("Ada"));
            var itinerary = body(call("GET", "/me/itinerary", ada, null, null)).path("items");
            assertThat(itinerary).extracting(item -> item.path("reservationId").asString())
                    .containsExactly(ongoing.toString(), tomorrow.toString(), lastDay.toString(), ended.toString(), yesterday.toString());
            assertThat(itinerary).extracting(item -> item.path("ended").asBoolean()).containsExactly(false, false, false, true, true);
            assertThat(body(call("GET", "/me/managed-reservations", ada, null, null)).path("items"))
                    .extracting(item -> item.path("reservationId").asString()).containsExactly(ongoing.toString(), tomorrow.toString(), lastDay.toString());
        });
    }

    @Test
    void plansIgnoreSuppliedIdentityAndDoNotExposeAnotherBookingGroup() {
        withPassengerDining((voyage, now) -> {
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            String ben = session(login(csrf(null), NOVEMBER, BEN_PIN));
            UUID group = jdbc.queryForObject("INSERT INTO passenger_booking_group(voyage_id,booking_reference,primary_passenger_id) "
                    + "VALUES (?,?,?) RETURNING id", UUID.class, voyage, "R07-" + UUID.randomUUID().toString().toUpperCase(java.util.Locale.ROOT), passengerId("Ben"));
            // The isolated test keeps Ben's established session and removes the credential before moving its member.
            jdbc.update("DELETE FROM passenger_credential WHERE passenger_id=?", passengerId("Ben"));
            jdbc.update("UPDATE passenger_passenger SET booking_group_id=? WHERE id=?", group, passengerId("Ben"));
            var day = now.toLocalDate().plusDays(1);
            UUID slot = diningSession(diningRestaurant("Private plans"), voyage, day.atTime(12, 0), day.atTime(13, 0));
            UUID id = reservationId(reserve(ada, reservationRequest(slot, passengerId("Ada"))));
            for (String path : List.of("/me/itinerary", "/me/managed-reservations")) {
                var response = request("GET", PREFIX + path, new Cookie(COOKIE, ben), null, null,
                        Map.of("passengerId", passengerId("Ada").toString(), "reservationId", id.toString()));
                assertThat(response.getStatus()).isEqualTo(200);
                assertThat(body(response).path("items")).isEmpty();
            }
            assertError(call("GET", "/dining/reservations/" + id, ben, null, null), 404, "RESERVATION_NOT_FOUND");
        });
    }

    @Test
    void planRoutesRequireEligibilityRenewTheSessionAndKeepVoyageDispatch() throws Exception {
        for (String path : List.of("/me/itinerary", "/me/managed-reservations")) {
            assertError(call("GET", path, null, null, null), 401, "AUTHENTICATION_REQUIRED");
            String ada = session(login(csrf(null), NOVEMBER, ADA_PIN));
            jdbc.update("UPDATE passenger_session SET last_access_time=last_access_time-1000 WHERE session_id=?", ada);
            long before = accessTime(ada);
            var response = call("GET", path, ada, null, null);
            assertThat(response.getStatus()).isEqualTo(200);
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
            assertThat(accessTime(ada)).isGreaterThan(before);
            assertThat(call("GET", "/me/voyage", ada, null, null).getStatus()).isEqualTo(200);
            jdbc.update("UPDATE passenger_passenger SET participation_active=false WHERE id=?", passengerId("Ada"));
            assertError(call("GET", path, ada, null, null), 401, "AUTHENTICATION_REQUIRED");
            jdbc.update("UPDATE passenger_passenger SET participation_active=true WHERE id=?", passengerId("Ada"));
        }
    }

    private UUID seedPlanReservation(UUID slot, UUID owner, UUID... attendees) {
        UUID id = jdbc.queryForObject("INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id",
                UUID.class, slot, owner, owner);
        for (UUID attendee : attendees) {
            jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)", id, slot, attendee);
        }
        return id;
    }

    private Map<String, Object> changeRequest(long revision) {
        return new java.util.LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID(), "expectedRevision", revision));
    }

    private Map<String, Object> addRequest(long revision, UUID... people) {
        var input = changeRequest(revision);
        input.put("attendeeIds", List.of(people));
        return input;
    }

    private UUID reservationId(MockHttpServletResponse response) {
        assertThat(response.getStatus()).as(body(response).toString()).isEqualTo(201);
        return UUID.fromString(body(response).path("id").asString());
    }

    private String removePath(String name) {
        return "/attendees/" + passengerId(name) + "/remove";
    }

    private MockHttpServletResponse change(String cookie, UUID id, String path, Object input) throws Exception {
        return call("POST", "/dining/reservations/" + id + path, cookie, token(csrf(cookie)), input);
    }

    private void assertHistory(UUID id, String... actions) {
        assertThat(jdbc.queryForList("SELECT action FROM dining_reservation_history WHERE reservation_id=? ORDER BY revision",
                String.class, id)).containsExactly(actions);
        assertThat(jdbc.queryForList("SELECT revision FROM dining_reservation_history WHERE reservation_id=? ORDER BY revision",
                Long.class, id)).containsExactly(java.util.stream.LongStream.range(0, actions.length).boxed().toArray(Long[]::new));
        assertThat(jdbc.queryForObject("SELECT revision FROM dining_reservation WHERE id=?", Long.class, id)).isEqualTo(actions.length - 1L);
    }

    private void assertNoReceipt(Map<String, Object> input) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?", Integer.class, input.get("mutationId"))).isZero();
    }

    private Map<String, Object> transferRequest(long revision, UUID newManager) {
        return new java.util.LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID(), "expectedRevision", revision, "newManagerId", newManager));
    }

    private MockHttpServletResponse transfer(String cookie, UUID reservation, Object input) throws Exception {
        return call("POST", "/dining/reservations/" + reservation + "/transfer", cookie, token(csrf(cookie)), input);
    }

    private Map<String, Object> reservationRequest(UUID session, UUID... attendees) {
        return new java.util.LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID(), "sessionId", session, "attendeeIds", List.of(attendees)));
    }

    private MockHttpServletResponse reserve(String cookie, Object input) throws Exception {
        return call("POST", "/dining/reservations", cookie, token(csrf(cookie)), input);
    }

    private void assertDiningLimit(MockHttpServletResponse response, UUID attendee, String reason) {
        assertError(response, 409, "DINING_LIMIT");
        var entry = body(response).path("attendees").get(0);
        assertThat(entry.path("passengerId").asString()).isEqualTo(attendee.toString());
        assertThat(entry.path("reason").asString()).isEqualTo(reason);
        assertThat(entry.path("conflict").propertyNames()).containsExactlyInAnyOrder("restaurantName", "mealPeriod", "localStart", "sessionDate");
    }

    private void assertNoReservation(UUID session, Object mutation) {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation WHERE session_id=?", Integer.class, session)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_attendee WHERE session_id=?", Integer.class, session)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_reservation_history WHERE snapshot->'header'->>'session_id'=?",
                Integer.class, session.toString())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_passenger_receipt WHERE mutation_id=?", Integer.class, mutation)).isZero();
    }

    private interface DiningCheck {
        void run(UUID voyage, LocalDateTime now) throws Exception;
    }

    private void withPassengerDining(DiningCheck check) {
        // Keep exact minute boundaries deterministic while session expiry remains near the real database clock.
        Instant clock = jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant().truncatedTo(ChronoUnit.MINUTES);
        var zone = ZoneId.of("Asia/Kuala_Lumpur");
        var local = clock.atZone(zone).toLocalDateTime();
        if (local.toLocalTime().isBefore(LocalTime.of(0, 2))) {
            local = local.withHour(0).withMinute(2);
        } else if (local.toLocalTime().isAfter(LocalTime.of(23, 57))) {
            local = local.withHour(23).withMinute(57);
        }
        var now = local;
        doReturn(Timestamp.from(now.atZone(zone).toInstant())).when(jdbc).queryForObject("SELECT clock_timestamp()", Timestamp.class);
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            try {
                UUID voyage = jdbc.queryForObject("SELECT voyage_id FROM passenger_booking_group WHERE booking_reference=?", UUID.class, NOVEMBER);
                jdbc.update("UPDATE voyage_voyage SET start_date=?,end_date=?,ship_timezone='Asia/Kuala_Lumpur' WHERE id=?",
                        now.toLocalDate().minusDays(1), now.toLocalDate().plusDays(4), voyage);
                check.run(voyage, now);
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            } finally {
                status.setRollbackOnly();
            }
        });
    }

    private UUID diningRestaurant(String name) {
        return jdbc.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, name + " " + UUID.randomUUID());
    }

    private UUID diningSession(UUID restaurant, UUID voyage, LocalDateTime start, LocalDateTime end) {
        return jdbc.queryForObject("""
                INSERT INTO dining_session(restaurant_id,voyage_id,session_date,local_start,local_end,timezone,meal_period,seats,admission_type)
                VALUES (?,?,?,?,?,'Asia/Kuala_Lumpur','LUNCH',42,'RESERVATION_ONLY') RETURNING id
                """, UUID.class, restaurant, voyage, start.toLocalDate(), start.toLocalTime(), end.toLocalTime());
    }

    private static JsonNode diningItem(JsonNode items, UUID id) {
        for (var item : items) {
            if (item.path("id").asString().equals(id.toString())) {
                return item;
            }
        }
        throw new AssertionError("Dining session is absent: " + id);
    }

    private boolean setLookup(CountDownLatch start, UUID passenger, String value) throws InterruptedException {
        assertThat(start.await(5, TimeUnit.SECONDS)).isTrue();
        try {
            jdbc.update("UPDATE passenger_credential SET pin_lookup = ? WHERE passenger_id = ?", value, passenger);
            return true;
        } catch (DataIntegrityViolationException conflict) {
            assertThat(conflict.getMostSpecificCause().getMessage()).contains("passenger_credential_group_lookup_unique");
            return false;
        }
    }

    private void seedFailures(String reference, int count, String age) {
        jdbc.update("INSERT INTO passenger_login_guard(login_key) VALUES (?) ON CONFLICT DO NOTHING", reference);
        jdbc.update("""
                INSERT INTO passenger_login_failure(guard_id, failed_at)
                SELECT id, clock_timestamp() - ?::interval
                FROM passenger_login_guard CROSS JOIN generate_series(1, ?) WHERE login_key = ?
                """, age, count, reference);
    }

    private UUID passengerId(String givenName) {
        return jdbc.queryForObject("SELECT id FROM passenger_passenger WHERE given_name = ?", UUID.class, givenName);
    }

    private long accessTime(String cookie) {
        return jdbc.queryForObject("SELECT last_access_time FROM passenger_session WHERE session_id = ?", Long.class, cookie);
    }

    private void assertAudit(MockHttpServletResponse response, String action, String outcome, String targetType, String target) {
        var event = jdbc.queryForMap("SELECT * FROM audit_event WHERE request_id = ?", requestId(response));
        assertThat(event.get("action")).isEqualTo(action);
        assertThat(event.get("outcome")).isEqualTo(outcome);
        assertThat(event.get("target_type")).isEqualTo(targetType);
        assertThat(event.get("target_id")).isEqualTo(target);
        assertThat(event.get("actor_account_id")).isNull();
        assertThat(event.get("actor_staff_id")).isNull();
    }

    private void assertError(MockHttpServletResponse response, int status, String code) {
        assertThat(response.getStatus()).as("Response body: %s", new String(response.getContentAsByteArray(), StandardCharsets.UTF_8)).isEqualTo(status);
        assertThat(body(response).path("code").asString()).isEqualTo(code);
        assertThat(body(response).path("requestId").asString()).isEqualTo(requestId(response).toString());
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    }

    private MockHttpServletResponse csrf(String cookie) throws Exception {
        return call("GET", "/auth/csrf", cookie, null, null);
    }

    private MockHttpServletResponse login(MockHttpServletResponse anonymous, String reference, String pin) throws Exception {
        return login(session(anonymous), token(anonymous), reference, pin);
    }

    private MockHttpServletResponse login(String cookie, String csrf, String reference, String pin) throws Exception {
        return call("POST", "/auth/login", cookie, csrf, Map.of("bookingReference", reference, "pin", pin));
    }

    private MockHttpServletResponse call(String method, String path, String cookie, String csrf, Object input) throws Exception {
        return request(method, PREFIX + path, cookie == null ? null : new Cookie(COOKIE, cookie), csrf, input, Map.of());
    }

    private MockHttpServletResponse request(String method, String path, Cookie cookie, String csrf, Object input,
            Map<String, String> parameters) throws Exception {
        var builder = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
                org.springframework.http.HttpMethod.valueOf(method), path).secure(true);
        if (cookie != null) {
            builder.cookie(cookie);
        }
        if (csrf != null) {
            builder.header("X-CSRF-TOKEN", csrf);
        }
        if (input != null) {
            builder.contentType("application/json");
            builder.content(mapper.writeValueAsBytes(input));
        }
        parameters.forEach(builder::param);
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(webContext)
                .addFilters(security).build();
        return mvc.perform(builder).andReturn().getResponse();
    }

    private JsonNode body(MockHttpServletResponse response) {
        return mapper.readTree(response.getContentAsByteArray());
    }

    private String token(MockHttpServletResponse response) {
        return body(response).path("token").asString();
    }

    private static UUID requestId(MockHttpServletResponse response) {
        return UUID.fromString(response.getHeader("X-Request-ID"));
    }

    private static String session(MockHttpServletResponse response) {
        String header = response.getHeader("Set-Cookie");
        assertThat(header).isNotNull();
        return header.substring(header.indexOf('=') + 1, header.indexOf(';'));
    }
}
