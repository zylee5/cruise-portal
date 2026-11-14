package com.cruiseportal.dining;

import static com.cruiseportal.dining.MenuContent.map;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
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
class MenuFiles {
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
                SELECT f.id FROM dining_menu_file f WHERE f.menu_id=? AND f.status=?
                """ + (afterPublished ? " AND f.created_at>COALESCE((SELECT p.created_at FROM dining_menu_file p JOIN dining_menu m ON m.id=p.menu_id WHERE m.id=f.menu_id AND m.content->>'fileId'=p.id::text),'-infinity'::timestamptz)" : "")
                + " ORDER BY f.created_at DESC,f.id DESC LIMIT 1", menu, status);
        return rows.isEmpty() ? null : summary((UUID) rows.getFirst().get("id"));
    }

    Object upload(Map<String, Object> menu, Map<String, String> input, StaffActor actor, UUID requestId) {
        DiningProblem.require(menu.get("format").equals("FILE"), "file");
        if (latest((UUID) menu.get("id"), "CHECKING", false) != null) {
            throw new DiningProblem(409, "FILE_CHECK_RUNNING", "A file check is already running.");
        }
        DiningProblem.require(input.containsKey("_file"), "file");
        byte[] content = Base64.getDecoder().decode(input.get("_file"));
        if (content.length > MenuFileChecks.LIMIT) {
            throw new DiningProblem(413, "FILE_TOO_LARGE", "Use a file of 5 MB or less.");
        }
        UUID id = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        UUID key = UUID.randomUUID();
        // Record the key before the external write. A rolled-back request leaves a cleanup candidate.
        separate.executeWithoutResult(status -> jdbc.update("INSERT INTO dining_menu_file_deletion(object_key) VALUES (?)", key));
        storage.put(key.toString(), content);
        jdbc.update("""
                INSERT INTO dining_menu_file(id,restaurant_id,menu_id,object_key,status,original_name,size_bytes,sha256,actor,actor_staff_id)
                VALUES (?,?,?,?,'CHECKING',?,?,sha256(?),?,?)
                """, id, menu.get("restaurant_id"), menu.get("id"), key, originalName(input.getOrDefault("_filename", "file")), content.length, content, actor.accountId(), actor.staffId());
        jdbc.update("DELETE FROM dining_menu_file_deletion WHERE object_key=?", key);
        event("MENU_FILE_UPLOAD", id, actor.accountId(), actor.staffId(), requestId, null);
        return summary(id);
    }

    Object cancel(UUID id) {
        jdbc.update("UPDATE dining_menu_file SET status='CANCELLED',checked_at=clock_timestamp() WHERE id=? AND status='CHECKING'", id);
        return summary(id);
    }

    StaffRouteHandler.FileBody download(UUID id) {
        var row = row(id);
        if (!row.get("status").equals("PASSED") || row.get("object_deleted_at") != null) {
            throw new DiningProblem(404, "FILE_NOT_FOUND", "The file is not available.");
        }
        String type = (String) row.get("detected_type");
        String name = jdbc.queryForObject("SELECT name FROM dining_menu WHERE id=?", String.class, row.get("menu_id"));
        String slug = Normalizer.normalize(name, Normalizer.Form.NFKD).replaceAll("\\p{M}", "")
                .toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (slug.isEmpty()) {
            slug = "menu";
        }
        String ext = type.equals("PDF") ? "pdf" : type.equals("PNG") ? "png" : "jpg";
        var headers = Map.of("Content-Type", type.equals("PDF") ? "application/pdf" : "image/" + (type.equals("PNG") ? "png" : "jpeg"),
                "Content-Disposition", "inline; filename=\"" + slug + "." + ext + "\"", "X-Content-Type-Options", "nosniff",
                "Content-Security-Policy", "sandbox; default-src 'none'", "Cache-Control", "private, no-store");
        return new StaffRouteHandler.FileBody(storage.get(row.get("object_key").toString()), headers);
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
            if (!jdbc.queryForList("SELECT 1 FROM dining_menu WHERE id=? AND deleted_at IS NOT NULL", row.get("menu_id")).isEmpty()) {
                jdbc.update("UPDATE dining_menu_file SET status='CANCELLED',checked_at=clock_timestamp() WHERE id=?", row.get("id"));
                return;
            }
            jdbc.update("UPDATE dining_menu_file SET status=?,failure_reason=?,detected_type=?,pages=?,checked_at=clock_timestamp() WHERE id=?",
                    failure == null ? "PASSED" : "FAILED", failure, checked.type(), checked.pages(), row.get("id"));
            if (failure == null) {
                jdbc.update("UPDATE dining_menu SET content=jsonb_build_object('fileId',?::text),revision=revision+1,updated_at=clock_timestamp(),updated_by=? WHERE id=?",
                        row.get("id"), row.get("actor"), row.get("menu_id"));
                jdbc.update("""
                        INSERT INTO dining_menu_version(menu_id,revision,content,note,name,meal_period,deleted,actor)
                        SELECT id,revision,content,note,name,meal_period,false,updated_by FROM dining_menu WHERE id=?
                        """, row.get("menu_id"));
            }
            event(failure == null ? "MENU_FILE_PUBLISH" : "MENU_FILE_REJECT", (UUID) row.get("id"), (UUID) row.get("actor"), (String) row.get("actor_staff_id"), UUID.randomUUID(), failure);
        });
    }

    @Scheduled(fixedDelay = 900000, initialDelay = 900000)
    void cleanup() {
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    INSERT INTO dining_menu_file_deletion(object_key)
                    SELECT object_key FROM dining_menu_file f WHERE object_deleted_at IS NULL
                      AND (status IN ('FAILED','CANCELLED') OR (status='CHECKING' AND COALESCE(started_at,created_at)<clock_timestamp()-interval '60 minutes'))
                      AND NOT EXISTS (SELECT 1 FROM dining_menu_version v WHERE v.content->>'fileId'=f.id::text)
                    ON CONFLICT DO NOTHING
                    """);
            var candidates = jdbc.queryForList("""
                    SELECT d.* FROM dining_menu_file_deletion d
                    LEFT JOIN dining_menu_file f ON f.object_key=d.object_key
                    WHERE (f.id IS NOT NULL OR d.created_at<clock_timestamp()-interval '60 minutes')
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
