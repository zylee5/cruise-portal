package com.cruiseportal.dining.menu;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** SQL for menu files and object deletion retry records (D-01-D-02). */
@Repository
class MenuFileRepository {
    record MenuFileRow(UUID id, UUID restaurantId, UUID menuId, UUID objectKey, String status, String failureReason,
            String detectedType, long sizeBytes, Integer pages, String originalName, UUID actor, String actorStaffId,
            Instant createdAt, Instant startedAt, Instant checkedAt, Instant dismissedAt, UUID dismissedBy,
            Instant objectDeletedAt, String scanResult) {}

    record StaleMenuRow(UUID id, UUID updatedBy) {}

    private final JdbcTemplate jdbc;

    MenuFileRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<MenuFileRow> findById(UUID id) {
        return jdbc.query("SELECT * FROM dining_menu_file WHERE id=?", MenuFileRepository::fileRow, id)
                .stream().findFirst();
    }

    Optional<MenuFileRow> findLatestForMenu(UUID menuId, String status, boolean afterPublished) {
        String sql = "SELECT f.* FROM dining_menu_file f WHERE f.menu_id=? AND f.status=?"
                + (afterPublished
                        ? " AND f.created_at>COALESCE((SELECT p.created_at FROM dining_menu_file p"
                                + " JOIN dining_menu m ON m.id=p.menu_id WHERE m.id=f.menu_id"
                                + " AND m.content->>'fileId'=p.id::text),'-infinity'::timestamptz)"
                        : "")
                + " ORDER BY f.created_at DESC,f.id DESC LIMIT 1";
        return jdbc.query(sql, MenuFileRepository::fileRow, menuId, status).stream().findFirst();
    }

    Optional<String> findMenuName(UUID menuId) {
        return jdbc.query("SELECT name FROM dining_menu WHERE id=?", (rs, n) -> rs.getString(1), menuId)
                .stream().findFirst();
    }

    void insertDeletionCandidate(UUID objectKey) {
        jdbc.update("INSERT INTO dining_menu_file_deletion(object_key) VALUES (?)", objectKey);
    }

    void confirmImmediateDeletion(UUID objectKey) {
        jdbc.update("UPDATE dining_menu_file_deletion SET reset_confirmed=true WHERE object_key=?", objectKey);
    }

    void deleteDeletionCandidate(UUID objectKey) {
        jdbc.update("DELETE FROM dining_menu_file_deletion WHERE object_key=?", objectKey);
    }

    boolean hasUnattachedChecking(UUID restaurantId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM dining_menu_file
                    WHERE restaurant_id=? AND menu_id IS NULL AND status='CHECKING')
                """, Boolean.class, restaurantId));
    }

    int countUnattachedPassed(UUID restaurantId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM dining_menu_file
                WHERE restaurant_id=? AND menu_id IS NULL AND status='PASSED'
                  AND dismissed_at IS NULL AND object_deleted_at IS NULL
                """, Integer.class, restaurantId);
    }

    UUID insertFile(UUID restaurantId, UUID menuId, UUID objectKey, String originalName, byte[] content,
            UUID actorAccountId, String actorStaffId) {
        UUID id = jdbc.queryForObject("SELECT uuidv7()", UUID.class);
        jdbc.update("""
                INSERT INTO dining_menu_file(id,restaurant_id,menu_id,object_key,status,original_name,size_bytes,sha256,actor,actor_staff_id)
                VALUES (?,?,?,?,'CHECKING',?,?,sha256(?),?,?)
                """, id, restaurantId, menuId, objectKey, originalName, content.length, content, actorAccountId, actorStaffId);
        return id;
    }

    int dismiss(UUID id, UUID actorAccountId) {
        return jdbc.update("""
                UPDATE dining_menu_file f SET dismissed_at=clock_timestamp(),dismissed_by=?
                WHERE f.id=? AND f.status='PASSED' AND f.dismissed_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM dining_menu m WHERE m.id=f.menu_id AND m.content->>'fileId'=f.id::text)
                """, actorAccountId, id);
    }

    int attach(UUID restaurantId, UUID menuId, UUID fileId) {
        return jdbc.update("""
                UPDATE dining_menu_file SET menu_id=? WHERE id=? AND restaurant_id=? AND menu_id IS NULL AND status='PASSED'
                  AND dismissed_at IS NULL AND object_deleted_at IS NULL AND created_at>clock_timestamp()-interval '60 minutes'
                """, menuId, fileId, restaurantId);
    }

    void cancel(UUID id) {
        jdbc.update("UPDATE dining_menu_file SET status='CANCELLED',checked_at=clock_timestamp() WHERE id=? AND status='CHECKING'", id);
    }

    Optional<MenuFileRow> claimNextChecking(UUID lastRestaurantId) {
        List<MenuFileRow> rows;
        if (lastRestaurantId == null) {
            rows = jdbc.query("""
                    SELECT * FROM dining_menu_file WHERE status='CHECKING' AND started_at IS NULL
                    ORDER BY created_at ASC, id ASC LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, MenuFileRepository::fileRow);
        } else {
            rows = jdbc.query("""
                    SELECT * FROM dining_menu_file WHERE status='CHECKING' AND started_at IS NULL
                    ORDER BY CASE
                            WHEN restaurant_id > ? THEN 0
                            WHEN restaurant_id < ? THEN 1
                            ELSE 2
                        END,
                        restaurant_id ASC,
                        created_at ASC,
                        id ASC
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, MenuFileRepository::fileRow, lastRestaurantId, lastRestaurantId);
        }
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        var row = rows.getFirst();
        jdbc.update("UPDATE dining_menu_file SET started_at=clock_timestamp() WHERE id=?", row.id());
        return Optional.of(row);
    }

    List<MenuFileRow> findTimedOutChecking() {
        return jdbc.query("SELECT * FROM dining_menu_file WHERE status='CHECKING' AND created_at<clock_timestamp()-interval '2 minutes'",
                MenuFileRepository::fileRow);
    }

    void lockRestaurant(UUID restaurantId) {
        jdbc.queryForList("SELECT id FROM restaurant WHERE id=? FOR UPDATE", restaurantId);
    }

    void lockMenu(UUID menuId) {
        jdbc.queryForList("SELECT id FROM dining_menu WHERE id=? FOR UPDATE", menuId);
    }

    Optional<MenuFileRow> lockFileSkipLocked(UUID fileId) {
        return jdbc.query("SELECT * FROM dining_menu_file WHERE id=? FOR UPDATE SKIP LOCKED",
                MenuFileRepository::fileRow, fileId).stream().findFirst();
    }

    boolean isMenuDeleted(UUID menuId) {
        return !jdbc.queryForList("SELECT 1 FROM dining_menu WHERE id=? AND deleted_at IS NOT NULL", menuId).isEmpty();
    }

    void markCancelled(UUID fileId) {
        jdbc.update("UPDATE dining_menu_file SET status='CANCELLED',checked_at=clock_timestamp() WHERE id=?", fileId);
    }

    void markChecked(UUID fileId, String status, String failureReason, String detectedType, Integer pages, String scanResult) {
        jdbc.update("""
                UPDATE dining_menu_file SET status=?,failure_reason=?,detected_type=?,pages=?,scan_result=?,checked_at=clock_timestamp()
                WHERE id=?
                """, status, failureReason, detectedType, pages, scanResult, fileId);
    }

    List<StaleMenuRow> findStaleUnpublishedMenus() {
        return jdbc.query("""
                SELECT m.id,m.updated_by FROM dining_menu m WHERE m.format='FILE' AND m.content->>'fileId' IS NULL AND m.deleted_at IS NULL
                  AND m.updated_at<clock_timestamp()-interval '10 minutes'
                  AND NOT EXISTS (SELECT 1 FROM dining_menu_file f WHERE f.menu_id=m.id AND f.status='CHECKING')
                """, (rs, n) -> new StaleMenuRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)));
    }

    boolean discardUnpublishedMenu(UUID menuId, UUID actorAccountId) {
        int changed = jdbc.update("""
                UPDATE dining_menu SET deleted_at=clock_timestamp(),revision=revision+1,updated_by=?,updated_at=clock_timestamp()
                WHERE id=? AND format='FILE' AND content->>'fileId' IS NULL AND deleted_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM dining_menu_file f WHERE f.menu_id=dining_menu.id AND f.status='CHECKING')
                """, actorAccountId, menuId);
        if (changed == 0) {
            return false;
        }
        jdbc.update("""
                INSERT INTO dining_menu_version(menu_id,revision,content,note,name,meal_period,deleted,actor)
                SELECT id,revision,content,note,name,meal_period,true,updated_by FROM dining_menu WHERE id=?
                """, menuId);
        return true;
    }

    void lockCleanup() {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(6006,9)");
    }

    void enqueueCleanupDeletions() {
        jdbc.update("""
                INSERT INTO dining_menu_file_deletion(object_key)
                SELECT object_key FROM dining_menu_file f WHERE object_deleted_at IS NULL
                  AND (status IN ('FAILED','CANCELLED')
                    OR (status='CHECKING' AND COALESCE(started_at,created_at)<clock_timestamp()-interval '60 minutes')
                    OR (status='PASSED' AND (dismissed_at IS NOT NULL
                      OR EXISTS (SELECT 1 FROM dining_menu_file n WHERE n.menu_id=f.menu_id AND n.status='PASSED' AND n.created_at>f.created_at)
                      OR (menu_id IS NULL AND created_at<clock_timestamp()-interval '120 minutes'))))
                  AND NOT EXISTS (SELECT 1 FROM dining_menu_version v WHERE v.content->>'fileId'=f.id::text)
                ON CONFLICT DO NOTHING
                """);
    }

    List<UUID> findCleanupCandidateKeys() {
        return jdbc.query("""
                SELECT d.object_key FROM dining_menu_file_deletion d
                LEFT JOIN dining_menu_file f ON f.object_key=d.object_key
                WHERE (d.reset_confirmed OR f.id IS NOT NULL OR d.created_at<clock_timestamp()-interval '60 minutes')
                ORDER BY d.created_at FOR UPDATE OF d SKIP LOCKED
                """, (rs, n) -> rs.getObject(1, UUID.class));
    }

    boolean isObjectReferencedByVersion(UUID objectKey) {
        return !jdbc.queryForList("""
                SELECT 1 FROM dining_menu_version v JOIN dining_menu_file f ON v.content->>'fileId'=f.id::text
                WHERE f.object_key=?
                """, objectKey).isEmpty();
    }

    void markObjectDeleted(UUID objectKey) {
        jdbc.update("""
                UPDATE dining_menu_file SET object_deleted_at=clock_timestamp(),
                    status=CASE WHEN status='CHECKING' THEN 'CANCELLED' ELSE status END
                WHERE object_key=?
                """, objectKey);
        deleteDeletionCandidate(objectKey);
    }

    void recordDeletionError(UUID objectKey) {
        jdbc.update("UPDATE dining_menu_file_deletion SET attempts=attempts+1,last_error='OBJECT_DELETE_UNAVAILABLE' WHERE object_key=?", objectKey);
    }

    private static MenuFileRow fileRow(ResultSet rs, int row) throws SQLException {
        return new MenuFileRow(
                rs.getObject("id", UUID.class),
                rs.getObject("restaurant_id", UUID.class),
                rs.getObject("menu_id", UUID.class),
                rs.getObject("object_key", UUID.class),
                rs.getString("status"),
                rs.getString("failure_reason"),
                rs.getString("detected_type"),
                rs.getLong("size_bytes"),
                rs.getObject("pages", Integer.class),
                rs.getString("original_name"),
                rs.getObject("actor", UUID.class),
                rs.getString("actor_staff_id"),
                instant(rs.getTimestamp("created_at")),
                instant(rs.getTimestamp("started_at")),
                instant(rs.getTimestamp("checked_at")),
                instant(rs.getTimestamp("dismissed_at")),
                rs.getObject("dismissed_by", UUID.class),
                instant(rs.getTimestamp("object_deleted_at")),
                rs.getString("scan_result"));
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }
}
