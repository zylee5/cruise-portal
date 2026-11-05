package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

@SpringBootTest
class StaffAuthenticationTests {
    @Autowired private StaffAccessService service;
    @Autowired private org.springframework.security.web.FilterChainProxy springSecurityFilterChain;
    @Autowired private tools.jackson.databind.ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private Argon2PasswordEncoder encoder;
    @Autowired private StaffAccountManagement accounts;
    @Autowired private org.springframework.transaction.PlatformTransactionManager manager;
    private static final String PASSWORD = "Disposable-Mixed-Case-Only";
    private String account(boolean permission) {
        return new org.springframework.transaction.support.TransactionTemplate(manager).execute(status -> {
        var row = jdbc.queryForMap("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING *");
        var identity = mapper.valueToTree(Map.of("fullName", "Fictional " + row.get("id"), "dateOfBirth", "1990-01-01",
                "documentType", "PASSPORT", "issuingCountry", "MY", "documentNumber", "TEST-" + row.get("id"), "expirationDate", "2030-01-01"));
        accounts.appendIdentity(row, identity, new com.cruiseportal.staffaccess.api.StaffActor((UUID) row.get("id"), (String) row.get("staff_id")),
                mapper.createObjectNode());
        jdbc.update("INSERT INTO staff_credential(staff_account_id,password_hash) VALUES (?,?)", row.get("id"), encoder.encode(PASSWORD));
        if (permission) {
            jdbc.update("INSERT INTO staff_admin_permission(staff_account_id,permission) VALUES (?,'audit.read')", row.get("id"));
        }
        return (String) row.get("staff_id");
        });
    }
    private StaffAccessService.Result call(String method, String path, String cookie, String csrf, Map<String,String> input) {
        try {
            var request = new org.springframework.mock.web.MockHttpServletRequest(method, "/api/v1/staff" + path);
            request.setSecure(true);
            if (cookie != null) {
                request.setCookies(new jakarta.servlet.http.Cookie("STAFF_SESSION", cookie));
            }
            if (csrf != null) {
                request.addHeader("X-CSRF-TOKEN", csrf);
            }
            if (method.equals("POST")) {
                request.setContentType("application/json");
                request.setContent(mapper.writeValueAsBytes(input));
            } else {
                input.forEach(request::addParameter);
            }
            var response = new org.springframework.mock.web.MockHttpServletResponse();
            springSecurityFilterChain.doFilter(request, response, (req, res) -> {
                throw new AssertionError("Staff endpoint escaped its security chain");
            });
            String header = response.getHeader("Set-Cookie");
            String session = header == null ? null : header.substring("STAFF_SESSION=".length(), header.indexOf(';'));
            String retry = response.getHeader("Retry-After");
            return new StaffAccessService.Result(response.getStatus(), response.getContentAsByteArray().length == 0 ? null
                    : mapper.readValue(response.getContentAsByteArray(), Map.class), session, retry == null ? null : Long.valueOf(retry));
        } catch (java.io.IOException | jakarta.servlet.ServletException failure) {
            throw new IllegalStateException(failure);
        }
    }
    private StaffAccessService.Result csrf(String cookie) {
        return call("GET", "/auth/csrf", cookie, null, Map.of());
    }
    private String token(StaffAccessService.Result result) {
        return (String) ((Map<?,?>) result.body()).get("token");
    }
    private StaffAccessService.Result login(String id) {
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
        assertThat(login(id).status()).isEqualTo(429);
        assertThat(jdbc.queryForObject("SELECT restricted_until FROM staff_login_guard WHERE login_key=?",java.sql.Timestamp.class,id)).isEqualTo(until);
    }
    @Test
    void permissionChangesTakeEffectAndReadsDoNotExtendSession() {
        String id = account(true);
        var session = login(id);
        var before = jdbc.queryForObject("SELECT last_access_time FROM spring_session WHERE session_id=?",Long.class,session.cookie());
        assertThat(call("GET","/audit/events",session.cookie(),null,Map.of("limit","1")).status()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT last_access_time FROM spring_session WHERE session_id=?",Long.class,session.cookie())).isEqualTo(before);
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
            assertThatThrownBy(() -> service.execute("POST", "/auth/login", anonymous.cookie(),
                    Map.of("staffId", id, "password", PASSWORD), rejected)).isInstanceOf(org.springframework.dao.DataAccessException.class);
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
            for (int n=0; n<6; n++) {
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
    void logoutAuditFailureRetainsSessionForRetry() {
        var signed = login(account(true));
        UUID request = UUID.randomUUID();
        jdbc.execute("ALTER TABLE audit_event ADD CONSTRAINT test_logout_failure CHECK(request_id <> '" + request + "'::uuid)");
        try {
            assertThatThrownBy(() -> service.execute("POST", "/auth/logout", signed.cookie(), Map.of(), request))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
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
        long old = System.currentTimeMillis()-1800001;
        jdbc.update("""
                UPDATE spring_session_attributes SET attribute_bytes=convert_to(?, 'UTF8')
                WHERE attribute_name='lastForegroundActionAt' AND session_primary_id=
                (SELECT primary_id FROM spring_session WHERE session_id=?)
                """, "{\"long\":" + old + "}", signed.cookie());
        assertThat(call("GET", "/auth/session", signed.cookie(), null, Map.of()).status()).isEqualTo(401);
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

}
