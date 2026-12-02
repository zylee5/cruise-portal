package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.ProtectedIdentity;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import com.cruiseportal.staffaccess.login.StaffLogin;
import com.cruiseportal.staffaccess.portal.StaffResult;
import com.cruiseportal.staffaccess.portal.StaffSessions;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

@SpringBootTest
class StaffAuthenticationTests {
    @Autowired private StaffLogin staffLogin;
    @Autowired private StaffSessions staffSessions;
    @Autowired private StaffAuthorization staffAuthorization;
    @Autowired private org.springframework.security.web.FilterChainProxy springSecurityFilterChain;
    @Autowired private org.springframework.web.context.WebApplicationContext webContext;
    @Autowired private tools.jackson.databind.ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean private Argon2PasswordEncoder encoder;
    @Autowired private com.cruiseportal.LoginCapacity loginSlots;
    @Autowired private StaffIdentityProtection protection;
    @Autowired private org.springframework.transaction.PlatformTransactionManager manager;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
    private org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping mappings;
    private static final String PASSWORD = "Disposable-Mixed-Case-Only";
    private String account(boolean permission) {
        return new org.springframework.transaction.support.TransactionTemplate(manager).execute(status -> {
            var row = jdbc.queryForMap("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING *");
            UUID id = (UUID) row.get("id");
            StaffFixtureSupport.appendIdentity(jdbc, protection, id, new ProtectedIdentity(
                    "Fictional " + id, "1990-01-01", "PASSPORT", "MY", "TEST-" + id, "2030-01-01", null), id);
            jdbc.update("INSERT INTO staff_credential(staff_account_id,password_hash) VALUES (?,?)", id, encoder.encode(PASSWORD));
            if (permission) {
                jdbc.update("INSERT INTO staff_admin_permission(staff_account_id,permission) VALUES (?,'audit.read')", id);
            }
            return (String) row.get("staff_id");
        });
    }
    private StaffResult call(String method, String path, String cookie, String csrf, Map<String, String> input) {
        try {
            var builder = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
                    org.springframework.http.HttpMethod.valueOf(method), "/api/v1/staff" + path).secure(true);
            if (cookie != null) {
                builder.cookie(new jakarta.servlet.http.Cookie("STAFF_SESSION", cookie));
            }
            if (csrf != null) {
                builder.header("X-CSRF-TOKEN", csrf);
            }
            if (method.equals("POST")) {
                builder.contentType("application/json");
                builder.content(mapper.writeValueAsBytes(input));
            } else {
                input.forEach(builder::param);
            }
            var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(webContext)
                    .addFilters(springSecurityFilterChain).build();
            var response = mvc.perform(builder).andReturn().getResponse();
            String header = response.getHeader("Set-Cookie");
            String session = header == null ? null : header.substring("STAFF_SESSION=".length(), header.indexOf(';'));
            String retry = response.getHeader("Retry-After");
            return new StaffResult(response.getStatus(), response.getContentAsByteArray().length == 0 ? null
                    : mapper.readValue(response.getContentAsByteArray(), Map.class), session, retry == null ? null : Long.valueOf(retry));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
    private StaffResult csrf(String cookie) {
        return call("GET", "/auth/csrf", cookie, null, Map.of());
    }
    private String token(StaffResult result) {
        return (String) ((Map<?,?>) result.body()).get("token");
    }
    private StaffResult login(String id) {
        var anonymous = csrf(null);
        return call("POST", "/auth/login", anonymous.cookie(), token(anonymous), Map.of("staffId", id, "password", PASSWORD));
    }
    @Test
    void permanentSessionReturnsOwnName() {
        String id = account(false);
        String name = (String) ((Map<?, ?>) login(id).body()).get("fullName");
        assertThat(name).startsWith("Fictional ");
        var session = (Map<?, ?>) call("GET", "/auth/session", login(id).cookie(), null, Map.of()).body();
        assertThat(session.get("fullName")).isEqualTo(name);
        assertThat(session.get("staffId")).isEqualTo(id);
    }
    @Test
    void preIdentityAccountReturnsNullName() {
        String id = new org.springframework.transaction.support.TransactionTemplate(manager).execute(status -> {
            jdbc.execute("SET LOCAL session_replication_role = replica");
            var row = jdbc.queryForMap("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING *");
            jdbc.update("INSERT INTO staff_credential(staff_account_id,password_hash) VALUES (?,?)", row.get("id"), encoder.encode(PASSWORD));
            return (String) row.get("staff_id");
        });
        assertThat(jdbc.queryForObject("SELECT current_identity_id FROM staff_account WHERE staff_id=?", UUID.class, id)).isNull();
        var signed = login(id);
        assertThat(signed.status()).isEqualTo(200);
        var body = (Map<?, ?>) signed.body();
        assertThat(body.containsKey("fullName")).isTrue();
        assertThat(body.get("fullName")).isNull();
        var session = (Map<?, ?>) call("GET", "/auth/session", signed.cookie(), null, Map.of()).body();
        assertThat(session.containsKey("fullName")).isTrue();
        assertThat(session.get("fullName")).isNull();
        assertThat(session.get("staffId")).isEqualTo(id);
    }
    @Test
    void loginRotatesSessionAndCsrfAndLogoutRevokesOnlyCurrentSession() {
        String id = account(true);
        var anonymous = csrf(null);
        var signed = call("POST", "/auth/login", anonymous.cookie(), token(anonymous), Map.of("staffId", "  " + id.toLowerCase() + "  ", "password", PASSWORD));
        assertThat(signed.status()).isEqualTo(200);
        assertThat(signed.cookie()).isNotEqualTo(anonymous.cookie());
        var other = login(id);
        assertThat(call("GET", "/auth/session", anonymous.cookie(), null, Map.of()).status()).isEqualTo(401);
        var fresh = csrf(signed.cookie());
        assertThat(token(fresh)).isNotEqualTo(token(anonymous));
        assertThat(call("POST", "/auth/logout", signed.cookie(), token(anonymous), Map.of()).status()).isEqualTo(403);
        assertThat(call("POST", "/auth/logout", signed.cookie(), token(fresh), Map.of()).status()).isEqualTo(204);
        assertThat(call("GET", "/auth/session", signed.cookie(), null, Map.of()).status()).isEqualTo(401);
        assertThat(call("POST", "/accounts/search", signed.cookie(), token(fresh), Map.of()).status()).isEqualTo(401);
        assertThat(sessionCount(signed.cookie())).isZero();
        assertThat(call("GET", "/auth/session", other.cookie(), null, Map.of()).status()).isEqualTo(200);
    }
    @Test
    void frameworkRejectsMissingForeignAndExpiredTokensWithoutCredentialFailures() {
        String id = account(false);
        var first = csrf(null);
        var other = csrf(null);
        for (String token : java.util.Arrays.asList(null, "invalid", token(other))) {
            var rejected = call("POST", "/auth/login", first.cookie(), token, Map.of("staffId", id, "password", PASSWORD));
            assertThat(rejected.status()).isEqualTo(403);
            assertThat(((Map<?, ?>) rejected.body()).get("code")).isEqualTo("CSRF_INVALID");
            assertThat(rejected.cookie()).isNull();
        }
        jdbc.update("UPDATE spring_session SET expiry_time=0,last_access_time=0 WHERE session_id=?", first.cookie());
        assertThat(call("POST", "/auth/login", first.cookie(), token(first), Map.of("staffId", id, "password", PASSWORD)).status()).isEqualTo(403);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_login_guard WHERE login_key=?", Integer.class, id)).isZero();
    }
    @Test
    void csrfReadsPreserveTokenAndAccessTimeAndDoNotUseServletSessions() {
        var signed = login(account(false));
        long before = jdbc.queryForObject("SELECT last_access_time FROM spring_session WHERE session_id=?", Long.class, signed.cookie());
        var first = csrf(signed.cookie());
        assertThat(token(csrf(signed.cookie()))).isEqualTo(token(first));
        assertThat(jdbc.queryForObject("SELECT last_access_time FROM spring_session WHERE session_id=?", Long.class, signed.cookie())).isEqualTo(before);
    }
    @Test
    void csrfParametersCannotReplaceTheRequiredHeader() throws Exception {
        var anonymous = csrf(null);
        var request = new org.springframework.mock.web.MockHttpServletRequest("POST", "/api/v1/staff/auth/logout");
        request.setSecure(true);
        request.setCookies(new jakarta.servlet.http.Cookie("STAFF_SESSION", anonymous.cookie()));
        request.addParameter("_csrf", token(anonymous));
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        springSecurityFilterChain.doFilter(request, response, (req, res) -> { throw new AssertionError("Unexpected dispatch"); });
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getHeader("Cache-Control")).contains("no-store");
        assertThat(mapper.readValue(response.getContentAsByteArray(), Map.class))
                .containsEntry("code", "CSRF_INVALID").containsEntry("requestId", response.getHeader("X-Request-ID"));
        assertThat(request.getSession(false)).isNull();
    }
    @Test
    void concurrentLoginCannotReuseTheRotatedCsrfSession() throws Exception {
        String id = account(false);
        var anonymous = csrf(null);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            java.util.concurrent.Callable<Integer> login = () -> call("POST", "/auth/login", anonymous.cookie(),
                    token(anonymous), Map.of("staffId", id, "password", PASSWORD)).status();
            var results = pool.invokeAll(java.util.List.of(login, login));
            assertThat(java.util.List.of(results.get(0).get(), results.get(1).get())).containsExactlyInAnyOrder(200, 403);
        }
    }
    @Test
    void filterTransactionDoesNotIssueCookiesOrRevokeSessionsWhenAuditFails() {
        String id = account(false);
        var anonymous = csrf(null);
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT test_http_login_failure CHECK(action <> 'STAFF_LOGIN' OR target_id <> '" + id + "')");
        try {
            var result = call("POST", "/auth/login", anonymous.cookie(), token(anonymous), Map.of("staffId", id, "password", PASSWORD));
            assertThat(result.status()).isEqualTo(503);
            assertThat(result.cookie()).isNull();
            assertThat(call("GET", "/auth/session", anonymous.cookie(), null, Map.of()).status()).isEqualTo(401);
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT test_http_login_failure");
        }
        var signed = call("POST", "/auth/login", anonymous.cookie(), token(anonymous), Map.of("staffId", id, "password", PASSWORD));
        var fresh = csrf(signed.cookie());
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT test_http_logout_failure CHECK(action <> 'STAFF_LOGOUT' OR target_id <> '" + id + "')");
        try {
            var result = call("POST", "/auth/logout", signed.cookie(), token(fresh), Map.of());
            assertThat(result.status()).isEqualTo(503);
            assertThat(result.cookie()).isNull();
            assertThat(call("GET", "/auth/session", signed.cookie(), null, Map.of()).status()).isEqualTo(200);
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT test_http_logout_failure");
        }
        assertThat(call("POST", "/auth/logout", signed.cookie(), token(fresh), Map.of()).status()).isEqualTo(204);
    }
    @Test
    void fifthFailureRestrictsAndRestrictedAttemptsDoNotExtendEndTime() {
        String id = account(false);
        var anonymous = csrf(null);
        for (int n=1; n<=5; n++) {
            var result = call("POST", "/auth/login", anonymous.cookie(), token(anonymous), Map.of("staffId",id,"password","wrong"));
            assertThat(result.status()).isEqualTo(n == 5 ? 429 : 401);
        }
        var until = jdbc.queryForObject("SELECT restricted_until FROM staff_login_guard WHERE login_key=?", java.sql.Timestamp.class,id);
        String timerSql = "SELECT last_access_time,expiry_time FROM spring_session WHERE session_id=?";
        var timer = jdbc.queryForMap(timerSql, anonymous.cookie());
        assertThat(call("POST", "/auth/login", anonymous.cookie(), token(anonymous), Map.of("staffId", id, "password", PASSWORD)).status())
                .isEqualTo(429);
        assertThat(jdbc.queryForMap(timerSql, anonymous.cookie())).isEqualTo(timer);
        assertThat(jdbc.queryForObject("SELECT restricted_until FROM staff_login_guard WHERE login_key=?",java.sql.Timestamp.class,id)).isEqualTo(until);
    }
    @Test
    void permissionChangesTakeEffectAndAuditReadsExtendSession() {
        String id = account(true);
        var session = login(id);
        setActivity(session.cookie(), databaseTime() - 60_000);
        var before = activity(session.cookie());
        assertThat(call("GET","/audit/events",session.cookie(),null,Map.of("limit","1")).status()).isEqualTo(200);
        assertThat(activity(session.cookie()).last()).isGreaterThan(before.last());
        jdbc.update("DELETE FROM staff_admin_permission WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)",id);
        assertThat(call("GET","/audit/events",session.cookie(),null,Map.of()).status()).isEqualTo(403);
        jdbc.update("UPDATE staff_account SET state='DISABLED' WHERE staff_id=?",id);
        assertThat(call("GET","/auth/session",session.cookie(),null,Map.of()).status()).isEqualTo(401);
    }
    @Test
    void sessionExpiresAndCannotBeRestoredByReads() {
        var session = login(account(false));
        jdbc.update("UPDATE spring_session SET expiry_time=0,last_access_time=0 WHERE session_id=?",session.cookie());
        assertThat(call("GET","/auth/session",session.cookie(),null,Map.of()).status()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE session_id=?",Integer.class,session.cookie())).isZero();
    }
    @Test
    void malformedAndOversizedPasswordsDoNotCreateFailures() {
        var anonymous = csrf(null);
        for (String id : java.util.List.of("STAFF-0", "STAFF-000000", "STAFF-0000001", "STAFF-9223372036854775808")) {
            assertThat(call("POST","/auth/login",anonymous.cookie(),token(anonymous),Map.of("staffId",id,"password",PASSWORD)).status()).isEqualTo(400);
        }
        assertThat(call("POST","/auth/login",anonymous.cookie(),token(anonymous),Map.of("staffId",account(false),"password","é".repeat(129))).status()).isEqualTo(400);
    }
    @Test
    void idsAndAuditHistoryCannotBeMutated() {
        String id=account(true);
        login(id);
        assertThatThrownBy(() -> jdbc.update("UPDATE staff_account SET staff_id='STAFF-999999' WHERE staff_id=?",id)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM staff_account WHERE staff_id=?",id)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE audit_event SET outcome='FAILURE'")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE audit_event")).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    void auditFailureRollsBackAuthenticationAndCounters() {
        String id = account(true);
        var anonymous = csrf(null);
        UUID rejected = UUID.randomUUID();
        int events = jdbc.queryForObject("SELECT count(*) FROM audit_event", Integer.class);
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT test_reject_event CHECK(request_id <> '" + rejected + "'::uuid)");
        try {
            var pending = new org.springframework.transaction.support.TransactionTemplate(manager).execute(status ->
                    staffLogin.prepare(anonymous.cookie(), id, PASSWORD, rejected));
            assertThatThrownBy(pending::finish).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(call("GET", "/auth/session", anonymous.cookie(), null, Map.of()).status()).isEqualTo(401);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_event", Integer.class)).isEqualTo(events);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_login_guard WHERE login_key=?", Integer.class,id)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT test_reject_event");
        }
    }
    @Test
    void concurrentFailuresCannotBypassThePerIdThreshold() throws Exception {
        String id = account(false);
        var first = csrf(null);
        var second = csrf(null);
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new java.util.ArrayList<java.util.concurrent.Callable<Integer>>();
            for (int n = 0; n < 4; n++) {
                assertThat(call("POST", "/auth/login", first.cookie(), token(first), Map.of("staffId", id, "password", "wrong")).status()).isEqualTo(401);
            }
            for (int n = 0; n < 2; n++) {
                var anonymous = n % 2 == 0 ? first : second;
                tasks.add(() -> call("POST", "/auth/login", anonymous.cookie(), token(anonymous),
                        Map.of("staffId",id,"password","wrong")).status());
            }
            var results = pool.invokeAll(tasks);
            int rejected=0;
            for (var result : results) {
                if (result.get()==429) {
                    rejected++;
                }
            }
            assertThat(rejected).isEqualTo(2);
        }
    }
    @Test
    void capacityRefusalPreservesTheAnonymousSessionAndFailureBudget() {
        String id = account(false);
        var anonymous = csrf(null);
        assertThat(loginSlots.tryAcquireStaff()).isTrue();
        assertThat(loginSlots.tryAcquireStaff()).isTrue();
        try {
            assertThat(call("POST", "/auth/login", anonymous.cookie(), token(anonymous),
                    Map.of("staffId", id, "password", PASSWORD)).status()).isEqualTo(503);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_login_guard WHERE login_key=?", Integer.class, id)).isZero();
        } finally {
            loginSlots.releaseStaff();
            loginSlots.releaseStaff();
        }
        assertThat(call("POST", "/auth/login", anonymous.cookie(), token(anonymous),
                Map.of("staffId", id, "password", PASSWORD)).status()).isEqualTo(200);
    }

    @Test
    void saturatingPassengerLoginCapacityDoesNotBlockStaffLoginAndBadRequestsSkipCapacity() {
        String id = account(false);
        var anonymous = csrf(null);
        assertThat(loginSlots.tryAcquirePassenger()).isTrue();
        assertThat(loginSlots.tryAcquirePassenger()).isTrue();
        try {
            assertThat(call("POST", "/auth/login", anonymous.cookie(), token(anonymous),
                    Map.of("staffId", id, "password", PASSWORD)).status()).isEqualTo(200);
        } finally {
            loginSlots.releasePassenger();
            loginSlots.releasePassenger();
        }
        // Invalid CSRF and malformed login bodies are rejected before acquiring a staff LoginCapacity permit.
        var second = csrf(null);
        assertThat(loginSlots.tryAcquireStaff()).isTrue();
        assertThat(loginSlots.tryAcquireStaff()).isTrue();
        try {
            assertThat(call("POST", "/auth/login", second.cookie(), "wrong-csrf",
                    Map.of("staffId", id, "password", PASSWORD)).status()).isEqualTo(403);
            assertThat(call("POST", "/auth/login", second.cookie(), token(second),
                    Map.of("staffId", "NOT-VALID", "password", PASSWORD)).status()).isEqualTo(400);
        } finally {
            loginSlots.releaseStaff();
            loginSlots.releaseStaff();
        }
    }

    @Test
    void anonymousCsrfSessionsExpireInFiveMinutesExpandOnLoginAndCleanupInBatches() {
        String id = account(false);
        var anonymous = csrf(null);
        assertThat(jdbc.queryForObject("SELECT max_inactive_interval FROM spring_session WHERE session_id=?",
                Integer.class, anonymous.cookie())).isEqualTo(300);
        var signedIn = call("POST", "/auth/login", anonymous.cookie(), token(anonymous),
                Map.of("staffId", id, "password", PASSWORD));
        assertThat(signedIn.status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT max_inactive_interval FROM spring_session WHERE session_id=?",
                Integer.class, signedIn.cookie())).isEqualTo(1800);

        // Insert > 1000 expired anonymous rows and verify batched cleanup removes all of them.
        jdbc.update("""
                INSERT INTO spring_session(primary_id, session_id, creation_time, last_access_time, max_inactive_interval, expiry_time)
                SELECT 'sec09-exp-' || g, 'sec09-sid-' || g, 1, 1, 300, 1
                FROM generate_series(1, 1050) AS g
                """);
        staffSessions.cleanupExpired();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE primary_id LIKE 'sec09-exp-%'",
                Integer.class)).isZero();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"disable", "reset", "expire"})
    void hashingAllowsOtherStaffRequestsAndRechecksTheSessionAndCredential(String change) throws Exception {
        String id = account(false);
        var other = login(account(false));
        var anonymous = csrf(null);
        var started = new java.util.concurrent.CountDownLatch(1);
        var resume = new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            started.countDown();
            assertThat(resume.await(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(encoder).matches(org.mockito.ArgumentMatchers.eq(PASSWORD), org.mockito.ArgumentMatchers.anyString());
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = pool.submit(() -> call("POST", "/auth/login", anonymous.cookie(), token(anonymous),
                    Map.of("staffId", id, "password", PASSWORD)));
            try {
                assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                var independent = pool.submit(() -> call("GET", "/auth/session", other.cookie(), null, Map.of()));
                assertThat(independent.get(5, java.util.concurrent.TimeUnit.SECONDS).status()).isEqualTo(200);
                if (change.equals("expire")) {
                    jdbc.update("UPDATE spring_session SET expiry_time=0 WHERE session_id=?", anonymous.cookie());
                } else if (change.equals("disable")) {
                    jdbc.update("UPDATE staff_account SET state='DISABLED' WHERE staff_id=?", id);
                } else {
                    jdbc.update("UPDATE staff_credential SET password_hash=? WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)",
                            encoder.encode("Replacement-Disposable-Only"), id);
                }
            } finally {
                resume.countDown();
            }
            var result = pending.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(result.status()).isEqualTo(change.equals("expire") ? 403 : 401);
            assertThat(result.cookie()).isNull();
            assertThat(call("GET", "/auth/session", anonymous.cookie(), null, Map.of()).status()).isEqualTo(401);
        }
    }

    @Test
    void logoutAuditFailureRetainsSessionForRetry() {
        var signed = login(account(true));
        UUID request = UUID.randomUUID();
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT test_logout_failure CHECK(request_id <> '" + request + "'::uuid)");
        try {
            assertThatThrownBy(() -> staffSessions.inGlobalLock(() -> {
                var session = staffSessions.lockSession(signed.cookie());
                var actor = staffAuthorization.activeActor(session.getAttribute("staffAccountId"));
                staffLogin.logout(session, actor, request);
                return null;
            })).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(call("GET", "/auth/session", signed.cookie(), null, Map.of()).status()).isEqualTo(200);
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT test_logout_failure");
        }
    }

    @Test
    void oldFailuresAreExcludedAndSuccessClearsTheWindow() {
        String id = account(false);
        var anonymous = csrf(null);
        assertThat(call("POST", "/auth/login", anonymous.cookie(), token(anonymous), Map.of("staffId",id,"password","wrong")).status()).isEqualTo(401);
        jdbc.update("""
                INSERT INTO staff_login_failure(guard_id,failed_at)
                SELECT g.id, clock_timestamp()-interval '16 minutes' FROM staff_login_guard g,
                generate_series(1,5) WHERE login_key=?
                """, id);
        assertThat(call("POST", "/auth/login", anonymous.cookie(), token(anonymous), Map.of("staffId",id,"password","wrong")).status()).isEqualTo(401);
        assertThat(login(id).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM staff_login_failure f JOIN staff_login_guard g ON g.id=f.guard_id WHERE login_key=?",Integer.class,id)).isZero();
    }
    @Test
    void foregroundDeadlineIsIndependentFromFrameworkAccessTime() {
        var signed = login(account(true));
        setSessionTimeAttribute(signed.cookie(), "lastForegroundActionAt", databaseTime() - 1_800_001);
        assertThat(call("GET", "/auth/session", signed.cookie(), null, Map.of()).status()).isEqualTo(401);
    }

    @Test
    void allStaffRoutesHaveTheApprovedActivityClassification() {
        var renews = Set.of("POST /auth/password", "GET /accounts", "POST /accounts", "POST /accounts/search",
                "GET /accounts/{staffId}", "GET /accounts/{staffId}/identity-history", "PUT /accounts/{staffId}/identity",
                "POST /accounts/{staffId}/status", "POST /accounts/{staffId}/recovery", "GET /audit/events",
                "GET /roles", "POST /roles", "POST /roles/{roleId}/preview", "GET /roles/{roleId}/assignments", "PUT /roles/{roleId}", "POST /roles/{roleId}/delete",
                "GET /accounts/{staffId}/assignments", "PUT /accounts/{staffId}/assignments", "PUT /accounts/{staffId}/assignments/{venueType}/{venueId}",
                "GET /dining/restaurants", "POST /dining/restaurants", "PUT /dining/restaurants/{restaurantId}",
                "GET /dining/voyages", "GET /dining/restaurants/{restaurantId}/sessions",
                "POST /dining/restaurants/{restaurantId}/sessions", "PUT /dining/sessions/{sessionId}",
                "POST /dining/restaurants/{restaurantId}/sessions/batch-preview", "POST /dining/restaurants/{restaurantId}/sessions/batch",
                "POST /dining/sessions/{sessionId}/delete", "GET /dining/sessions/{sessionId}/reservations", "GET /activity/venues",
                "GET /dining/restaurants/{restaurantId}/menus", "POST /dining/restaurants/{restaurantId}/menus",
                "GET /dining/menus/{menuId}", "PUT /dining/menus/{menuId}", "POST /dining/menus/{menuId}/delete",
                "POST /dining/menus/{menuId}/file", "POST /dining/restaurants/{restaurantId}/menu-files", "GET /dining/menu-files/{fileId}",
                "GET /dining/menu-files/{fileId}/status", "POST /dining/menu-files/{fileId}/cancel",
                "POST /dining/menu-files/{fileId}/dismiss",
                "GET /dining/restaurants/{restaurantId}/permanent-menu", "PUT /dining/restaurants/{restaurantId}/permanent-menu",
                "GET /dining/restaurants/{restaurantId}/menu-plan", "PUT /dining/restaurants/{restaurantId}/menu-plan/cells",
                "POST /dining/restaurants/{restaurantId}/menu-plan/cells/remove",
                "POST /dining/restaurants/{restaurantId}/menu-plan/rotation-preview", "POST /dining/restaurants/{restaurantId}/menu-plan/rotation",
                "GET /dining/sessions/{sessionId}/menu", "PUT /dining/sessions/{sessionId}/menu",
                "GET /dining/sessions/{sessionId}/entry", "POST /dining/sessions/{sessionId}/entry/scan",
                "POST /dining/sessions/{sessionId}/entry/admit", "POST /dining/sessions/{sessionId}/entry/release");
        var inactive = Set.of("GET /auth/csrf", "GET /auth/session", "POST /auth/logout", "GET /openapi");
        var mvcRoutes = new java.util.LinkedHashSet<String>();
        mappings.getHandlerMethods().forEach((info, method) -> {
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith("/api/v1/staff/")) {
                    continue;
                }
                var activity = method.getMethodAnnotation(SessionActivity.class);
                assertThat(activity).as(pattern).isNotNull();
                assertThat(activity.value()).as(pattern).isEqualTo(SessionActivity.Kind.RENEWS);
                String rel = pattern.substring("/api/v1/staff".length());
                for (var httpMethod : info.getMethodsCondition().getMethods()) {
                    mvcRoutes.add(httpMethod.name() + " " + rel);
                }
            }
        });
        assertThat(mvcRoutes).isEqualTo(renews);
        assertThat(inactive).doesNotContainAnyElementsOf(mvcRoutes);
        assertThat(1 + mvcRoutes.size() + inactive.size()).isEqualTo(60);
    }

    @Test
    void activityRenewsOnlyItsOwnSessionAndCleanupUsesTheNewDeadline() {
        String id = account(true);
        String active = login(id).cookie();
        String idle = login(id).cookie();
        var loginTimer = activity(active);
        assertThat(loginTimer).isEqualTo(new Activity(loginTimer.last(), loginTimer.last(), loginTimer.last() + 1_800_000));
        String observerId = account(false);
        jdbc.update("INSERT INTO staff_admin_permission(staff_account_id,permission) "
                + "SELECT id,'staff.accounts.manage' FROM staff_account WHERE staff_id=?", observerId);
        String observer = login(observerId).cookie();
        withFixedDatabaseClock(now -> {
            setActivity(observer, now);
            setActivity(active, now - 1_799_000);
            setActivity(idle, now - 1_799_999);
            jdbc.update("UPDATE spring_session SET creation_time=? WHERE session_id=?", now - 1_800_000, active);
            var idleTimer = activity(idle);
            assertThat(call("GET", "/audit/events", active, null, Map.of()).status()).isEqualTo(200);
            assertThat(activity(active)).isEqualTo(new Activity(now, now, now + 1_800_000));
            assertThat(activity(idle)).isEqualTo(idleTimer);
            staffLogin.cleanup();
            assertThat(call("GET", "/auth/session", idle, null, Map.of()).status()).isEqualTo(200);
            String idleToken = token(csrf(idle));
            setClock(now + 1);
            var expired = call("POST", "/accounts/search", idle, idleToken, Map.of());
            assertThat(expired.status()).isEqualTo(401);
            assertThat(((Map<?, ?>) expired.body()).get("code")).isEqualTo("AUTHENTICATION_REQUIRED");
            assertThat(call("GET", "/audit/events", idle, null, Map.of()).status()).isEqualTo(401);
            assertThat(sessionCount(idle)).isZero();

            setClock(now + 1_799_000);
            assertThat(call("GET", "/auth/session", active, null, Map.of()).status()).isEqualTo(200);
            assertThat(signedInNow(id, observer)).isTrue();
            setClock(now + 1_800_000);
            assertThat(signedInNow(id, observer)).isFalse();
            assertThat(call("GET", "/auth/session", active, null, Map.of()).status()).isEqualTo(401);
        });
    }

    @Test
    void restrictedSessionExpiresAtTheEarlierDeadline() {
        String id = account(false);
        jdbc.update("UPDATE staff_credential SET kind='TEMPORARY',expires_at=clock_timestamp()+interval '1 hour' "
                + "WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", id);
        String earlierTemporaryDeadline = login(id).cookie();
        String earlierInactivity = login(id).cookie();
        String csrfToken = token(csrf(earlierTemporaryDeadline));
        withFixedDatabaseClock(now -> {
            setActivity(earlierTemporaryDeadline, now - 60_000);
            setSessionTimeAttribute(earlierTemporaryDeadline, "temporaryDeadline", now + 1);
            setActivity(earlierInactivity, now - 1_799_999);
            var before = activity(earlierTemporaryDeadline);
            var incorrect = call("POST", "/auth/password", earlierTemporaryDeadline, csrfToken,
                    Map.of("temporaryPassword", "Wrong disposable password", "newPassword", "New disposable password 42",
                            "confirmPassword", "New disposable password 42"));
            assertThat(incorrect.status()).isEqualTo(401);
            assertThat(activity(earlierTemporaryDeadline)).isEqualTo(before);
            assertThat(call("POST", "/auth/password", earlierTemporaryDeadline, csrfToken, Map.of()).status()).isEqualTo(400);
            assertThat(activity(earlierTemporaryDeadline)).isEqualTo(new Activity(now, now, now + 1_800_000));
            assertThat(call("GET", "/auth/session", earlierInactivity, null, Map.of()).status()).isEqualTo(200);
            setClock(now + 1);
            assertThat(call("GET", "/auth/session", earlierTemporaryDeadline, null, Map.of()).status()).isEqualTo(401);
            assertThat(call("GET", "/auth/session", earlierInactivity, null, Map.of()).status()).isEqualTo(401);
        });
    }

    @Test
    void committedRejectionsRenewButAutomaticRequestsAndCsrfFailuresDoNot() {
        String id = account(true);
        String cookie = login(id).cookie();
        String csrfToken = token(csrf(cookie));
        jdbc.update("INSERT INTO staff_admin_permission(staff_account_id,permission) "
                + "SELECT id,'staff.accounts.manage' FROM staff_account WHERE staff_id=?", id);
        setActivity(cookie, databaseTime() - 60_000);
        var before = activity(cookie);
        assertThat(call("GET", "/auth/session", cookie, null, Map.of()).status()).isEqualTo(200);
        assertThat(token(csrf(cookie))).isEqualTo(csrfToken);
        assertThat(call("GET", "/openapi", cookie, null, Map.of()).status()).isEqualTo(200);
        assertThat(call("POST", "/auth/login", cookie, csrfToken, Map.of()).status()).isEqualTo(409);
        assertThat(call("POST", "/auth/password", cookie, "invalid", Map.of()).status()).isEqualTo(403);
        assertThat(call("POST", "/auth/password", cookie, csrfToken, Map.of("newPassword", "x".repeat(8193))).status()).isEqualTo(413);
        assertThat(activity(cookie)).isEqualTo(before);

        assertThat(call("GET", "/audit/events", cookie, null, Map.of("limit", "0")).status()).isEqualTo(400);
        assertThat(activity(cookie).last()).isGreaterThan(before.last());
        setActivity(cookie, before.last());
        assertThat(call("GET", "/accounts/STAFF-9223372036854775807", cookie, null, Map.of()).status()).isEqualTo(404);
        assertThat(activity(cookie).last()).isGreaterThan(before.last());
        setActivity(cookie, before.last());
        assertThat(call("POST", "/auth/password", cookie, csrfToken, Map.of()).status()).isEqualTo(409);
        assertThat(activity(cookie).last()).isGreaterThan(before.last());
        setActivity(cookie, before.last());
        jdbc.update("DELETE FROM staff_admin_permission WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", id);
        assertThat(call("GET", "/audit/events", cookie, null, Map.of()).status()).isEqualTo(403);
        assertThat(activity(cookie).last()).isGreaterThan(before.last());
    }

    @Test
    void rolledBackActionCannotRenewSession() {
        String id = account(true);
        String cookie = login(id).cookie();
        setActivity(cookie, databaseTime() - 60_000);
        var before = activity(cookie);
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(status -> {
            assertThat(call("GET", "/audit/events", cookie, null, Map.of()).status()).isEqualTo(200);
            assertThat(activity(cookie).last()).isGreaterThan(before.last());
            status.setRollbackOnly();
        });
        assertThat(activity(cookie)).isEqualTo(before);

        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT f07_audit_failure "
                + "CHECK(action <> 'AUDIT_READ' OR actor_staff_id <> '" + id + "') NOT VALID");
        try {
            assertThat(call("GET", "/audit/events", cookie, null, Map.of()).status()).isEqualTo(503);
            assertThat(activity(cookie)).isEqualTo(before);
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT f07_audit_failure");
        }
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void unexpectedFailureLogsOneSanitizedLine(org.springframework.boot.test.system.CapturedOutput output) {
        String id = account(true);
        String cookie = login(id).cookie();
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT arc01_staff_log_failure "
                + "CHECK(action <> 'AUDIT_READ' OR actor_staff_id <> '" + id + "') NOT VALID");
        try {
            assertThat(call("GET", "/audit/events", cookie, null, Map.of("limit", "5")).status()).isEqualTo(503);
        } finally {
            jdbc.execute("ALTER TABLE audit_event DROP CONSTRAINT arc01_staff_log_failure");
        }
        var lines = output.getAll().lines().filter(line -> line.contains("Request failed")).toList();
        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst()).matches(".*Request failed requestId=[0-9a-f-]{36} route=/api/v1/staff/audit/events "
                + "exception=\\S+ rootCause=\\S+ sqlState=23514$");
        // The SQL message names the constraint and the Staff ID. Neither the message nor any parameter may enter the log.
        assertThat(output.getAll()).doesNotContain("arc01_staff_log_failure").doesNotContain(id).doesNotContain(cookie)
                .doesNotContain("limit=5").doesNotContain("\tat ");
    }

    private record Activity(long last, long accessed, long expiry) {}

    private boolean signedInNow(String id, String observer) {
        var detail = call("GET", "/accounts/" + id, observer, null, Map.of());
        assertThat(detail.status()).isEqualTo(200);
        return (boolean) ((Map<?, ?>) detail.body()).get("signedInNow");
    }
    private Activity activity(String cookie) {
        return jdbc.queryForObject("""
                SELECT convert_from(a.attribute_bytes, 'UTF8')::jsonb->>'long' AS last, s.last_access_time, s.expiry_time
                FROM spring_session s JOIN spring_session_attributes a ON a.session_primary_id = s.primary_id
                WHERE s.session_id = ? AND a.attribute_name = 'lastForegroundActionAt'
                """, (row, index) -> new Activity(row.getLong("last"), row.getLong("last_access_time"), row.getLong("expiry_time")), cookie);
    }
    private int sessionCount(String cookie) {
        return jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE session_id=?", Integer.class, cookie);
    }
    private void setActivity(String cookie, long last) {
        setSessionTimeAttribute(cookie, "lastForegroundActionAt", last);
        jdbc.update("UPDATE spring_session SET last_access_time=?,expiry_time=? WHERE session_id=?", last, last + 1_800_000, cookie);
    }
    private void setSessionTimeAttribute(String cookie, String attribute, long time) {
        jdbc.update("""
                UPDATE spring_session_attributes SET attribute_bytes=convert_to(?, 'UTF8')
                WHERE attribute_name=? AND session_primary_id=
                (SELECT primary_id FROM spring_session WHERE session_id=?)
                """, "{\"long\":" + time + "}", attribute, cookie);
    }
    private long databaseTime() {
        return jdbc.queryForObject("SELECT clock_timestamp()", java.sql.Timestamp.class).toInstant().toEpochMilli();
    }
    private void withFixedDatabaseClock(java.util.function.LongConsumer test) {
        long now = databaseTime();
        new org.springframework.transaction.support.TransactionTemplate(manager).executeWithoutResult(status -> {
            status.setRollbackOnly();
            jdbc.execute("CREATE SCHEMA f07_test");
            jdbc.execute("""
                    CREATE FUNCTION f07_test.clock_timestamp() RETURNS timestamptz LANGUAGE sql
                    AS 'SELECT current_setting(''f07_test.clock'')::timestamptz'
                    """);
            jdbc.execute("SET LOCAL search_path = f07_test, pg_catalog, public");
            setClock(now);
            test.accept(now);
        });
    }
    private void setClock(long time) {
        jdbc.queryForObject("SELECT set_config('f07_test.clock', ?, true)", String.class, Instant.ofEpochMilli(time).toString());
    }

    @Test
    void argonParametersAndContainerBenchmark() {
        long started = System.nanoTime();
        String hash = encoder.encode(PASSWORD);
        long elapsed = (System.nanoTime()-started)/1000000;
        assertThat(hash).startsWith("$argon2id$v=19$m=65536,t=3,p=1$");
        String[] fields = hash.split("\\$");
        assertThat(java.util.Base64.getDecoder().decode(fields[4])).hasSize(16);
        assertThat(java.util.Base64.getDecoder().decode(fields[5])).hasSize(32);
        assertThat(encoder.matches(PASSWORD,hash)).isTrue();
        System.out.println("Local container Argon2id encode benchmark: " + elapsed + " ms");
    }

    @Test
    void passwordChangeRunsArgon2OutsideGlobalLockAndSkipsHashingOnReuse() throws Exception {
        String id = account(false);
        String other = account(false);
        var otherSession = login(other);
        jdbc.update("UPDATE staff_credential SET kind='TEMPORARY',expires_at=clock_timestamp()+interval '1 hour' "
                + "WHERE staff_account_id=(SELECT id FROM staff_account WHERE staff_id=?)", id);
        String tempCookie = login(id).cookie();
        String tempCsrf = token(csrf(tempCookie));

        // Reuse (newPassword == temporaryPassword) short-circuits without invoking Argon2id.
        org.mockito.Mockito.clearInvocations(encoder);
        var reuse = call("POST", "/auth/password", tempCookie, tempCsrf,
                Map.of("temporaryPassword", PASSWORD, "newPassword", PASSWORD, "confirmPassword", PASSWORD));
        assertThat(reuse.status()).isEqualTo(400);
        org.mockito.Mockito.verify(encoder, org.mockito.Mockito.never()).matches(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());
        org.mockito.Mockito.verify(encoder, org.mockito.Mockito.never()).encode(org.mockito.ArgumentMatchers.any());

        // Real password change executes Argon2id outside any transaction/global lock so concurrent staff requests proceed.
        var started = new java.util.concurrent.CountDownLatch(1);
        var resume = new java.util.concurrent.CountDownLatch(1);
        var txActive = new java.util.concurrent.atomic.AtomicBoolean(true);
        org.mockito.Mockito.doAnswer(invocation -> {
            txActive.set(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
            started.countDown();
            assertThat(resume.await(15, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(encoder).matches(org.mockito.ArgumentMatchers.eq(PASSWORD), org.mockito.ArgumentMatchers.anyString());
        try (var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var pending = pool.submit(() -> call("POST", "/auth/password", tempCookie, tempCsrf,
                    Map.of("temporaryPassword", PASSWORD, "newPassword", "New-Disposable-Password-99",
                            "confirmPassword", "New-Disposable-Password-99")));
            assertThat(started.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(txActive.get()).isFalse();
            assertThat(call("GET", "/auth/session", otherSession.cookie(), null, Map.of()).status()).isEqualTo(200);
            resume.countDown();
            assertThat(pending.get(15, java.util.concurrent.TimeUnit.SECONDS).status()).isEqualTo(204);
        } finally {
            org.mockito.Mockito.reset(encoder);
        }
    }
}
