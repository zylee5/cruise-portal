package com.cruiseportal.staffaccess;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.portal.StaffResult;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class StaffAccountManagement {
    private final JdbcTemplate jdbc;
    private final AuditTrail audit;
    private final StaffIdentityProtection protection;
    private final Argon2PasswordEncoder encoder;
    private final ObjectMapper mapper;
    StaffAccountManagement(JdbcTemplate jdbc, AuditTrail audit, StaffIdentityProtection protection,
            Argon2PasswordEncoder encoder, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.protection = protection;
        this.encoder = encoder;
        this.mapper = mapper;
    }
    private static final class Rejected extends RuntimeException {
        final int status;
        final String code;
        Rejected(int status, String code) {
            this.status = status;
            this.code = code;
        }
    }
    private static void require(boolean valid, int status, String code) {
        if (!valid) {
            throw new Rejected(status, code);
        }
    }
    void event(String action, StaffActor actor, String target, UUID request, boolean denied) {
        audit.append(new AuditEventDetails(Instant.now(), actor == null ? null : actor.accountId(), actor == null ? null : actor.staffId(),
                action, action.equals("STAFF_ACCOUNT_LIST_READ") ? "STAFF_ACCOUNTS" : "STAFF_ACCOUNT", target,
                denied ? "DENIED" : "SUCCESS", request, denied ? "ACCESS_DENIED" : null));
    }
    public StaffResult execute(String method, String path, StaffActor actor, Map<String, String> input, UUID request) {
        String[] pieces = path.split("/");
        boolean search = method.equals("POST") && path.equals("/accounts/search");
        String target = !search && pieces.length >= 3 ? pieces[2] : null;
        String action = search ? "STAFF_ACCOUNT_LIST_READ" : action(method, pieces);
        if (jdbc.queryForObject("SELECT count(*) FROM staff_admin_permission WHERE staff_account_id=? AND permission='staff.accounts.manage'",
                Integer.class, actor.accountId()) == 0) {
            // A denied creation has no allocated Staff ID. Attribute it to the requesting account.
            event(action, actor, target == null && !action.equals("STAFF_ACCOUNT_LIST_READ") ? actor.staffId() : target, request, true);
            return StaffResult.error(403, "ACCESS_DENIED", request);
        }
        try {
            if (search || (method.equals("GET") && target == null)) {
                var filter = search ? searchFilter(input.getOrDefault("_body", "{}")) : plainFilter(input);
                var body = list(filter);
                event(action, actor, null, request, false);
                return result(200, body);
            }
            if (method.equals("GET")) {
                var account = account(target);
                if (pieces.length == 4) {
                    var query = query(input);
                    var versions = jdbc.queryForList("SELECT v.*,a.staff_id AS changed_by_staff_id FROM staff_identity_version v "
                            + "JOIN staff_account a ON a.id=v.changed_by WHERE v.staff_account_id=? "
                            + "AND (?::uuid IS NULL OR v.id<?::uuid) ORDER BY v.id DESC LIMIT ?",
                            account.get("id"), query.before(), query.before(), query.limit() + 1);
                    var items = new ArrayList<Map<String, Object>>();
                    for (int index = 0; index < Math.min(versions.size(), query.limit()); index++) {
                        var row = versions.get(index);
                        var item = new LinkedHashMap<String, Object>();
                        item.put("id", row.get("id"));
                        item.put("version", row.get("version"));
                        JsonNode snapshot = decrypt(row);
                        item.put("identity", snapshot);
                        item.put("changes", changes(snapshot, index + 1 < versions.size() ? decrypt(versions.get(index + 1)) : null));
                        item.put("changedBy", row.get("changed_by_staff_id"));
                        item.put("changedAt", ((Timestamp) row.get("changed_at")).toInstant());
                        items.add(item);
                    }
                    var body = new LinkedHashMap<String, Object>();
                    body.put("items", items);
                    body.put("nextCursor", versions.size() > query.limit() ? versions.get(query.limit() - 1).get("id") : null);
                    event(action, actor, target, request, false);
                    return result(200, body);
                }
                var body = summary(account);
                body.put("identity", currentIdentity(account));
                body.put("administrativePermissions", permissions((UUID) account.get("id")));
                var assignments = assignments((UUID) account.get("id"));
                body.put("venueAssignments", assignments);
                body.put("assignments", assignments);
                record(account, body);
                event(action, actor, target, request, false);
                return result(200, body);
            }
            JsonNode body = mapper.readTree(input.getOrDefault("_body", "{}"));
            UUID mutation = UUID.fromString(text(body, "mutationId"));
            byte[] digest = protection.digest("mutation-v1", List.of(method, path, canonical(body)));
            var receipts = jdbc.queryForList("SELECT * FROM staff_mutation_receipt WHERE actor_account_id=? AND client_request_id=?",
                    actor.accountId(), mutation);
            if (!receipts.isEmpty()) {
                var receipt = receipts.getFirst();
                require(MessageDigest.isEqual(digest, (byte[]) receipt.get("payload_digest")), 409, "REQUEST_ID_REUSED");
                return receiptResult(receipt);
            }
            Map<String, Object> account;
            String generated = null;
            Instant expiry = null;
            List<String> warnings = List.of();
            String reason = null;
            int status = 200;
            boolean changed = true;
            if (target == null) {
                JsonNode identity = protection.identity(body.get("identity"));
                checkDuplicate(identity, null, body);
                require(!body.has("temporaryPassword"), 400, "INVALID_REQUEST");
                String password = generated = protection.generateTemporaryPassword();
                account = jdbc.queryForMap("INSERT INTO staff_account(state) VALUES ('PENDING_ACTIVATION') RETURNING *");
                appendIdentity(account, identity, actor, body);
                expiry = now().plusSeconds(86400);
                jdbc.update("INSERT INTO staff_credential(staff_account_id,password_hash,kind,expires_at) VALUES (?,?,'TEMPORARY',?)",
                        account.get("id"), encoder.encode(password), Timestamp.from(expiry));
                status = 201;
                warnings = protection.warnings(identity);
            } else {
                account = account(target);
                require(!account.get("state").equals("ARCHIVED"), 409, "INVALID_STATE_TRANSITION");
                require(body.path("expectedRevision").isIntegralNumber(), 400, "INVALID_REQUEST");
                require(body.get("expectedRevision").asLong() == ((Number) account.get("revision")).longValue(), 409, "REVISION_CONFLICT");
                String operation = pieces[3];
                if (operation.equals("identity")) {
                    JsonNode identity = protection.identity(body.get("identity"));
                    JsonNode current = currentIdentity(account);
                    changed = current == null || !java.util.Arrays.stream(StaffIdentityProtection.FIELDS)
                            .allMatch(field -> identity.get(field).equals(current.get(field)));
                    if (changed) {
                        checkDuplicate(identity, (UUID) account.get("id"), body);
                        appendIdentity(account, identity, actor, body);
                    }
                    warnings = protection.warnings(identity);
                } else {
                    require(text(body, "confirmedStaffId").equals(target), 400, "INVALID_REQUEST");
                    if (operation.equals("recovery")) {
                        require(!actor.accountId().equals(account.get("id")), 403, "ACCESS_DENIED");
                        require(!body.has("temporaryPassword"), 400, "INVALID_REQUEST");
                        String password = generated = protection.generateTemporaryPassword();
                        expiry = now().plusSeconds(86400);
                        jdbc.update("UPDATE staff_credential SET password_hash=?,kind='TEMPORARY',expires_at=? WHERE staff_account_id=?",
                                encoder.encode(password), Timestamp.from(expiry), account.get("id"));
                    } else {
                        require(!body.has("resetPassword") && !body.has("temporaryPassword"), 400, "INVALID_REQUEST");
                        String requested = text(body, "state");
                        String current = (String) account.get("state");
                        if (requested.equals("DISABLED")) {
                            require(!actor.accountId().equals(account.get("id")), 403, "ACCESS_DENIED");
                            reason = reason(body);
                            require(current.equals("ACTIVE") || current.equals("PENDING_ACTIVATION"), 409, "INVALID_STATE_TRANSITION");
                            if (current.equals("ACTIVE") && permissions((UUID) account.get("id")).contains("staff.accounts.manage")) {
                                require(jdbc.queryForObject("SELECT count(*) FROM staff_account a JOIN staff_admin_permission p ON p.staff_account_id=a.id "
                                        + "WHERE a.state='ACTIVE' AND p.permission='staff.accounts.manage'", Integer.class) > 1,
                                        409, "LAST_ACCOUNT_ADMINISTRATOR");
                            }
                        } else {
                            String restored = account.get("activated_at") == null ? "PENDING_ACTIVATION" : "ACTIVE";
                            require(!body.has("reason"), 400, "INVALID_REQUEST");
                            require(current.equals("DISABLED") && requested.equals(restored), 409, "INVALID_STATE_TRANSITION");
                            require(body.path("accessReviewed").isBoolean() && body.get("accessReviewed").asBoolean(), 400, "INVALID_REQUEST");
                        }
                        jdbc.update("UPDATE staff_account SET state=? WHERE id=?", requested, account.get("id"));
                        jdbc.update("INSERT INTO staff_status_change(staff_account_id,from_state,to_state,reason,changed_by) VALUES (?,?,?,?,?)",
                                account.get("id"), current, requested, reason, actor.accountId());
                        account.put("state", requested);
                    }
                    revoke((UUID) account.get("id"));
                }
                if (changed) {
                    jdbc.update("UPDATE staff_account SET revision=revision+1 WHERE id=?", account.get("id"));
                    account.put("revision", ((Number) account.get("revision")).longValue() + 1);
                }
            }
            if (changed) {
                event(action, actor, (String) account.get("staff_id"), request, false);
            }
            jdbc.update("INSERT INTO staff_mutation_receipt(actor_account_id,client_request_id,operation,payload_digest,target_staff_id,"
                    + "result_status,result_revision,result_state,result_warnings,credential_expires_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    actor.accountId(), mutation, method + " " + path, digest, account.get("staff_id"), status, account.get("revision"),
                    account.get("state"), warnings.toArray(String[]::new), expiry == null ? null : Timestamp.from(expiry));
            var stored = jdbc.queryForMap("SELECT * FROM staff_mutation_receipt WHERE actor_account_id=? AND client_request_id=?", actor.accountId(), mutation);
            var response = receiptResult(stored);
            if (generated != null) {
                @SuppressWarnings("unchecked")
                var shown = (Map<String, Object>) response.body();
                shown.put("temporaryPassword", generated);
            }
            return response;
        } catch (Rejected rejected) {
            if (rejected.status == 403) {
                event(action, actor, target, request, true);
            }
            return StaffResult.error(rejected.status, rejected.code, request);
        }
    }
    private static String reason(JsonNode body) {
        String value = text(body, "reason");
        int length = value.codePointCount(0, value.length());
        if (length < 1 || length > 500 || value.isBlank() || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("reason");
        }
        return value;
    }
    private static List<Map<String, Object>> changes(JsonNode after, JsonNode before) {
        var list = new ArrayList<Map<String, Object>>();
        for (String field : StaffIdentityProtection.FIELDS) {
            JsonNode next = after.path(field);
            JsonNode previous = before == null ? null : before.path(field);
            if (before != null && next.equals(previous)) {
                continue;
            }
            var change = new LinkedHashMap<String, Object>();
            change.put("field", field);
            change.put("before", previous == null || previous.isNull() || previous.isMissingNode() ? null : previous.asString());
            change.put("after", next.isNull() || next.isMissingNode() ? null : next.asString());
            list.add(change);
        }
        return list;
    }
    /** Sign-in status and activity for the account detail. Reads no session data beyond a yes/no answer. */
    private void record(Map<String, Object> account, Map<String, Object> body) {
        UUID id = (UUID) account.get("id");
        String staffId = (String) account.get("staff_id");
        String state = (String) account.get("state");
        var credentials = jdbc.queryForList("SELECT kind,expires_at,expires_at <= clock_timestamp() AS expired FROM staff_credential WHERE staff_account_id=?", id);
        boolean temporary = !credentials.isEmpty() && credentials.getFirst().get("kind").equals("TEMPORARY");
        boolean expired = temporary && Boolean.TRUE.equals(credentials.getFirst().get("expired"));
        String signIn = !(state.equals("ACTIVE") || state.equals("PENDING_ACTIVATION")) || credentials.isEmpty() ? "BLOCKED"
                : temporary ? (expired ? "TEMPORARY_PASSWORD_EXPIRED" : "PASSWORD_CHANGE_REQUIRED")
                : state.equals("ACTIVE") ? "CAN_SIGN_IN" : "BLOCKED";
        body.put("signInStatus", signIn);
        body.put("signedInNow", jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM spring_session WHERE principal_name=? "
                + "AND expiry_time > floor(extract(epoch FROM clock_timestamp())*1000)::bigint)", Boolean.class, id.toString()));
        body.put("temporaryPasswordExpiresAt", temporary ? ((Timestamp) credentials.getFirst().get("expires_at")).toInstant() : null);
        body.put("createdAt", ((Timestamp) account.get("created_at")).toInstant());
        body.put("createdBy", audit.latest("STAFF_ACCOUNT_CREATE", staffId, "SUCCESS").map(event -> event.entry().actorStaffId()).orElse(null));
        body.put("lastSignInAt", audit.latest("STAFF_LOGIN", staffId, "SUCCESS").map(event -> event.entry().occurredAt()).orElse(null));
        var changes = jdbc.queryForList("SELECT s.from_state,s.to_state,s.reason,s.changed_at,a.staff_id AS changed_by FROM staff_status_change s "
                + "JOIN staff_account a ON a.id=s.changed_by WHERE s.staff_account_id=? ORDER BY s.id DESC LIMIT 1", id);
        if (changes.isEmpty()) {
            body.put("lastStatusChange", null);
        } else {
            var row = changes.getFirst();
            var change = new LinkedHashMap<String, Object>();
            change.put("fromState", row.get("from_state"));
            change.put("toState", row.get("to_state"));
            change.put("reason", row.get("reason"));
            change.put("changedBy", row.get("changed_by"));
            change.put("changedAt", ((Timestamp) row.get("changed_at")).toInstant());
            body.put("lastStatusChange", change);
        }
    }
    private record Filter(String text, String state, boolean attention, UUID before, int limit) {}
    private static final java.util.Set<String> STATES = java.util.Set.of("PENDING_ACTIVATION", "ACTIVE", "DISABLED", "ARCHIVED");
    private Filter plainFilter(Map<String, String> input) {
        var query = query(input);
        return new Filter(null, null, false, query.before(), query.limit());
    }
    /** Validates a search body. The exception names the field only, so the API filter never repeats a value. */
    private Filter searchFilter(String json) {
        JsonNode body = mapper.readTree(json);
        String text = null;
        if (body.has("q")) {
            String value = body.get("q").isString() ? body.get("q").asString() : null;
            if (value == null || value.codePoints().anyMatch(Character::isISOControl) || value.isBlank()) {
                throw new IllegalArgumentException("q");
            }
            text = value.strip();
            if (text.codePointCount(0, text.length()) > 100) {
                throw new IllegalArgumentException("q");
            }
        }
        String state = null;
        if (body.has("state")) {
            if (!body.get("state").isString() || !STATES.contains(body.get("state").asString())) {
                throw new IllegalArgumentException("state");
            }
            state = body.get("state").asString();
        }
        if (body.has("attention") && !body.get("attention").isBoolean()) {
            throw new IllegalArgumentException("attention");
        }
        UUID before = null;
        if (body.has("before")) {
            try {
                before = UUID.fromString(text(body, "before"));
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("before");
            }
        }
        int limit = 20;
        if (body.has("limit")) {
            if (!body.get("limit").isIntegralNumber() || body.get("limit").asLong() < 1 || body.get("limit").asLong() > 100) {
                throw new IllegalArgumentException("limit");
            }
            limit = body.get("limit").asInt();
        }
        return new Filter(text == null ? null : protection.normalize(text, false), state,
                body.path("attention").asBoolean(false), before, limit);
    }
    /**
     * Lists accounts in descending UUID order. Names are encrypted, so the server decrypts each candidate and stops after
     * one more match than the page needs. The cursor is the last returned account.
     */
    private Map<String, Object> list(Filter filter) {
        LocalDate today = protection.today();
        var matches = new ArrayList<Map<String, Object>>();
        jdbc.query("""
                SELECT a.id,a.staff_id,a.state,a.revision,a.activated_at,
                       coalesce(c.kind='TEMPORARY' AND c.expires_at<=clock_timestamp(),false) AS temporary_expired,
                       v.id AS version_id,v.nonce,v.ciphertext
                FROM staff_account a
                LEFT JOIN staff_credential c ON c.staff_account_id=a.id
                LEFT JOIN staff_identity_version v ON v.id=a.current_identity_id
                WHERE (?::text IS NULL AND a.state<>'ARCHIVED' OR a.state=?::text) AND (?::uuid IS NULL OR a.id<?::uuid)
                ORDER BY a.id DESC
                """, (org.springframework.jdbc.core.ResultSetExtractor<Object>) rows -> {
            var rowMapper = new org.springframework.jdbc.core.ColumnMapRowMapper();
            while (matches.size() <= filter.limit() && rows.next()) {
                var row = rowMapper.mapRow(rows, 0);
                JsonNode identity = row.get("version_id") == null ? null
                        : protection.decrypt((UUID) row.get("id"), (UUID) row.get("version_id"), (byte[]) row.get("nonce"), (byte[]) row.get("ciphertext"));
                var reasons = attention((String) row.get("state"), Boolean.TRUE.equals(row.get("temporary_expired")), identity, today);
                boolean found = filter.text() == null || protection.normalize((String) row.get("staff_id"), false).contains(filter.text())
                        || identity != null && protection.normalize(identity.path("fullName").asString(), false).contains(filter.text());
                if (found && (!filter.attention() || !reasons.isEmpty())) {
                    var item = summary(row, identity);
                    item.put("attention", reasons);
                    matches.add(item);
                }
            }
            return null;
        }, filter.state(), filter.state(), filter.before(), filter.before());
        var body = new LinkedHashMap<String, Object>();
        var items = matches.stream().limit(filter.limit()).toList();
        for (var item : items) {
            // Only the returned items need the lookup, so the cost is at most one read for each item on the page.
            item.put("lastSignInAt", audit.latest("STAFF_LOGIN", (String) item.get("staffId"), "SUCCESS")
                    .map(event -> event.entry().occurredAt()).orElse(null));
        }
        body.put("items", items);
        body.put("nextCursor", matches.size() > filter.limit() ? matches.get(filter.limit() - 1).get("id") : null);
        body.put("countries", protection.countries());
        body.put("shipLocalDate", today.toString());
        return body;
    }
    /** Attention reasons apply to pending and active accounts only. A null expiration date never counts. */
    static List<String> attention(String state, boolean temporaryExpired, JsonNode identity, LocalDate today) {
        var reasons = new ArrayList<String>();
        if (!state.equals("ACTIVE") && !state.equals("PENDING_ACTIVATION")) {
            return reasons;
        }
        if (temporaryExpired) {
            reasons.add("TEMPORARY_PASSWORD_EXPIRED");
        }
        if (identity != null && identity.path("expirationDate").isString()) {
            LocalDate expires = LocalDate.parse(identity.get("expirationDate").asString());
            if (expires.isBefore(today)) {
                reasons.add("DOCUMENT_EXPIRED");
            } else if (!expires.isAfter(today.plusMonths(3))) {
                reasons.add("DOCUMENT_EXPIRING");
            }
        }
        return reasons;
    }
    private record Query(UUID before, int limit) {}
    private Query query(Map<String, String> input) {
        int limit = Integer.parseInt(input.getOrDefault("limit", "20"));
        require(limit >= 1 && limit <= 100, 400, "INVALID_REQUEST");
        return new Query(input.containsKey("before") ? UUID.fromString(input.get("before")) : null, limit);
    }
    private String action(String method, String[] pieces) {
        if (method.equals("GET")) {
            return pieces.length == 2 ? "STAFF_ACCOUNT_LIST_READ" : pieces.length == 4 ? "STAFF_IDENTITY_HISTORY_READ" : "STAFF_ACCOUNT_READ";
        }
        if (pieces.length == 2) {
            return "STAFF_ACCOUNT_CREATE";
        }
        return switch (pieces[3]) {
            case "identity" -> "STAFF_IDENTITY_CHANGE";
            case "status" -> "STAFF_ACCOUNT_STATUS_CHANGE";
            default -> "STAFF_RECOVERY_ISSUE";
        };
    }
    private StaffResult receiptResult(Map<String, Object> receipt) {
        var body = new LinkedHashMap<String, Object>();
        body.put("staffId", receipt.get("target_staff_id"));
        body.put("revision", receipt.get("result_revision"));
        body.put("state", receipt.get("result_state"));
        try {
            body.put("warnings", List.of((String[]) ((java.sql.Array) receipt.get("result_warnings")).getArray()));
        } catch (java.sql.SQLException failure) {
            throw new IllegalStateException("Mutation result is unavailable.");
        }
        body.put("expiresAt", receipt.get("credential_expires_at") == null ? null : ((Timestamp) receipt.get("credential_expires_at")).toInstant());
        return result(((Number) receipt.get("result_status")).intValue(), body);
    }
    private static StaffResult result(int status, Object body) {
        return new StaffResult(status, body, null, null);
    }
    Map<String, Object> account(String staffId) {
        var rows = jdbc.queryForList("SELECT * FROM staff_account WHERE staff_id=? FOR UPDATE", staffId);
        require(!rows.isEmpty(), 404, "ACCOUNT_NOT_FOUND");
        return rows.getFirst();
    }
    record VenueAssignment(String venueType, UUID venueId, UUID roleId, String roleName) {}

    List<VenueAssignment> assignments(UUID accountId) {
        return jdbc.query("""
                SELECT a.venue_type,coalesce(a.restaurant_id,a.activity_venue_id),r.id,r.name
                FROM staff_venue_assignment a JOIN staff_role r ON r.id=a.role_id
                WHERE a.staff_account_id=? ORDER BY a.venue_type,coalesce(a.restaurant_id,a.activity_venue_id)
                """, (rs, n) -> new VenueAssignment(rs.getString(1), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4)), accountId);
    }

    public List<String> permissions(UUID account) {
        return jdbc.queryForList("SELECT permission FROM staff_admin_permission WHERE staff_account_id=? ORDER BY permission", String.class, account);
    }
    public String fullName(UUID accountId) {
        JsonNode identity = currentIdentity(jdbc.queryForMap("SELECT current_identity_id FROM staff_account WHERE id=?", accountId));
        return identity == null ? null : identity.path("fullName").asString();
    }
    private Map<String, Object> summary(Map<String, Object> account) {
        return summary(account, currentIdentity(account));
    }
    private Map<String, Object> summary(Map<String, Object> account, JsonNode identity) {
        var result = new LinkedHashMap<String, Object>();
        result.put("id", account.get("id"));
        result.put("staffId", account.get("staff_id"));
        result.put("name", identity == null ? "Identity incomplete" : identity.path("fullName").asString());
        result.put("state", account.get("state"));
        result.put("revision", account.get("revision"));
        result.put("activated", account.get("activated_at") != null);
        return result;
    }
    private JsonNode currentIdentity(Map<String, Object> account) {
        if (account.get("current_identity_id") == null) {
            return null;
        }
        return decrypt(jdbc.queryForMap("SELECT * FROM staff_identity_version WHERE id=?", account.get("current_identity_id")));
    }
    private JsonNode decrypt(Map<String, Object> row) {
        return protection.decrypt((UUID) row.get("staff_account_id"), (UUID) row.get("id"), (byte[]) row.get("nonce"), (byte[]) row.get("ciphertext"));
    }
    private void checkDuplicate(JsonNode identity, UUID excluded, JsonNode body) {
        require(jdbc.queryForObject("SELECT count(*) FROM staff_identity_version WHERE document_digest=? "
                + "AND (?::uuid IS NULL OR staff_account_id<>?::uuid)", Integer.class, protection.documentDigest(identity), excluded, excluded) == 0,
                409, "DUPLICATE_IDENTITY");
        boolean nameMatch = jdbc.queryForObject("SELECT count(*) FROM staff_identity_version WHERE name_birth_digest=? "
                + "AND (?::uuid IS NULL OR staff_account_id<>?::uuid)", Integer.class, protection.nameDigest(identity), excluded, excluded) > 0;
        if (nameMatch) {
            require(body.path("identityVerified").isBoolean() && body.get("identityVerified").asBoolean(), 409, "DUPLICATE_REVIEW_REQUIRED");
            String reason = text(body, "duplicateJustification");
            if (reason.isBlank() || reason.codePointCount(0, reason.length()) > 1000) {
                throw new IllegalArgumentException("duplicateJustification");
            }
        }
    }
    void appendIdentity(Map<String, Object> account, JsonNode identity, StaffActor actor, JsonNode body) {
        var payload = (tools.jackson.databind.node.ObjectNode) identity.deepCopy();
        if (body.has("duplicateJustification")) {
            payload.put("duplicateJustification", text(body, "duplicateJustification"));
        }
        UUID accountId = (UUID) account.get("id");
        UUID version = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        var encrypted = protection.encrypt(accountId, version, payload);
        jdbc.update("INSERT INTO staff_identity_version(id,staff_account_id,version,ciphertext,nonce,key_version,normalization_version,"
                + "document_digest,name_birth_digest,changed_by) SELECT ?,?,coalesce(max(version),0)+1,?,?, 'v1',1,?,?,? "
                + "FROM staff_identity_version WHERE staff_account_id=?", version, accountId, encrypted.ciphertext(), encrypted.nonce(),
                protection.documentDigest(identity), protection.nameDigest(identity), actor.accountId(), accountId);
        jdbc.update("UPDATE staff_account SET current_identity_id=? WHERE id=?", version, accountId);
        account.put("current_identity_id", version);
    }
    void revoke(UUID accountId) {
        jdbc.update("DELETE FROM spring_session WHERE principal_name=?", accountId.toString());
    }
    private Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }
    private static String text(JsonNode body, String field) {
        if (!body.path(field).isString()) {
            throw new IllegalArgumentException(field);
        }
        return body.get(field).asString();
    }
    static Object canonical(JsonNode node) {
        if (node.isObject()) {
            var object = new TreeMap<String, Object>();
            node.properties().forEach(entry -> object.put(entry.getKey(), canonical(entry.getValue())));
            return object;
        }
        if (node.isArray()) {
            var list = new ArrayList<Object>();
            node.forEach(value -> list.add(canonical(value)));
            return list;
        }
        if (node.isNull()) {
            return null;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        return node.isNumber() ? node.asDecimal() : node.asString();
    }
}
