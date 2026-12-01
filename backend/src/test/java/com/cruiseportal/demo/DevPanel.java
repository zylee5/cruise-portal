package com.cruiseportal.demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Local-only development panel for inspecting and adjusting voyages, passengers, and demo data.
 * Lives in test code and runs only when started manually via the local Compose tools profile.
 */
public final class DevPanel {
    static final int DEFAULT_PORT = 8090;
    static final String HEADER_GUARD = "X-Dev-Panel";
    private static final Set<String> STATUSES = Set.of("PLANNED", "ACTIVE", "COMPLETED");
    private static final int MAX_BODY_BYTES = 64 * 1024;

    private final DbRunner dbRunner;
    private final String pinKeyFile;
    private final Path htmlPath;
    private final ObjectMapper mapper = new ObjectMapper();

    @FunctionalInterface
    interface SqlWork<T> {
        T execute(Connection connection, JdbcTemplate jdbc) throws Exception;
    }

    @FunctionalInterface
    interface DbRunner {
        <T> T run(SqlWork<T> work) throws Exception;
    }

    record Response(int status, String contentType, byte[] body) {
        static Response json(int status, String body) {
            return new Response(status, "application/json; charset=utf-8", body.getBytes(StandardCharsets.UTF_8));
        }

        static Response html(int status, byte[] body) {
            return new Response(status, "text/html; charset=utf-8", body);
        }
    }

    DevPanel(DbRunner dbRunner, String pinKeyFile, Path htmlPath) {
        this.dbRunner = dbRunner;
        this.pinKeyFile = pinKeyFile;
        this.htmlPath = htmlPath;
    }

    public static void main(String[] args) throws IOException {
        String url = System.getenv("SPRING_DATASOURCE_URL");
        String user = System.getenv("SPRING_DATASOURCE_USERNAME");
        String password = System.getenv("SPRING_DATASOURCE_PASSWORD");
        String pinKeyFile = System.getenv("PASSENGER_PIN_LOOKUP_KEY_FILE");
        String htmlEnv = System.getenv("DEV_PANEL_HTML");
        Path htmlPath = Path.of(htmlEnv == null || htmlEnv.isBlank() ? "/dev-panel/index.html" : htmlEnv);
        int port = parsePort(System.getenv("DEV_PANEL_PORT"));

        DbRunner runner = new DbRunner() {
            @Override
            public <T> T run(SqlWork<T> work) throws Exception {
                try (Connection db = DriverManager.getConnection(url, user, password)) {
                    db.setAutoCommit(false);
                    try {
                        JdbcTemplate jdbc = new JdbcTemplate(new SingleConnectionDataSource(db, true));
                        T result = work.execute(db, jdbc);
                        db.commit();
                        return result;
                    } catch (Exception failure) {
                        db.rollback();
                        throw failure;
                    }
                }
            }
        };

        DevPanel panel = new DevPanel(runner, pinKeyFile, htmlPath);
        HttpServer server = panel.start(port);
        System.out.println("Dev panel listening on port " + server.getAddress().getPort());
    }

    private static int parsePort(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PORT;
        }
        return Integer.parseInt(raw.trim());
    }

    HttpServer start(int port) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.createContext("/dev", this::exchange);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
        return server;
    }

    private void exchange(HttpExchange http) throws IOException {
        try {
            String method = http.getRequestMethod();
            String path = http.getRequestURI().getPath();
            String guard = http.getRequestHeaders().getFirst(HEADER_GUARD);
            byte[] rawBody = http.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
            Response response;
            if (rawBody.length > MAX_BODY_BYTES) {
                response = error(413, "Request body is too large.");
            } else {
                String body = new String(rawBody, StandardCharsets.UTF_8);
                response = handle(method, path, guard, body);
            }
            http.getResponseHeaders().set("Content-Type", response.contentType());
            http.getResponseHeaders().set("Cache-Control", "no-store");
            http.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            http.sendResponseHeaders(response.status(), response.body().length);
            try (var out = http.getResponseBody()) {
                out.write(response.body());
            }
        } catch (Exception failure) {
            byte[] body = errorJson("Unexpected server error.").getBytes(StandardCharsets.UTF_8);
            http.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            http.getResponseHeaders().set("Cache-Control", "no-store");
            http.sendResponseHeaders(500, body.length);
            try (var out = http.getResponseBody()) {
                out.write(body);
            }
        } finally {
            http.close();
        }
    }

    Response handle(String method, String path, String guard, String body) {
        if ("GET".equals(method) && ("/dev".equals(path) || "/dev/".equals(path) || "/dev/index.html".equals(path))) {
            return serveHtml();
        }
        if ("GET".equals(method) && "/dev/api/state".equals(path)) {
            return readState();
        }
        if (isMutation(method) && !"1".equals(guard)) {
            return error(403, "Missing required " + HEADER_GUARD + " header.");
        }
        if ("POST".equals(method) && "/dev/api/voyages".equals(path)) {
            return createVoyage(body);
        }
        if ("POST".equals(method) && "/dev/api/reset".equals(path)) {
            return resetDemoData();
        }
        if (path.startsWith("/dev/api/voyages/")) {
            UUID id = parseUuid(path.substring("/dev/api/voyages/".length()));
            if (id == null) {
                return error(400, "Invalid voyage ID.");
            }
            if ("PATCH".equals(method)) {
                return updateVoyage(id, body);
            }
            if ("DELETE".equals(method)) {
                return deleteVoyage(id);
            }
        }
        if ("PATCH".equals(method) && path.startsWith("/dev/api/passengers/")) {
            UUID id = parseUuid(path.substring("/dev/api/passengers/".length()));
            if (id == null) {
                return error(400, "Invalid passenger ID.");
            }
            return updatePassenger(id, body);
        }
        if ("PATCH".equals(method) && path.startsWith("/dev/api/groups/")) {
            UUID id = parseUuid(path.substring("/dev/api/groups/".length()));
            if (id == null) {
                return error(400, "Invalid booking group ID.");
            }
            return updateGroup(id, body);
        }
        return error(404, "Not found.");
    }

    private static boolean isMutation(String method) {
        return "POST".equals(method) || "PATCH".equals(method) || "PUT".equals(method) || "DELETE".equals(method);
    }

    private Response serveHtml() {
        try {
            if (!Files.isRegularFile(htmlPath)) {
                return error(500, "Dev panel HTML file is missing.");
            }
            return Response.html(200, Files.readAllBytes(htmlPath));
        } catch (IOException failure) {
            return error(500, "Could not read dev panel HTML file.");
        }
    }

    private Response readState() {
        try {
            ObjectNode root = dbRunner.run((db, jdbc) -> {
                ObjectNode payload = mapper.createObjectNode();
                List<Map<String, Object>> ships = jdbc.queryForList("SELECT id, name FROM voyage_ship LIMIT 1");
                if (ships.isEmpty()) {
                    payload.putNull("ship");
                } else {
                    ObjectNode ship = payload.putObject("ship");
                    ship.put("id", ships.getFirst().get("id").toString());
                    ship.put("name", ships.getFirst().get("name").toString());
                }

                ArrayNode voyages = payload.putArray("voyages");
                jdbc.query("""
                        SELECT v.id, v.name, v.start_date, v.end_date, v.status, v.ship_timezone,
                               (SELECT count(*) FROM passenger_booking_group g WHERE g.voyage_id = v.id) AS group_count,
                               (SELECT count(*) FROM dining_session s WHERE s.voyage_id = v.id) AS session_count
                        FROM voyage_voyage v
                        ORDER BY v.start_date DESC, v.id
                        """, rs -> {
                    ObjectNode item = voyages.addObject();
                    String timezone = rs.getString("ship_timezone");
                    item.put("id", rs.getObject("id", UUID.class).toString());
                    item.put("name", rs.getString("name"));
                    item.put("startDate", rs.getObject("start_date", LocalDate.class).toString());
                    item.put("endDate", rs.getObject("end_date", LocalDate.class).toString());
                    item.put("status", rs.getString("status"));
                    item.put("shipTimezone", timezone);
                    item.put("shipToday", shipToday(timezone).toString());
                    item.put("groupCount", rs.getInt("group_count"));
                    item.put("sessionCount", rs.getInt("session_count"));
                });

                Map<UUID, ObjectNode> groupNodes = new LinkedHashMap<>();
                ArrayNode groups = payload.putArray("groups");
                jdbc.query("""
                        SELECT g.id, g.booking_reference, g.voyage_id, v.name AS voyage_name, v.status AS voyage_status
                        FROM passenger_booking_group g
                        JOIN voyage_voyage v ON v.id = g.voyage_id
                        ORDER BY v.start_date DESC, g.booking_reference
                        """, rs -> {
                    UUID groupId = rs.getObject("id", UUID.class);
                    ObjectNode item = groups.addObject();
                    item.put("id", groupId.toString());
                    item.put("bookingReference", rs.getString("booking_reference"));
                    item.put("voyageId", rs.getObject("voyage_id", UUID.class).toString());
                    item.put("voyageName", rs.getString("voyage_name"));
                    item.put("voyageStatus", rs.getString("voyage_status"));
                    item.putArray("passengers");
                    groupNodes.put(groupId, item);
                });

                jdbc.query("""
                        SELECT p.id, p.booking_group_id, p.given_name, p.surname, p.birth_date,
                               p.participation_active, p.onboard,
                               c.label AS cabin_label,
                               EXISTS (
                                   SELECT 1 FROM passenger_credential cred
                                   WHERE cred.passenger_id = p.id AND cred.state = 'ACTIVE'
                               ) AS has_pin
                        FROM passenger_passenger p
                        LEFT JOIN passenger_cabin_assignment a ON a.passenger_id = p.id AND a.ended_at IS NULL
                        LEFT JOIN voyage_cabin c ON c.id = a.cabin_id
                        ORDER BY p.given_name, p.surname, p.id
                        """, rs -> {
                    UUID groupId = rs.getObject("booking_group_id", UUID.class);
                    ObjectNode group = groupNodes.get(groupId);
                    if (group == null) {
                        return;
                    }
                    ArrayNode list = (ArrayNode) group.get("passengers");
                    ObjectNode passenger = list.addObject();
                    passenger.put("id", rs.getObject("id", UUID.class).toString());
                    passenger.put("givenName", rs.getString("given_name"));
                    passenger.put("surname", rs.getString("surname"));
                    passenger.put("birthDate", rs.getObject("birth_date", LocalDate.class).toString());
                    passenger.put("participationActive", rs.getBoolean("participation_active"));
                    passenger.put("onboard", rs.getBoolean("onboard"));
                    String cabin = rs.getString("cabin_label");
                    if (cabin == null) {
                        passenger.putNull("cabinLabel");
                    } else {
                        passenger.put("cabinLabel", cabin);
                    }
                    passenger.put("hasPin", rs.getBoolean("has_pin"));
                });

                return payload;
            });
            return Response.json(200, mapper.writeValueAsString(root));
        } catch (Exception failure) {
            return error(500, "Could not load local state.");
        }
    }

    private Response createVoyage(String body) {
        JsonNode json = parseJson(body);
        if (json == null || !json.isObject()) {
            return error(400, "Request body must be a JSON object.");
        }
        String name = textField(json, "name");
        if (name == null || name.isBlank()) {
            return error(400, "Voyage name is required.");
        }
        LocalDate startDate = dateField(json, "startDate");
        LocalDate endDate = dateField(json, "endDate");
        if (startDate == null || endDate == null) {
            return error(400, "Valid startDate and endDate (YYYY-MM-DD) are required.");
        }
        if (endDate.isBefore(startDate)) {
            return error(400, "End date must be on or after start date.");
        }
        String status = textField(json, "status");
        if (status == null || !STATUSES.contains(status)) {
            return error(400, "Status must be PLANNED, ACTIVE, or COMPLETED.");
        }
        String timezone = textField(json, "shipTimezone");
        if (!isValidZone(timezone)) {
            return error(400, "Ship timezone must be a valid IANA timezone (for example Asia/Kuala_Lumpur).");
        }
        boolean force = booleanField(json, "force");
        String dateRuleError = checkStatusDates(status, startDate, endDate, timezone.trim(), force);
        if (dateRuleError != null) {
            return error(400, dateRuleError);
        }
        try {
            ObjectNode created = dbRunner.run((db, jdbc) -> {
                List<UUID> ships = jdbc.queryForList("SELECT id FROM voyage_ship LIMIT 1", UUID.class);
                if (ships.isEmpty()) {
                    throw new ValidationFailure(400, "No ship exists yet. Reset demo data first.");
                }
                if (!isPgTimezone(jdbc, timezone)) {
                    throw new ValidationFailure(400, "Timezone is not recognized by PostgreSQL.");
                }
                UUID id = jdbc.queryForObject("""
                        INSERT INTO voyage_voyage(ship_id, name, start_date, end_date, status, ship_timezone)
                        VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                        """, UUID.class, ships.getFirst(), name.trim(), startDate, endDate, status, timezone.trim());
                ObjectNode item = mapper.createObjectNode();
                item.put("id", id.toString());
                item.put("name", name.trim());
                item.put("startDate", startDate.toString());
                item.put("endDate", endDate.toString());
                item.put("status", status);
                item.put("shipTimezone", timezone.trim());
                return item;
            });
            return Response.json(201, mapper.writeValueAsString(created));
        } catch (ValidationFailure failure) {
            return error(failure.status, failure.getMessage());
        } catch (Exception failure) {
            return mapDbError(failure, "Could not create voyage.");
        }
    }

    private Response updateVoyage(UUID id, String body) {
        JsonNode json = parseJson(body);
        if (json == null || !json.isObject()) {
            return error(400, "Request body must be a JSON object.");
        }
        try {
            ObjectNode updated = dbRunner.run((db, jdbc) -> {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT name, start_date, end_date, status, ship_timezone FROM voyage_voyage WHERE id = ?", id);
                if (rows.isEmpty()) {
                    throw new ValidationFailure(404, "Voyage not found.");
                }
                Map<String, Object> existing = rows.getFirst();
                String name = json.has("name") ? textField(json, "name") : existing.get("name").toString();
                if (name == null || name.isBlank()) {
                    throw new ValidationFailure(400, "Voyage name must not be blank.");
                }
                LocalDate startDate = json.has("startDate") ? dateField(json, "startDate")
                        : ((java.sql.Date) existing.get("start_date")).toLocalDate();
                LocalDate endDate = json.has("endDate") ? dateField(json, "endDate")
                        : ((java.sql.Date) existing.get("end_date")).toLocalDate();
                if (startDate == null || endDate == null) {
                    throw new ValidationFailure(400, "Valid startDate and endDate (YYYY-MM-DD) are required.");
                }
                if (endDate.isBefore(startDate)) {
                    throw new ValidationFailure(400, "End date must be on or after start date.");
                }
                String status = json.has("status") ? textField(json, "status") : existing.get("status").toString();
                if (status == null || !STATUSES.contains(status)) {
                    throw new ValidationFailure(400, "Status must be PLANNED, ACTIVE, or COMPLETED.");
                }
                String timezone = json.has("shipTimezone") ? textField(json, "shipTimezone")
                        : existing.get("ship_timezone").toString();
                if (!isValidZone(timezone) || !isPgTimezone(jdbc, timezone)) {
                    throw new ValidationFailure(400, "Ship timezone must be a valid PostgreSQL IANA timezone.");
                }
                boolean force = booleanField(json, "force");
                String dateRuleError = checkStatusDates(status, startDate, endDate, timezone.trim(), force);
                if (dateRuleError != null) {
                    throw new ValidationFailure(400, dateRuleError);
                }

                jdbc.update("""
                        UPDATE voyage_voyage
                        SET name = ?, start_date = ?, end_date = ?, status = ?, ship_timezone = ?
                        WHERE id = ?
                        """, name.trim(), startDate, endDate, status, timezone.trim(), id);

                ObjectNode item = mapper.createObjectNode();
                item.put("id", id.toString());
                item.put("name", name.trim());
                item.put("startDate", startDate.toString());
                item.put("endDate", endDate.toString());
                item.put("status", status);
                item.put("shipTimezone", timezone.trim());
                return item;
            });
            return Response.json(200, mapper.writeValueAsString(updated));
        } catch (ValidationFailure failure) {
            return error(failure.status, failure.getMessage());
        } catch (Exception failure) {
            return mapDbError(failure, "Could not update voyage.");
        }
    }

    private Response deleteVoyage(UUID id) {
        try {
            boolean deleted = dbRunner.run((db, jdbc) -> jdbc.update("DELETE FROM voyage_voyage WHERE id = ?", id) > 0);
            if (!deleted) {
                return error(404, "Voyage not found.");
            }
            ObjectNode ok = mapper.createObjectNode();
            ok.put("deleted", true);
            return Response.json(200, mapper.writeValueAsString(ok));
        } catch (Exception failure) {
            return mapDbError(failure, "Could not delete voyage.");
        }
    }

    private Response updatePassenger(UUID id, String body) {
        JsonNode json = parseJson(body);
        if (json == null || !json.isObject()) {
            return error(400, "Request body must be a JSON object.");
        }
        try {
            ObjectNode updated = dbRunner.run((db, jdbc) -> {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT participation_active, onboard FROM passenger_passenger WHERE id = ?", id);
                if (rows.isEmpty()) {
                    throw new ValidationFailure(404, "Passenger not found.");
                }
                Map<String, Object> existing = rows.getFirst();
                boolean participationActive = (Boolean) existing.get("participation_active");
                boolean onboard = (Boolean) existing.get("onboard");
                if (json.has("participationActive")) {
                    if (!json.get("participationActive").isBoolean()) {
                        throw new ValidationFailure(400, "participationActive must be a boolean.");
                    }
                    participationActive = json.get("participationActive").asBoolean();
                }
                if (json.has("onboard")) {
                    if (!json.get("onboard").isBoolean()) {
                        throw new ValidationFailure(400, "onboard must be a boolean.");
                    }
                    onboard = json.get("onboard").asBoolean();
                }
                jdbc.update("UPDATE passenger_passenger SET participation_active = ?, onboard = ? WHERE id = ?",
                        participationActive, onboard, id);
                ObjectNode item = mapper.createObjectNode();
                item.put("id", id.toString());
                item.put("participationActive", participationActive);
                item.put("onboard", onboard);
                return item;
            });
            return Response.json(200, mapper.writeValueAsString(updated));
        } catch (ValidationFailure failure) {
            return error(failure.status, failure.getMessage());
        } catch (Exception failure) {
            return mapDbError(failure, "Could not update passenger.");
        }
    }

    private Response updateGroup(UUID id, String body) {
        JsonNode json = parseJson(body);
        if (json == null || !json.isObject()) {
            return error(400, "Request body must be a JSON object.");
        }
        UUID voyageId = parseUuid(textField(json, "voyageId"));
        if (voyageId == null) {
            return error(400, "Valid voyageId is required.");
        }
        try {
            ObjectNode updated = dbRunner.run((db, jdbc) -> {
                Integer exists = jdbc.queryForObject("SELECT count(*) FROM voyage_voyage WHERE id = ?", Integer.class, voyageId);
                if (exists == null || exists == 0) {
                    throw new ValidationFailure(404, "Target voyage not found.");
                }
                int changed = jdbc.update("UPDATE passenger_booking_group SET voyage_id = ? WHERE id = ?", voyageId, id);
                if (changed == 0) {
                    throw new ValidationFailure(404, "Booking group not found.");
                }
                ObjectNode item = mapper.createObjectNode();
                item.put("id", id.toString());
                item.put("voyageId", voyageId.toString());
                return item;
            });
            return Response.json(200, mapper.writeValueAsString(updated));
        } catch (ValidationFailure failure) {
            return error(failure.status, failure.getMessage());
        } catch (Exception failure) {
            return mapDbError(failure, "Could not update booking group.");
        }
    }

    private Response resetDemoData() {
        try {
            String summary = dbRunner.run((db, jdbc) -> DemoSeeder.seed(db, pinKeyFile));
            ObjectNode result = mapper.createObjectNode();
            result.put("summary", summary);
            return Response.json(200, mapper.writeValueAsString(result));
        } catch (Exception failure) {
            return error(500, "Reset failed. Nothing changed. Check database migrations and key files.");
        }
    }

    private Response mapDbError(Exception failure, String fallback) {
        Throwable cause = failure;
        while (cause != null) {
            if (cause instanceof SQLException sql) {
                if ("23503".equals(sql.getSQLState())) {
                    return error(409, "Cannot complete change because dependent records still reference this item.");
                }
                if ("23514".equals(sql.getSQLState()) || "23505".equals(sql.getSQLState())) {
                    return error(409, "Change violates a database constraint.");
                }
            }
            cause = cause.getCause();
        }
        if (failure instanceof DataIntegrityViolationException) {
            return error(409, "Change violates a database constraint.");
        }
        return error(500, fallback);
    }

    private JsonNode parseJson(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(body);
        } catch (JacksonException failure) {
            return null;
        }
    }

    private static String textField(JsonNode json, String field) {
        JsonNode node = json.get(field);
        if (node == null || node.isNull() || !node.isString()) {
            return null;
        }
        return node.asString();
    }

    private static boolean booleanField(JsonNode json, String field) {
        JsonNode node = json.get(field);
        return node != null && node.isBoolean() && node.asBoolean();
    }

    private static LocalDate shipToday(String timezone) {
        try {
            return LocalDate.now(ZoneId.of(timezone.trim()));
        } catch (DateTimeException failure) {
            return LocalDate.now(ZoneId.of("UTC"));
        }
    }

    private static String checkStatusDates(String status, LocalDate startDate, LocalDate endDate, String timezone, boolean force) {
        if (force) {
            return null;
        }
        LocalDate today = LocalDate.now(ZoneId.of(timezone));
        if ("ACTIVE".equals(status)) {
            if (endDate.isBefore(today)) {
                return "An ACTIVE voyage cannot end before today (" + today + " in " + timezone + "). Enable override to force.";
            }
            if (startDate.isAfter(today)) {
                return "An ACTIVE voyage cannot start after today (" + today + " in " + timezone + "). Enable override to force.";
            }
        } else if ("PLANNED".equals(status)) {
            if (startDate.isBefore(today)) {
                return "A PLANNED voyage cannot start before today (" + today + " in " + timezone + "). Enable override to force.";
            }
        } else if ("COMPLETED".equals(status)) {
            if (endDate.isAfter(today)) {
                return "A COMPLETED voyage cannot end after today (" + today + " in " + timezone + "). Enable override to force.";
            }
        }
        return null;
    }

    private static LocalDate dateField(JsonNode json, String field) {
        String raw = textField(json, field);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeException failure) {
            return null;
        }
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException failure) {
            return null;
        }
    }

    private static boolean isValidZone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return false;
        }
        try {
            ZoneId.of(timezone.trim());
            return true;
        } catch (DateTimeException failure) {
            return false;
        }
    }

    private static boolean isPgTimezone(JdbcTemplate jdbc, String timezone) {
        Integer found = jdbc.queryForObject("SELECT count(*) FROM pg_timezone_names WHERE name = ?", Integer.class, timezone.trim());
        return found != null && found > 0;
    }

    private Response error(int status, String message) {
        return Response.json(status, errorJson(message));
    }

    private String errorJson(String message) {
        ObjectNode node = mapper.createObjectNode();
        node.put("error", message);
        return mapper.writeValueAsString(node);
    }

    private static final class ValidationFailure extends RuntimeException {
        private final int status;

        private ValidationFailure(int status, String message) {
            super(message);
            this.status = status;
        }
    }
}
