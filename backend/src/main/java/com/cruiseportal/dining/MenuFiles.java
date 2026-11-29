package com.cruiseportal.dining;

import static com.cruiseportal.dining.MenuContent.map;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.menu.MenuFileChecks;
import com.cruiseportal.dining.menu.MenuScanner;
import com.cruiseportal.dining.menu.MenuStorage;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.api.StaffRouteHandler;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

@Component
public class MenuFiles {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final StaffAccess access;
    private final AuditTrail audit;
    private final MenuStorage storage;
    private final MenuScanner scanner;
    private final TransactionTemplate transactions;
    private final TransactionTemplate separate;

    MenuFiles(JdbcTemplate jdbc, ObjectMapper mapper, StaffAccess access, AuditTrail audit, MenuStorage storage,
            MenuScanner scanner, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.access = access;
        this.audit = audit;
        this.storage = storage;
        this.scanner = scanner;
        transactions = new TransactionTemplate(manager);
        separate = new TransactionTemplate(manager);
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    Map<String, Object> row(UUID id) {
        var rows = jdbc.queryForList("SELECT * FROM dining_menu_file WHERE id=?", id);
        if (rows.isEmpty()) {
            throw new DiningProblem(404, "FILE_NOT_FOUND", "The file does not exist.");
        }
        return rows.getFirst();
    }

    Object summary(UUID id) {
        var row = row(id);
        return map("id", id, "status", row.get("status"), "failureReason", row.get("failure_reason"), "detectedType", row.get("detected_type"),
                "sizeBytes", row.get("size_bytes"), "pages", row.get("pages"), "originalName", row.get("original_name"),
                "createdAt", ((Timestamp) row.get("created_at")).toInstant().toString(), "createdByName", access.displayName((UUID) row.get("actor")));
    }

    Object passengerSummary(UUID id) {
        var row = row(id);
        return map("id", id, "detectedType", row.get("detected_type"), "sizeBytes", row.get("size_bytes"), "pages", row.get("pages"));
    }

    Object latest(UUID menu, String status, boolean afterPublished) {
        var rows = jdbc.queryForList("""
                SELECT f.id,f.dismissed_at FROM dining_menu_file f WHERE f.menu_id=? AND f.status=?
                """ + (afterPublished ? " AND f.created_at>COALESCE((SELECT p.created_at FROM dining_menu_file p JOIN dining_menu m ON m.id=p.menu_id WHERE m.id=f.menu_id AND m.content->>'fileId'=p.id::text),'-infinity'::timestamptz)" : "")
                + " ORDER BY f.created_at DESC,f.id DESC LIMIT 1", menu, status);
        // A removed newest ready file hides the older ones too: staff removed the result of the latest attempt.
        return rows.isEmpty() || rows.getFirst().get("dismissed_at") != null ? null : summary((UUID) rows.getFirst().get("id"));
    }

    /**
     * Stages upload bytes in private object storage outside the shared staff advisory lock and request transaction
     * (F-06 §4, D-01-D-02). Returns null when pre-storage validation fails so the locked transaction returns the
     * standard error without writing an unused object.
     */
    String stageUpload(Map<String, String> input) {
        if (!input.containsKey("_file")) {
            return null;
        }
        try {
            var body = mapper.readTree(input.getOrDefault("_body", "{}"));
            String mutation = body.path("mutationId").isString() ? body.get("mutationId").asString() : null;
            if (mutation == null || !UUID.fromString(mutation).toString().equalsIgnoreCase(mutation)) {
                return null;
            }
        } catch (RuntimeException invalid) {
            return null;
        }
        byte[] content = Base64.getDecoder().decode(input.get("_file"));
        if (content.length > MenuFileChecks.LIMIT) {
            return null;
        }
        UUID key = UUID.randomUUID();
        // Record the key before the external write. A failed or rejected request leaves a cleanup candidate.
        separate.executeWithoutResult(status -> jdbc.update("INSERT INTO dining_menu_file_deletion(object_key) VALUES (?)", key));
        storage.put(key.toString(), content);
        return key.toString();
    }

    /**
     * Uploads a file and starts its checks. With a menu, the file is a replacement. Without a menu, the file is for a new file menu:
     * the check starts when staff choose the file, and the file gets its menu when staff save the menu.
     */
    Object upload(UUID restaurant, Map<String, Object> menu, Map<String, String> input, StaffActor actor, UUID requestId) {
        if (menu != null) {
            DiningProblem.require(menu.get("format").equals("FILE"), "file");
            if (latest((UUID) menu.get("id"), "CHECKING", false) != null) {
                throw new DiningProblem(409, "FILE_CHECK_RUNNING", "A file check is already running.");
            }
        }
        DiningProblem.require(input.containsKey("_file"), "file");
        byte[] content = Base64.getDecoder().decode(input.get("_file"));
        if (content.length > MenuFileChecks.LIMIT) {
            throw new DiningProblem(413, "FILE_TOO_LARGE", "Use a file of 5 MB or less.");
        }
        UUID id = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        UUID key;
        if (input.containsKey("_stagedKey")) {
            key = UUID.fromString(input.get("_stagedKey"));
        } else {
            key = UUID.randomUUID();
            // Record the key before the external write. A rolled-back request leaves a cleanup candidate.
            separate.executeWithoutResult(status -> jdbc.update("INSERT INTO dining_menu_file_deletion(object_key) VALUES (?)", key));
            storage.put(key.toString(), content);
        }
        jdbc.update("""
                INSERT INTO dining_menu_file(id,restaurant_id,menu_id,object_key,status,original_name,size_bytes,sha256,actor,actor_staff_id)
                VALUES (?,?,?,?,'CHECKING',?,?,sha256(?),?,?)
                """, id, restaurant, menu == null ? null : menu.get("id"), key, originalName(input.getOrDefault("_filename", "file")), content.length, content, actor.accountId(), actor.staffId());
        jdbc.update("DELETE FROM dining_menu_file_deletion WHERE object_key=?", key);
        event("MENU_FILE_UPLOAD", id, actor.accountId(), actor.staffId(), requestId, null);
        return summary(id);
    }

    /**
     * Staff remove a ready file that they do not publish. It then no longer shows, and the cleanup deletes its object.
     * Only a passed file that is not published can be removed. Another file or a repeat has no effect.
     */
    Object dismiss(UUID id, StaffActor actor, UUID requestId) {
        if (jdbc.update("""
                UPDATE dining_menu_file f SET dismissed_at=clock_timestamp(),dismissed_by=? WHERE f.id=? AND f.status='PASSED' AND f.dismissed_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM dining_menu m WHERE m.id=f.menu_id AND m.content->>'fileId'=f.id::text)
                """, actor.accountId(), id) > 0) {
            event("MENU_FILE_DISMISS", id, actor.accountId(), actor.staffId(), requestId, null);
        }
        return summary(id);
    }

    /** The ready file that Publish changes may publish: the newest passed file after the published one, not dismissed and still stored. */
    void requireReady(UUID menu, UUID file) {
        var ready = latest(menu, "PASSED", true);
        if (ready == null || !file.toString().equals(String.valueOf(((Map<?, ?>) ready).get("id"))) || row(file).get("object_deleted_at") != null) {
            throw new DiningProblem(409, "FILE_NOT_READY", "This file is not ready to publish.");
        }
    }

    /**
     * Gives a checked file to a new file menu. The file passed the checks, has no menu, is in the same restaurant, and is not removed.
     * A file waits 60 minutes for its menu. The cleanup deletes it after 120 minutes, so a file in use is never deleted.
     */
    void attach(UUID restaurant, UUID menu, UUID file) {
        if (jdbc.update("""
                UPDATE dining_menu_file SET menu_id=? WHERE id=? AND restaurant_id=? AND menu_id IS NULL AND status='PASSED'
                  AND dismissed_at IS NULL AND object_deleted_at IS NULL AND created_at>clock_timestamp()-interval '60 minutes'
                """, menu, file, restaurant) == 0) {
            throw new DiningProblem(409, "FILE_NOT_READY", "This file is not ready to publish.");
        }
    }

    void published(UUID file, StaffActor actor, UUID requestId) {
        event("MENU_FILE_PUBLISH", file, actor.accountId(), actor.staffId(), requestId, null);
    }

    Object cancel(UUID id) {
        jdbc.update("UPDATE dining_menu_file SET status='CANCELLED',checked_at=clock_timestamp() WHERE id=? AND status='CHECKING'", id);
        return summary(id);
    }

    /**
     * A file menu is saved only with a file that passed the checks (developer decisions, 15 and 23 November 2026).
     * This deletes a file menu without a file, like a manual delete. Such a menu exists only from before 23 November 2026.
     */
    boolean discard(UUID menu, UUID actor, String staffId, UUID requestId) {
        int changed = jdbc.update("""
                UPDATE dining_menu SET deleted_at=clock_timestamp(),revision=revision+1,updated_by=?,updated_at=clock_timestamp()
                WHERE id=? AND format='FILE' AND content->>'fileId' IS NULL AND deleted_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM dining_menu_file f WHERE f.menu_id=dining_menu.id AND f.status='CHECKING')
                """, actor, menu);
        if (changed == 0) {
            return false;
        }
        jdbc.update("""
                INSERT INTO dining_menu_version(menu_id,revision,content,note,name,meal_period,deleted,actor)
                SELECT id,revision,content,note,name,meal_period,true,updated_by FROM dining_menu WHERE id=?
                """, menu);
        audit.append(new AuditEventDetails(Instant.now(), actor, staffId, "MENU_DELETE", "DINING_MENU", menu.toString(), "SUCCESS", requestId, null));
        return true;
    }

    /**
     * Removes file menus that never got a published file. Such menus exist only from before the decision of 23 November 2026.
     * The deletion is recorded for the staff member who last changed the menu.
     */
    @Scheduled(fixedDelayString = "${dining.files.discard-ms:60000}", initialDelay = 10000)
    void discardUnpublished() {
        try {
            for (var row : jdbc.queryForList("""
                    SELECT m.id,m.updated_by FROM dining_menu m WHERE m.format='FILE' AND m.content->>'fileId' IS NULL AND m.deleted_at IS NULL
                      AND m.updated_at<clock_timestamp()-interval '10 minutes'
                      AND NOT EXISTS (SELECT 1 FROM dining_menu_file f WHERE f.menu_id=m.id AND f.status='CHECKING')
                    """)) {
                UUID actor = (UUID) row.get("updated_by");
                transactions.executeWithoutResult(status -> {
                    jdbc.queryForList("SELECT id FROM dining_menu WHERE id=? FOR UPDATE", row.get("id"));
                    discard((UUID) row.get("id"), actor, access.staffId(actor), UUID.randomUUID());
                });
            }
        } catch (RuntimeException unavailable) {
            // The next run retries. No SQL arguments enter logs.
        }
    }

    StaffRouteHandler.DeferredFileBody prepareDownload(UUID id) {
        var row = row(id);
        if (!row.get("status").equals("PASSED") || row.get("object_deleted_at") != null) {
            throw new DiningProblem(404, "FILE_NOT_FOUND", "The file is not available.");
        }
        String type = (String) row.get("detected_type");
        // A file for a new menu has no menu name yet.
        String name = row.get("menu_id") == null ? "menu" : jdbc.queryForObject("SELECT name FROM dining_menu WHERE id=?", String.class, row.get("menu_id"));
        String slug = Normalizer.normalize(name, Normalizer.Form.NFKD).replaceAll("\\p{M}", "")
                .toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (slug.isEmpty()) {
            slug = "menu";
        }
        String ext = type.equals("PDF") ? "pdf" : type.equals("PNG") ? "png" : "jpg";
        var headers = Map.of("Content-Type", type.equals("PDF") ? "application/pdf" : "image/" + (type.equals("PNG") ? "png" : "jpeg"),
                "Content-Disposition", "inline; filename=\"" + slug + "." + ext + "\"", "X-Content-Type-Options", "nosniff",
                "Content-Security-Policy", "sandbox; default-src 'none'", "Cache-Control", "private, no-store");
        String objectKey = row.get("object_key").toString();
        return new StaffRouteHandler.DeferredFileBody(() -> storage.get(objectKey), headers);
    }

    public StaffRouteHandler.FileBody download(UUID id) {
        var prepared = prepareDownload(id);
        return new StaffRouteHandler.FileBody(prepared.fetch().get(), prepared.headers());
    }

    static String originalName(String name) {
        String base = name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        base = base.codePoints().filter(c -> !Character.isISOControl(c)).limit(120)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
        return base;
    }

    @Scheduled(fixedDelayString = "${dining.files.poll-ms:2000}", initialDelay = 5000)
    void poll() {
        try {
            var claimed = transactions.execute(status -> {
                var rows = jdbc.queryForList("SELECT * FROM dining_menu_file WHERE status='CHECKING' AND started_at IS NULL ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED");
                if (rows.isEmpty()) {
                    return null;
                }
                var row = rows.getFirst();
                jdbc.update("UPDATE dining_menu_file SET started_at=clock_timestamp() WHERE id=?", row.get("id"));
                return row;
            });
            if (claimed != null) {
                check(claimed);
            }
            // Recover a process that stopped after claiming a file. Never publish its late result.
            for (var row : jdbc.queryForList("SELECT * FROM dining_menu_file WHERE status='CHECKING' AND created_at<clock_timestamp()-interval '2 minutes'")) {
                finish(row, new MenuFileChecks.Result(null, null, "SCAN_UNAVAILABLE"));
            }
        } catch (RuntimeException unavailable) {
            // No content, object client errors, SQL arguments, or credentials enter logs.
            // Durable CHECKING rows are recovered on the next poll.
        }
    }

    void check(Map<String, Object> row) {
        MenuFileChecks.Result result;
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            long remaining = 120000 - (Instant.now().toEpochMilli() - ((Timestamp) row.get("created_at")).getTime());
            var future = executor.submit(() -> MenuFileChecks.check(storage.get(row.get("object_key").toString()), scanner));
            try {
                result = future.get(Math.max(1, remaining), TimeUnit.MILLISECONDS);
            } finally {
                future.cancel(true);
            }
        } catch (Exception unavailable) {
            if (unavailable instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            result = new MenuFileChecks.Result(null, null, "SCAN_UNAVAILABLE");
        } finally {
            executor.shutdownNow();
        }
        finish(row, result);
    }

    private void finish(Map<String, Object> claimed, MenuFileChecks.Result checked) {
        transactions.executeWithoutResult(status -> {
            // Match the staff writer lock order. Then lock the file before publishing.
            jdbc.queryForList("SELECT id FROM restaurant WHERE id=? FOR UPDATE", claimed.get("restaurant_id"));
            jdbc.queryForList("SELECT id FROM dining_menu WHERE id=? FOR UPDATE", claimed.get("menu_id"));
            var locked = jdbc.queryForList("SELECT * FROM dining_menu_file WHERE id=? FOR UPDATE SKIP LOCKED", claimed.get("id"));
            if (locked.isEmpty() || !locked.getFirst().get("status").equals("CHECKING")) {
                return;
            }
            var row = locked.getFirst();
            String failure = checked.failure();
            if (((Timestamp) row.get("created_at")).toInstant().plusSeconds(120).isBefore(Instant.now())) {
                failure = "SCAN_UNAVAILABLE";
            }
            if (row.get("menu_id") != null && !jdbc.queryForList("SELECT 1 FROM dining_menu WHERE id=? AND deleted_at IS NOT NULL", row.get("menu_id")).isEmpty()) {
                jdbc.update("UPDATE dining_menu_file SET status='CANCELLED',checked_at=clock_timestamp() WHERE id=?", row.get("id"));
                return;
            }
            // A passed file records whether ClamAV scanned it (D-01-D-02 contract, Decision 9).
            String scanResult = failure != null ? null : scanner.skipsMalwareScan() ? "SKIPPED" : "CLEAN";
            jdbc.update("UPDATE dining_menu_file SET status=?,failure_reason=?,detected_type=?,pages=?,scan_result=?,checked_at=clock_timestamp() WHERE id=?",
                    failure == null ? "PASSED" : "FAILED", failure, checked.type(), checked.pages(), scanResult, row.get("id"));
            // A passed file only becomes ready. Staff publish it with Save to library or Publish changes (developer decision, 23 November 2026).
            if (failure != null) {
                event("MENU_FILE_REJECT", (UUID) row.get("id"), (UUID) row.get("actor"), (String) row.get("actor_staff_id"), UUID.randomUUID(), failure);
            }
        });
    }

    @Scheduled(fixedDelay = 900000, initialDelay = 900000)
    void cleanup() {
        transactions.executeWithoutResult(status -> {
            jdbc.queryForList("SELECT pg_advisory_xact_lock(6006,9)");
            jdbc.update("""
                    INSERT INTO dining_menu_file_deletion(object_key)
                    SELECT object_key FROM dining_menu_file f WHERE object_deleted_at IS NULL
                      AND (status IN ('FAILED','CANCELLED') OR (status='CHECKING' AND COALESCE(started_at,created_at)<clock_timestamp()-interval '60 minutes')
                        OR (status='PASSED' AND (dismissed_at IS NOT NULL OR EXISTS (SELECT 1 FROM dining_menu_file n WHERE n.menu_id=f.menu_id AND n.status='PASSED' AND n.created_at>f.created_at)
                          OR (menu_id IS NULL AND created_at<clock_timestamp()-interval '120 minutes'))))
                      AND NOT EXISTS (SELECT 1 FROM dining_menu_version v WHERE v.content->>'fileId'=f.id::text)
                    ON CONFLICT DO NOTHING
                    """);
            var candidates = jdbc.queryForList("""
                    SELECT d.* FROM dining_menu_file_deletion d
                    LEFT JOIN dining_menu_file f ON f.object_key=d.object_key
                    WHERE (d.reset_confirmed OR f.id IS NOT NULL OR d.created_at<clock_timestamp()-interval '60 minutes')
                    ORDER BY d.created_at FOR UPDATE OF d SKIP LOCKED
                    """);
            for (var row : candidates) {
                UUID key = (UUID) row.get("object_key");
                // A live upload can acquire its reference after candidate creation.
                if (!jdbc.queryForList("SELECT 1 FROM dining_menu_version v JOIN dining_menu_file f ON v.content->>'fileId'=f.id::text WHERE f.object_key=?", key).isEmpty()) {
                    jdbc.update("DELETE FROM dining_menu_file_deletion WHERE object_key=?", key);
                    continue;
                }
                try {
                    storage.delete(key.toString());
                    jdbc.update("UPDATE dining_menu_file SET object_deleted_at=clock_timestamp(),status=CASE WHEN status='CHECKING' THEN 'CANCELLED' ELSE status END WHERE object_key=?", key);
                    jdbc.update("DELETE FROM dining_menu_file_deletion WHERE object_key=?", key);
                } catch (RuntimeException unavailable) {
                    // Store an error category, never a storage exception that can contain credentials.
                    jdbc.update("UPDATE dining_menu_file_deletion SET attempts=attempts+1,last_error='OBJECT_DELETE_UNAVAILABLE' WHERE object_key=?", key);
                }
            }
        });
    }

    private void event(String action, UUID file, UUID actor, String staffId, UUID request, String failure) {
        audit.append(new AuditEventDetails(Instant.now(), actor, staffId, action, "DINING_MENU_FILE", file.toString(),
                failure == null ? "SUCCESS" : "FAILURE", request, failure));
    }
}
