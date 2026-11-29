package com.cruiseportal.dining;

import static com.cruiseportal.dining.MenuContent.map;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.menu.MenuScanner;
import com.cruiseportal.dining.menu.MenuStorage;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

class MenuPlanConcurrencyTests {
    @Test
    void twoManagersCannotBothSetTheSameEmptyCellAndRetryKeepsOneHistory() throws Exception {
        String admin = System.getenv("SPRING_DATASOURCE_URL");
        String username = System.getenv("SPRING_DATASOURCE_USERNAME");
        String password = System.getenv("SPRING_DATASOURCE_PASSWORD");
        String database = "menu_concurrency_" + UUID.randomUUID().toString().replace("-", "");
        try (var connection = DriverManager.getConnection(admin, username, password); var sql = connection.createStatement()) {
            sql.execute("CREATE DATABASE " + database);
            try {
                exercise(admin.substring(0, admin.lastIndexOf('/') + 1) + database, username, password);
            } finally {
                sql.execute("DROP DATABASE " + database + " WITH (FORCE)");
            }
        }
    }

    private void exercise(String url, String username, String password) throws Exception {
        Flyway.configure().dataSource(url, username, password).load().migrate();
        var source = new DriverManagerDataSource(url, username, password);
        var jdbc = new JdbcTemplate(source);
        var manager = new DataSourceTransactionManager(source);
        var tx = new TransactionTemplate(manager);
        var mapper = JsonMapper.builder().build();
        var actor = tx.execute(status -> {
            var account = jdbc.queryForMap("INSERT INTO staff_account(state) VALUES ('ACTIVE') RETURNING id,staff_id");
            UUID version = jdbc.queryForObject("""
                    INSERT INTO staff_identity_version(staff_account_id,version,ciphertext,nonce,key_version,normalization_version,document_digest,name_birth_digest,changed_by)
                    VALUES (?,1,'\\x01',decode(repeat('00',12),'hex'),'v1',1,decode(repeat('00',32),'hex'),decode(repeat('00',32),'hex'),?) RETURNING id
                    """, UUID.class, account.get("id"), account.get("id"));
            jdbc.update("UPDATE staff_account SET current_identity_id=? WHERE id=?", version, account.get("id"));
            return account;
        });
        var access = mock(StaffAccess.class);
        var identity = new StaffActor((UUID) actor.get("id"), (String) actor.get("staff_id"));
        when(access.currentActor()).thenReturn(identity);
        when(access.requireVenuePermission(any(), anyString())).thenReturn(identity);
        UUID restaurant = jdbc.queryForObject("INSERT INTO restaurant(name) VALUES ('Concurrency restaurant') RETURNING id", UUID.class);
        UUID ship = jdbc.queryForObject("INSERT INTO voyage_ship(name) VALUES ('Concurrency ship') RETURNING id", UUID.class);
        LocalDate date = LocalDate.now().plusDays(1);
        UUID voyage = jdbc.queryForObject("INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone) VALUES (?,'Concurrency voyage',?,?,'PLANNED','UTC') RETURNING id", UUID.class, ship, date, date);
        var directory = mock(VoyageDirectory.class);
        when(directory.find(voyage)).thenReturn(java.util.Optional.of(new VoyageDirectory.Schedule(voyage, "Concurrency voyage", date, date, "PLANNED", "UTC")));
        var audit = mock(AuditTrail.class);
        var objects = new java.util.concurrent.ConcurrentHashMap<String, byte[]>();
        MenuStorage storage = new MenuStorage() {
            public void put(String key, byte[] data) { objects.put(key, data); }
            public byte[] get(String key) { return objects.get(key); }
            public void delete(String key) { objects.remove(key); }
        };
        var scanner = mock(MenuScanner.class);
        var files = new MenuFiles(jdbc, mapper, access, audit, storage, scanner, manager);
        var api = new DiningMenus(jdbc, mapper, access, directory,
                new com.cruiseportal.dining.restaurant.RestaurantRepository(jdbc),
                new com.cruiseportal.dining.session.DiningSessionRepository(jdbc, mapper), audit, files, manager);
        var created = tx.execute(status -> api.handle("POST", "/dining/restaurants/" + restaurant + "/menus", Map.of("_body", mapper.writeValueAsString(map(
                "mutationId", UUID.randomUUID(), "name", "Lunch", "format", "DISHES", "mealPeriod", "LUNCH", "sections", List.of(map("name", "Mains", "dishes", List.of(map("name", "Soup"))))))), UUID.randomUUID()));
        var menu = mapper.readTree(mapper.writeValueAsBytes(created.body())).path("id").asString();
        String path = "/dining/restaurants/" + restaurant + "/menu-plan/cells";
        var request = map("mutationId", UUID.randomUUID(), "voyageId", voyage, "date", date.toString(), "mealPeriod", "LUNCH", "menuId", menu, "expectedRevision", null);
        var gate = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> {
                gate.await();
                return tx.execute(status -> api.handle("PUT", path, Map.of("_body", mapper.writeValueAsString(request)), UUID.randomUUID()).status());
            });
            var secondRequest = new java.util.LinkedHashMap<>(request);
            secondRequest.put("mutationId", UUID.randomUUID());
            var second = executor.submit(() -> {
                gate.await();
                try {
                    return tx.execute(status -> api.handle("PUT", path, Map.of("_body", mapper.writeValueAsString(secondRequest)), UUID.randomUUID()).status());
                } catch (DiningProblem conflict) {
                    assertThat(conflict.code()).isEqualTo("REVISION_CONFLICT");
                    return 409;
                }
            });
            gate.countDown();
            int one;
            try {
                one = first.get();
            } catch (java.util.concurrent.ExecutionException conflict) {
                assertThat(conflict.getCause()).isInstanceOf(DiningProblem.class);
                one = 409;
            }
            assertThat(List.of(one, second.get())).containsExactlyInAnyOrder(200, 409);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_plan_history", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM dining_menu_plan", Integer.class)).isEqualTo(1);
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "PNG", bytes);
        // A new menu's file is checked first. Save to library then publishes it.
        var upload = Map.of("_body", mapper.writeValueAsString(map("mutationId", UUID.randomUUID())), "_file", java.util.Base64.getEncoder().encodeToString(bytes.toByteArray()), "_filename", "menu.png");
        var staged = tx.execute(status -> api.handle("POST", "/dining/restaurants/" + restaurant + "/menu-files", upload, UUID.randomUUID()));
        UUID fileId = UUID.fromString(mapper.readTree(mapper.writeValueAsBytes(staged.body())).path("id").asString());
        files.poll();
        assertThat(files.row(fileId).get("status")).isEqualTo("PASSED");
        var fileMenu = tx.execute(status -> api.handle("POST", "/dining/restaurants/" + restaurant + "/menus", Map.of("_body", mapper.writeValueAsString(map(
                "mutationId", UUID.randomUUID(), "name", "File lunch", "format", "FILE", "mealPeriod", "LUNCH", "fileId", fileId.toString()))), UUID.randomUUID()));
        String fileMenuId = mapper.readTree(mapper.writeValueAsBytes(fileMenu.body())).path("id").asString();
        String filePath = "/dining/menus/" + fileMenuId + "/file";
        var started = new java.util.concurrent.CountDownLatch(1);
        var finish = new java.util.concurrent.CountDownLatch(1);
        when(scanner.scan(any())).thenAnswer(invocation -> {
            started.countDown();
            assertThat(finish.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return null;
        });
        var replacement = tx.execute(status -> api.handle("POST", filePath, Map.of("_body", mapper.writeValueAsString(map("mutationId", UUID.randomUUID())),
                "_file", upload.get("_file"), "_filename", "replacement.png"), UUID.randomUUID()));
        UUID replacementId = UUID.fromString(mapper.readTree(mapper.writeValueAsBytes(replacement.body())).path("id").asString());
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var checking = executor.submit(files::poll);
            try {
                assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                tx.executeWithoutResult(status -> api.handle("POST", "/dining/menu-files/" + replacementId + "/cancel",
                        Map.of("_body", mapper.writeValueAsString(map("mutationId", UUID.randomUUID()))), UUID.randomUUID()));
            } finally {
                finish.countDown();
            }
            checking.get();
        }
        assertThat(files.row(replacementId).get("status")).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT content->>'fileId' FROM dining_menu WHERE id=?::uuid", String.class, fileMenuId)).isEqualTo(fileId.toString());
    }
}
