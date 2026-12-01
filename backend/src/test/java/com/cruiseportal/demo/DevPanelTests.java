package com.cruiseportal.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Savepoint;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Integration checks for the local-only DevPanel fixture helper. Each test rolls back. */
@SpringBootTest
class DevPanelTests {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @TempDir Path tempDir;

    private void withPanel(Consumer<DevPanel> checks) throws Exception {
        Path keyFile = tempDir.resolve("pin-lookup.key");
        Files.writeString(keyFile, Base64.getEncoder().encodeToString(new byte[32]));
        Path htmlFile = tempDir.resolve("index.html");
        Files.writeString(htmlFile, "<!doctype html><title>Dev Panel Test</title>");

        new TransactionTemplate(manager).executeWithoutResult(status -> {
            DevPanel.DbRunner runner = new DevPanel.DbRunner() {
                @Override
                public <T> T run(DevPanel.SqlWork<T> work) throws Exception {
                    return jdbc.execute((ConnectionCallback<T>) db -> {
                        Savepoint savepoint = db.setSavepoint();
                        try {
                            return work.execute(db, jdbc);
                        } catch (Exception failure) {
                            db.rollback(savepoint);
                            if (failure instanceof RuntimeException runtime) {
                                throw runtime;
                            }
                            throw new IllegalStateException(failure);
                        }
                    });
                }
            };
            DevPanel panel = new DevPanel(runner, keyFile.toString(), htmlFile);
            DevPanel.Response reset = panel.handle("POST", "/dev/api/reset", "1", "");
            assertThat(reset.status()).isEqualTo(200);
            checks.accept(panel);
            status.setRollbackOnly();
        });
    }

    @Test
    void servesHtmlAndReadsSeededState() throws Exception {
        withPanel(panel -> {
            DevPanel.Response html = panel.handle("GET", "/dev/", null, "");
            assertThat(html.status()).isEqualTo(200);
            assertThat(html.contentType()).startsWith("text/html");
            assertThat(new String(html.body(), StandardCharsets.UTF_8)).contains("Dev Panel Test");

            DevPanel.Response state = panel.handle("GET", "/dev/api/state", null, "");
            assertThat(state.status()).isEqualTo(200);
            JsonNode json = json(state);
            assertThat(json.path("ship").path("name").asString()).isEqualTo(DemoSeeder.SHIP);
            assertThat(json.path("voyages")).hasSize(3);
            assertThat(json.path("groups")).isNotEmpty();
        });
    }

    @Test
    void rejectsMutationsWithoutGuardHeader() throws Exception {
        withPanel(panel -> {
            DevPanel.Response noHeader = panel.handle("POST", "/dev/api/voyages", null,
                    "{\"name\":\"Test\",\"startDate\":\"2027-01-01\",\"endDate\":\"2027-01-03\",\"status\":\"PLANNED\",\"shipTimezone\":\"UTC\"}");
            assertThat(noHeader.status()).isEqualTo(403);

            DevPanel.Response resetNoHeader = panel.handle("POST", "/dev/api/reset", "0", "");
            assertThat(resetNoHeader.status()).isEqualTo(403);
        });
    }

    @Test
    void createsUpdatesAndDeletesVoyagesAndEnforcesConstraints() throws Exception {
        withPanel(panel -> {
            LocalDate today = LocalDate.now(ZoneId.of("Asia/Singapore"));
            String futureStart = today.plusDays(10).toString();
            String futureEnd = today.plusDays(14).toString();
            String pastStart = today.minusDays(14).toString();
            String pastEnd = today.minusDays(10).toString();
            String currentStart = today.minusDays(1).toString();
            String currentEnd = today.plusDays(2).toString();

            DevPanel.Response invalidDates = panel.handle("POST", "/dev/api/voyages", "1",
                    "{\"name\":\"Backwards\",\"startDate\":\"" + futureEnd + "\",\"endDate\":\"" + futureStart
                            + "\",\"status\":\"PLANNED\",\"shipTimezone\":\"UTC\"}");
            assertThat(invalidDates.status()).isEqualTo(400);

            DevPanel.Response invalidZone = panel.handle("POST", "/dev/api/voyages", "1",
                    "{\"name\":\"Bad TZ\",\"startDate\":\"" + futureStart + "\",\"endDate\":\"" + futureEnd
                            + "\",\"status\":\"PLANNED\",\"shipTimezone\":\"Mars/Olympus\"}");
            assertThat(invalidZone.status()).isEqualTo(400);

            DevPanel.Response pastActive = panel.handle("POST", "/dev/api/voyages", "1",
                    "{\"name\":\"Ended\",\"startDate\":\"" + pastStart + "\",\"endDate\":\"" + pastEnd
                            + "\",\"status\":\"ACTIVE\",\"shipTimezone\":\"Asia/Singapore\"}");
            assertThat(pastActive.status()).isEqualTo(400);

            DevPanel.Response pastPlanned = panel.handle("POST", "/dev/api/voyages", "1",
                    "{\"name\":\"Past Planned\",\"startDate\":\"" + pastStart + "\",\"endDate\":\"" + pastEnd
                            + "\",\"status\":\"PLANNED\",\"shipTimezone\":\"Asia/Singapore\"}");
            assertThat(pastPlanned.status()).isEqualTo(400);

            DevPanel.Response futureCompleted = panel.handle("POST", "/dev/api/voyages", "1",
                    "{\"name\":\"Future Done\",\"startDate\":\"" + futureStart + "\",\"endDate\":\"" + futureEnd
                            + "\",\"status\":\"COMPLETED\",\"shipTimezone\":\"Asia/Singapore\"}");
            assertThat(futureCompleted.status()).isEqualTo(400);

            DevPanel.Response ongoingCompleted = panel.handle("POST", "/dev/api/voyages", "1",
                    "{\"name\":\"Ongoing Done\",\"startDate\":\"" + currentStart + "\",\"endDate\":\"" + currentEnd
                            + "\",\"status\":\"COMPLETED\",\"shipTimezone\":\"Asia/Singapore\"}");
            assertThat(ongoingCompleted.status()).isEqualTo(400);

            DevPanel.Response created = panel.handle("POST", "/dev/api/voyages", "1",
                    "{\"name\":\"KL - Phuket\",\"startDate\":\"" + futureStart + "\",\"endDate\":\"" + futureEnd
                            + "\",\"status\":\"PLANNED\",\"shipTimezone\":\"Asia/Singapore\"}");
            assertThat(created.status()).isEqualTo(201);
            String voyageId = json(created).path("id").asString();

            DevPanel.Response blockedFutureActive = panel.handle("PATCH", "/dev/api/voyages/" + voyageId, "1",
                    "{\"status\":\"ACTIVE\"}");
            assertThat(blockedFutureActive.status()).isEqualTo(400);

            DevPanel.Response forcedActive = panel.handle("PATCH", "/dev/api/voyages/" + voyageId, "1",
                    "{\"status\":\"ACTIVE\",\"force\":true}");
            assertThat(forcedActive.status()).isEqualTo(200);
            assertThat(json(forcedActive).path("status").asString()).isEqualTo("ACTIVE");

            DevPanel.Response updated = panel.handle("PATCH", "/dev/api/voyages/" + voyageId, "1",
                    "{\"startDate\":\"" + currentStart + "\",\"endDate\":\"" + currentEnd
                            + "\",\"status\":\"ACTIVE\",\"shipTimezone\":\"Asia/Tokyo\"}");
            assertThat(updated.status()).isEqualTo(200);
            JsonNode updatedJson = json(updated);
            assertThat(updatedJson.path("status").asString()).isEqualTo("ACTIVE");
            assertThat(updatedJson.path("endDate").asString()).isEqualTo(currentEnd);
            assertThat(updatedJson.path("shipTimezone").asString()).isEqualTo("Asia/Tokyo");

            DevPanel.Response deleted = panel.handle("DELETE", "/dev/api/voyages/" + voyageId, "1", "");
            assertThat(deleted.status()).isEqualTo(200);

            JsonNode state = json(panel.handle("GET", "/dev/api/state", null, ""));
            String referencedId = state.path("voyages").get(0).path("id").asString();
            DevPanel.Response conflict = panel.handle("DELETE", "/dev/api/voyages/" + referencedId, "1", "");
            assertThat(conflict.status()).isEqualTo(409);
        });
    }

    @Test
    void togglesPassengerFlagsAndMovesBookingGroupBetweenVoyages() throws Exception {
        withPanel(panel -> {
            JsonNode state = json(panel.handle("GET", "/dev/api/state", null, ""));
            JsonNode group = state.path("groups").get(0);
            String groupId = group.path("id").asString();
            String currentVoyageId = group.path("voyageId").asString();
            String targetVoyageId = null;
            for (JsonNode v : state.path("voyages")) {
                if (!v.path("id").asString().equals(currentVoyageId)) {
                    targetVoyageId = v.path("id").asString();
                    break;
                }
            }
            assertThat(targetVoyageId).isNotNull();

            DevPanel.Response moved = panel.handle("PATCH", "/dev/api/groups/" + groupId, "1",
                    "{\"voyageId\":\"" + targetVoyageId + "\"}");
            assertThat(moved.status()).isEqualTo(200);
            assertThat(json(moved).path("voyageId").asString()).isEqualTo(targetVoyageId);

            JsonNode passenger = group.path("passengers").get(0);
            String passengerId = passenger.path("id").asString();
            boolean nextPart = !passenger.path("participationActive").asBoolean();
            boolean nextOnboard = !passenger.path("onboard").asBoolean();

            DevPanel.Response toggled = panel.handle("PATCH", "/dev/api/passengers/" + passengerId, "1",
                    "{\"participationActive\":" + nextPart + ",\"onboard\":" + nextOnboard + "}");
            assertThat(toggled.status()).isEqualTo(200);
            assertThat(json(toggled).path("participationActive").asBoolean()).isEqualTo(nextPart);
            assertThat(json(toggled).path("onboard").asBoolean()).isEqualTo(nextOnboard);
        });
    }

    @Test
    void httpServerServesRequestsOverLoopback() throws Exception {
        Path htmlFile = tempDir.resolve("index.html");
        Files.writeString(htmlFile, "<!doctype html><h1>Loopback OK</h1>");
        DevPanel panel = new DevPanel(new DevPanel.DbRunner() {
            @Override
            public <T> T run(DevPanel.SqlWork<T> work) {
                throw new UnsupportedOperationException("Not called for HTML GET");
            }
        }, null, htmlFile);
        var server = panel.start(0);
        try {
            int port = server.getAddress().getPort();
            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/dev/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("Loopback OK");
            assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        } finally {
            server.stop(0);
        }
    }

    private static JsonNode json(DevPanel.Response response) {
        try {
            return MAPPER.readTree(response.body());
        } catch (Exception failure) {
            throw new AssertionError("Invalid JSON response: " + new String(response.body(), StandardCharsets.UTF_8), failure);
        }
    }
}
