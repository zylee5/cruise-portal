package com.cruiseportal.dining.menu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.menu.MenuFileService.UploadCommand;
import com.cruiseportal.dining.menu.MenuPlanService.SetPlanCellCommand;
import com.cruiseportal.dining.menu.MenuService.CreateMenuCommand;
import com.cruiseportal.dining.menu.file.MenuScanner;
import com.cruiseportal.dining.menu.file.MenuStorage;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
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
        when(directory.find(voyage)).thenReturn(Optional.of(new VoyageDirectory.Schedule(voyage, "Concurrency voyage", date, date, "PLANNED", "UTC")));
        var audit = mock(AuditTrail.class);
        var objects = new java.util.concurrent.ConcurrentHashMap<String, byte[]>();
        MenuStorage storage = new MenuStorage() {
            public void put(String key, byte[] data) {
                objects.put(key, data);
            }

            public byte[] get(String key) {
                return objects.get(key);
            }

            public void delete(String key) {
                objects.remove(key);
            }
        };
        var scanner = mock(MenuScanner.class);
        var savepoint = new DiningSavepoint(manager);
        var menuRepo = new MenuRepository(jdbc, mapper);
        var fileRepo = new MenuFileRepository(jdbc);
        var restaurantRepo = new RestaurantRepository(jdbc);
        var sessionRepo = new DiningSessionRepository(jdbc, mapper);
        var files = new MenuFileService(fileRepo, menuRepo, restaurantRepo, storage, access, audit, savepoint, mapper, manager);
        var worker = new MenuFileWorker(fileRepo, access, audit, storage, scanner, manager);
        var plans = new MenuPlanService(menuRepo, files, restaurantRepo, directory, access, audit, savepoint, mapper);
        var menus = new MenuService(menuRepo, plans, files, restaurantRepo, sessionRepo, access, audit, savepoint, mapper);

        var created = tx.execute(status -> menus.createMenu(new CreateMenuCommand(
                restaurant, UUID.randomUUID(), "Lunch", "LUNCH", "DISHES",
                Optional.of(List.of(new MenuContent.SectionInput(null, "Mains", null,
                        List.of(new MenuContent.DishInput(null, "Soup", ""))))),
                null, null, UUID.randomUUID())));
        UUID menuId = created.menu().summary().id();
        var gate = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> {
                gate.await();
                tx.execute(status -> plans.setCell(new SetPlanCellCommand(
                        restaurant, UUID.randomUUID(), voyage, date.toString(), "LUNCH",
                        menuId, null, Optional.empty(), UUID.randomUUID())));
                return 200;
            });
            var second = executor.submit(() -> {
                gate.await();
                try {
                    tx.execute(status -> plans.setCell(new SetPlanCellCommand(
                            restaurant, UUID.randomUUID(), voyage, date.toString(), "LUNCH",
                            menuId, null, Optional.empty(), UUID.randomUUID())));
                    return 200;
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
        byte[] png = bytes.toByteArray();
        // A new menu's file is checked first. Save to library then publishes it.
        var staged = tx.execute(status -> files.completeUpload(new UploadCommand(
                restaurant, false, UUID.randomUUID().toString(), png, "menu.png", null, UUID.randomUUID())));
        UUID fileId = staged.file().id();
        worker.poll();
        assertThat(fileRepo.findById(fileId).orElseThrow().status()).isEqualTo("PASSED");
        var fileMenu = tx.execute(status -> menus.createMenu(new CreateMenuCommand(
                restaurant, UUID.randomUUID(), "File lunch", "LUNCH", "FILE",
                null, Optional.of(fileId.toString()), null, UUID.randomUUID())));
        UUID fileMenuId = fileMenu.menu().summary().id();
        var started = new java.util.concurrent.CountDownLatch(1);
        var finish = new java.util.concurrent.CountDownLatch(1);
        when(scanner.scan(any())).thenAnswer(invocation -> {
            started.countDown();
            assertThat(finish.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return null;
        });
        var replacement = tx.execute(status -> files.completeUpload(new UploadCommand(
                fileMenuId, true, UUID.randomUUID().toString(), png, "replacement.png", null, UUID.randomUUID())));
        UUID replacementId = replacement.file().id();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var checking = executor.submit(worker::poll);
            try {
                assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                tx.executeWithoutResult(status -> files.cancel(replacementId, UUID.randomUUID(), UUID.randomUUID()));
            } finally {
                finish.countDown();
            }
            checking.get();
        }
        assertThat(fileRepo.findById(replacementId).orElseThrow().status()).isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT content->>'fileId' FROM dining_menu WHERE id=?", String.class, fileMenuId))
                .isEqualTo(fileId.toString());

        // SEC-09: replayed mutationId skips S3 staging, and MenuFileWorker.poll drains multiple restaurants fairly in one cycle.
        when(scanner.scan(any())).thenReturn(null);
        String replayMutation = UUID.randomUUID().toString();
        String firstKey = files.stageUpload(identity.accountId(), restaurant, false, replayMutation, png);
        assertThat(firstKey).isNotNull();
        var committed = tx.execute(status -> files.completeUpload(new UploadCommand(
                restaurant, false, replayMutation, png, "replay.png", firstKey, UUID.randomUUID())));
        assertThat(committed.status()).isEqualTo(202);
        // Replayed mutationId skips stageUpload (returns null) so no orphan S3 object is staged.
        assertThat(files.stageUpload(identity.accountId(), restaurant, false, replayMutation, png)).isNull();
        // Concurrent second unattached CHECKING upload on the same restaurant also skips S3 staging.
        assertThat(files.stageUpload(identity.accountId(), restaurant, false, UUID.randomUUID().toString(), png)).isNull();

        UUID secondRestaurant = jdbc.queryForObject(
                "INSERT INTO restaurant(name) VALUES (?) RETURNING id", UUID.class, "Fictional Second " + UUID.randomUUID());
        UUID secondFileId;
        try {
            var secondCommitted = tx.execute(status -> files.completeUpload(new UploadCommand(
                    secondRestaurant, false, UUID.randomUUID().toString(), png, "second.png", null, UUID.randomUUID())));
            secondFileId = secondCommitted.file().id();
            // One poll() drains both restaurants' CHECKING files without a 2-second inter-file sleep.
            worker.poll();
            assertThat(fileRepo.findById(committed.file().id()).orElseThrow().status()).isEqualTo("PASSED");
            assertThat(fileRepo.findById(secondFileId).orElseThrow().status()).isEqualTo("PASSED");
        } finally {
            jdbc.update("DELETE FROM dining_menu_file_deletion WHERE object_key IN (SELECT object_key FROM dining_menu_file WHERE restaurant_id=?)", secondRestaurant);
            jdbc.update("DELETE FROM dining_menu_file WHERE restaurant_id=?", secondRestaurant);
            jdbc.update("DELETE FROM dining_mutation_receipt WHERE restaurant_id=?", secondRestaurant);
            jdbc.update("DELETE FROM restaurant WHERE id=?", secondRestaurant);
        }
    }
}
