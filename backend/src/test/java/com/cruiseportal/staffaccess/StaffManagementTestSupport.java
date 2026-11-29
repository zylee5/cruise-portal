package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.ProtectedIdentity;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import com.cruiseportal.staffaccess.portal.StaffSessions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

abstract class StaffManagementTestSupport {
    static final String PASSWORD = "Fictional permanent passphrase 97";
    static final java.util.regex.Pattern GENERATED = java.util.regex.Pattern.compile("[A-HJKMNP-Z2-9]{5}(-[A-HJKMNP-Z2-9]{5}){3}");
    private final Map<String, String> temporaries = new java.util.concurrent.ConcurrentHashMap<>();
    static final String REASON = "Fictional leave of absence";
    static final String NEW_PASSWORD = "Fictional replacement passphrase 83";
    @Autowired JdbcTemplate jdbc;
    @Autowired StaffAuthorization access;
    @Autowired StaffSessions sessions;
    @Autowired StaffIdentityProtection protection;
    @Autowired Argon2PasswordEncoder encoder;
    @Autowired ObjectMapper mapper;
    @Autowired PlatformTransactionManager manager;
    @Autowired org.springframework.security.web.FilterChainProxy chain;
    @Autowired org.springframework.web.context.WebApplicationContext webContext;
    @Autowired javax.sql.DataSource dataSource;
    record Response(int status, JsonNode body, String cookie) {}
    Map<String, Object> identity() {
        return new LinkedHashMap<>(Map.of("fullName", "Fictional " + UUID.randomUUID(), "dateOfBirth", "1990-01-01", "documentType", "PASSPORT",
                "issuingCountry", "MY", "documentNumber", "TEST-" + UUID.randomUUID(), "expirationDate", "2030-12-31"));
    }
    String permanent(boolean admin) {
        return new TransactionTemplate(manager).execute(status -> {
            var row = jdbc.queryForMap("INSERT INTO staff_account(state,activated_at) VALUES ('ACTIVE',clock_timestamp()) RETURNING *");
            UUID id = (UUID) row.get("id");
            String staffId = (String) row.get("staff_id");
            var identityMap = identity();
            StaffFixtureSupport.appendIdentity(jdbc, protection, id, new ProtectedIdentity(
                    (String) identityMap.get("fullName"), (String) identityMap.get("dateOfBirth"),
                    (String) identityMap.get("documentType"), (String) identityMap.get("issuingCountry"),
                    (String) identityMap.get("documentNumber"), (String) identityMap.get("expirationDate"), null), id);
            jdbc.update("INSERT INTO staff_credential(staff_account_id,password_hash) VALUES (?,?)", id, encoder.encode(PASSWORD));
            if (admin) {
                jdbc.update("INSERT INTO staff_admin_permission(staff_account_id,permission) VALUES (?,'staff.accounts.manage')", id);
            }
            return staffId;
        });
    }
    Response request(String method, String path, String cookie, String csrf, Object body) {
        try {
            var builder = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
                    org.springframework.http.HttpMethod.valueOf(method), "/api/v1/staff" + path).secure(true);
            if (cookie != null) {
                builder.cookie(new jakarta.servlet.http.Cookie("STAFF_SESSION", cookie));
            }
            if (csrf != null) {
                builder.header("X-CSRF-TOKEN", csrf);
            }
            if (method.equals("GET") && body instanceof Map<?, ?> query) {
                query.forEach((key, value) -> builder.param(key.toString(), value.toString()));
            } else if (body != null) {
                builder.contentType("application/json");
                builder.content(mapper.writeValueAsBytes(body));
            }
            var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(webContext)
                    .addFilters(chain).build();
            var response = mvc.perform(builder).andReturn().getResponse();
            String header = response.getHeader("Set-Cookie");
            return new Response(response.getStatus(), response.getContentAsByteArray().length == 0 ? null : mapper.readTree(response.getContentAsByteArray()),
                    header == null ? null : header.substring(14, header.indexOf(';')));
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
    Response read(String path, String cookie) {
        return request("GET", path, cookie, null, null);
    }
    Response write(String method, String path, String cookie, Object body) {
        var csrf = read("/auth/csrf", cookie);
        return request(method, path, csrf.cookie() == null ? cookie : csrf.cookie(), csrf.body().get("token").asString(), body);
    }
    String login(String staffId, String password) {
        var response = write("POST", "/auth/login", null, Map.of("staffId", staffId, "password", password));
        assertThat(response.status()).isEqualTo(200);
        return response.cookie();
    }
    Map<String, Object> createBody(Map<String, Object> identity) {
        return new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID().toString(), "identity", identity));
    }
    String temp(String staffId) {
        return temporaries.get(staffId);
    }
    String recover(String admin, String target) {
        var result = write("POST", "/accounts/" + target + "/recovery", admin, mutation(admin, target));
        assertThat(result.status()).as(result.body().toString()).isEqualTo(200);
        temporaries.put(target, result.body().get("temporaryPassword").asString());
        return temp(target);
    }
    String create(String admin, Map<String, Object> identity) {
        var result = write("POST", "/accounts", admin, createBody(identity));
        assertThat(result.status()).as(result.body().toString()).isEqualTo(201);
        temporaries.put(result.body().get("staffId").asString(), result.body().get("temporaryPassword").asString());
        return result.body().get("staffId").asString();
    }
    Map<String, Object> mutation(String cookie, String target) {
        var detail = read("/accounts/" + target, cookie);
        assertThat(detail.status()).isEqualTo(200);
        return new LinkedHashMap<>(Map.of("mutationId", UUID.randomUUID().toString(), "expectedRevision", detail.body().get("revision").asLong(),
                "confirmedStaffId", target));
    }
    void disable(String admin, String id) {
        var disable = mutation(admin, id);
        disable.put("state", "DISABLED");
        disable.put("reason", REASON);
        assertThat(write("POST", "/accounts/" + id + "/status", admin, disable).status()).isEqualTo(200);
    }
    String venueAdmin() {
        String staffId = permanent(true);
        for (String permission : List.of("staff.roles.manage", "staff.assignments.manage")) {
            jdbc.update("""
                    INSERT INTO staff_admin_permission(staff_account_id,permission) SELECT id,? FROM staff_account WHERE staff_id=?
                    """, permission, staffId);
        }
        return login(staffId, PASSWORD);
    }

    String restaurant() {
        return jdbc.queryForObject("INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "Fictional " + UUID.randomUUID()).toString();
    }

    JsonNode role(String admin, String permission) {
        var response = write("POST", "/roles", admin, Map.of("mutationId", UUID.randomUUID(), "venueType", "RESTAURANT",
                "name", "Role " + UUID.randomUUID(), "permissions", List.of(permission)));
        assertThat(response.status()).as(response.body().toString()).isEqualTo(201);
        return response.body();
    }

    Response assign(String admin, String staff, String venue, String role, long revision) {
        var body = new LinkedHashMap<String, Object>();
        body.put("roleId", role);
        body.put("mutationId", UUID.randomUUID());
        body.put("expectedAssignmentRevision", revision);
        return write("PUT", "/accounts/" + staff + "/assignments/RESTAURANT/" + venue, admin, body);
    }

    Map<String, Object> previewedChange(String admin, JsonNode role, String name, String permission) {
        var proposed = new LinkedHashMap<String, Object>(Map.of("name", name, "permissions", List.of(permission)));
        var preview = write("POST", "/roles/" + role.get("id").asString() + "/preview", admin, proposed);
        assertThat(preview.status()).as(preview.body().toString()).isEqualTo(200);
        proposed.put("mutationId", UUID.randomUUID());
        proposed.put("confirmed", true);
        proposed.put("expectedRevision", preview.body().get("revision").asLong());
        proposed.put("impactToken", preview.body().get("impactToken").asString());
        return proposed;
    }
}
