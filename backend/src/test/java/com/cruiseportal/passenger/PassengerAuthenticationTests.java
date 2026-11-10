package com.cruiseportal.passenger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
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
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager manager;
    @Autowired private PassengerPinLookup lookup;
    @Autowired private PassengerAuthentication authentication;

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
    void retainsFailuresOnSuccessAndSerializesConcurrentAttemptsAtTheGroupLimit() throws Exception {
        seedFailures(NOVEMBER, 48, "1 minute");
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
        var restricted = login(first, NOVEMBER, BEN_PIN);
        assertError(restricted, 429, "LOGIN_RESTRICTED");
        assertThat(Long.parseLong(restricted.getHeader("Retry-After"))).isBetween(1L, 300L);
        assertThat(jdbc.queryForObject("SELECT restricted_until FROM passenger_login_guard WHERE login_key = ?",
                java.sql.Timestamp.class, NOVEMBER)).isEqualTo(until);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM passenger_login_failure WHERE failed_at > clock_timestamp() - interval '15 minutes'
                """, Integer.class)).isEqualTo(50);
        jdbc.update("UPDATE passenger_login_guard SET restricted_until = clock_timestamp() WHERE login_key = ?", NOVEMBER);
        assertThat(login(first, NOVEMBER, BEN_PIN).getStatus()).isEqualTo(200);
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
        jdbc.update("UPDATE passenger_login_guard SET restricted_until = clock_timestamp()");
        authentication.cleanup();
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
                PREFIX + "/auth/session", PREFIX + "/auth/logout", PREFIX + "/me/voyage");
        var login = paths.path(PREFIX + "/auth/login").path("post");
        assertThat(login.path("parameters").get(0).path("name").asString()).isEqualTo("X-CSRF-TOKEN");
        assertThat(login.path("requestBody").path("content").path("application/json").path("schema").path("required"))
                .extracting(JsonNode::asString).containsExactly("bookingReference", "pin");
        assertThat(paths.path(PREFIX + "/auth/logout").path("post").path("responses").has("204")).isTrue();
        assertThat(paths.path(PREFIX + "/me/voyage").path("get").path("responses").path("200").path("content")
                .path("application/json").path("schema").path("properties").propertyNames())
                .containsExactlyInAnyOrder("givenName", "surname", "bookingReference", "shipName", "voyageName",
                        "startDate", "endDate", "shipTimezone", "cabinLabel");
        assertThat(description.path("components").path("securitySchemes").path("passengerSession").path("name").asString())
                .isEqualTo("PASSENGER_SESSION");
        var insecure = new MockHttpServletRequest("GET", PREFIX + "/openapi");
        var refused = new MockHttpServletResponse();
        security.doFilter(insecure, refused, (req, res) -> { throw new AssertionError("Escaped the security chain"); });
        assertThat(refused.getStatus()).isEqualTo(403);
    }

    @Test
    void onlyVoyageReadRenewsTheTimerAndExpiredSessionsCannotReturn() throws Exception {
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
    void databasePreventsConcurrentDuplicateLookupsWithinOneGroup() throws Exception {
        UUID ada = passengerId("Ada");
        UUID ben = passengerId("Ben");
        String sameLookup = lookup.lookup("246810");
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> setLookup(start, ada, sameLookup));
            var second = executor.submit(() -> setLookup(start, ben, sameLookup));
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        } finally {
            jdbc.update("UPDATE passenger_credential SET pin_lookup = ? WHERE passenger_id = ?", lookup.lookup(ADA_PIN), ada);
            jdbc.update("UPDATE passenger_credential SET pin_lookup = ? WHERE passenger_id = ?", lookup.lookup(BEN_PIN), ben);
        }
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
        var request = new MockHttpServletRequest(method, path);
        request.setSecure(true);
        if (cookie != null) {
            request.setCookies(cookie);
        }
        if (csrf != null) {
            request.addHeader("X-CSRF-TOKEN", csrf);
        }
        if (input != null) {
            request.setContentType("application/json");
            request.setContent(mapper.writeValueAsBytes(input));
        }
        parameters.forEach(request::addParameter);
        var response = new MockHttpServletResponse();
        security.doFilter(request, response, (req, res) -> {
            throw new AssertionError("Authentication request escaped its security chain");
        });
        return response;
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
