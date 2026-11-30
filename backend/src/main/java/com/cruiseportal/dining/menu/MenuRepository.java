package com.cruiseportal.dining.menu;

import com.cruiseportal.dining.session.DiningSession;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

/** SQL for library menus, permanent menus, menu plans, session menus, and menu mutation receipts (D-01-D-02). */
@Repository
class MenuRepository {
    record MenuRow(UUID id, UUID restaurantId, String name, String mealPeriod, String format, String contentJson,
            String note, long revision, Instant deletedAt, UUID updatedBy, Instant updatedAt) {}

    record ResolvedMenuRow(String name, String contentJson, String note) {}

    record PlanEntryRow(UUID restaurantId, UUID voyageId, LocalDate planDate, String mealPeriod) {}

    record AffectedSessionRow(UUID sessionId, LocalDate sessionDate, String localStart, String localEnd) {}

    record PermanentMenuRow(String contentJson, long revision, Instant updatedAt, UUID updatedBy) {}

    record PlanRow(UUID menuId, String note, long revision) {}

    record SessionCellChangeRow(String mode, UUID menuId, boolean hasNote, String menuName) {}

    record SessionMenuRow(String mode, UUID menuId, String changesJson, String note, long revision) {}

    record Receipt(String operation, byte[] digest, UUID restaurantId, int status, String body) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    MenuRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    UUID nextUuid() {
        return jdbc.queryForObject("SELECT uuidv7()", UUID.class);
    }

    void lockReceipt(UUID actorAccountId, UUID mutationId) {
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", Object.class,
                actorAccountId + ":" + mutationId);
    }

    Optional<Receipt> findReceipt(UUID actorAccountId, UUID mutationId) {
        return jdbc.query("""
                SELECT operation,payload_digest,restaurant_id,result_status,result_body FROM dining_mutation_receipt
                WHERE actor_account_id=? AND client_request_id=?
                """, (rs, n) -> new Receipt(rs.getString(1), rs.getBytes(2), rs.getObject(3, UUID.class),
                rs.getInt(4), rs.getString(5)), actorAccountId, mutationId).stream().findFirst();
    }

    void saveReceipt(UUID actorAccountId, UUID mutationId, String operation, byte[] digest, UUID restaurantId,
            int status, String body) {
        jdbc.update("""
                INSERT INTO dining_mutation_receipt(actor_account_id,client_request_id,operation,payload_digest,
                    restaurant_id,result_status,result_body)
                VALUES (?,?,?,?,?,?,?::jsonb)
                """, actorAccountId, mutationId, operation, digest, restaurantId, status, body);
    }

    byte[] jsonDigest(Map<String, Object> body) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object('body', ?::jsonb, 'upload', NULL::text, 'name', NULL::text)::text,
                    'UTF8'))
                """, byte[].class, mapper.writeValueAsString(body));
    }

    byte[] uploadDigest(UUID mutationId, byte[] content, String filename) {
        String encoded = Base64.getEncoder().encodeToString(content);
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'body', jsonb_build_object('mutationId', ?::text),
                        'upload', ?::text,
                        'name', ?::text
                    )::text,
                    'UTF8'))
                """, byte[].class, mutationId.toString(), encoded, filename);
    }

    byte[] mutationOnlyDigest(UUID mutationId) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'body', jsonb_build_object('mutationId', ?::text),
                        'upload', NULL::text,
                        'name', NULL::text
                    )::text,
                    'UTF8'))
                """, byte[].class, mutationId.toString());
    }

    byte[] deleteMenuDigest(UUID mutationId, Long expectedRevision) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", mutationId.toString());
        if (expectedRevision != null) {
            body.put("expectedRevision", expectedRevision);
        }
        return jsonDigest(body);
    }

    Optional<MenuRow> findMenuById(UUID id, boolean includeDeleted) {
        return jdbc.query("SELECT * FROM dining_menu WHERE id=?" + (includeDeleted ? "" : " AND deleted_at IS NULL"),
                MenuRepository::menuRow, id).stream().findFirst();
    }

    List<UUID> findPublishedLibraryIds(UUID restaurantId) {
        return jdbc.query("""
                SELECT id FROM dining_menu WHERE restaurant_id=? AND deleted_at IS NULL
                  AND NOT (format='FILE' AND content->>'fileId' IS NULL)
                ORDER BY lower(name),id
                """, (rs, n) -> rs.getObject(1, UUID.class), restaurantId);
    }

    boolean existsActiveMenuWithName(UUID restaurantId, String name, UUID excludeId) {
        return !jdbc.queryForList("""
                SELECT 1 FROM dining_menu WHERE restaurant_id=? AND lower(name)=lower(?) AND id<>? AND deleted_at IS NULL
                """, restaurantId, name, excludeId).isEmpty();
    }

    void insertMenu(UUID id, UUID restaurantId, String name, String mealPeriod, String format, String contentJson,
            String note, UUID updatedBy) {
        jdbc.update("""
                INSERT INTO dining_menu(id,restaurant_id,name,meal_period,format,content,note,updated_by)
                VALUES (?,?,?,?,?,?::jsonb,?,?)
                """, id, restaurantId, name, mealPeriod, format, contentJson, note, updatedBy);
    }

    void updateMenu(UUID id, String name, String mealPeriod, String contentJson, String note, UUID updatedBy) {
        jdbc.update("""
                UPDATE dining_menu SET name=?,meal_period=?,content=?::jsonb,note=?,revision=revision+1,
                    updated_by=?,updated_at=clock_timestamp()
                WHERE id=?
                """, name, mealPeriod, contentJson, note, updatedBy, id);
    }

    void softDeleteMenu(UUID id, UUID updatedBy) {
        jdbc.update("""
                UPDATE dining_menu SET deleted_at=clock_timestamp(),revision=revision+1,updated_by=?,updated_at=clock_timestamp()
                WHERE id=?
                """, updatedBy, id);
    }

    void insertMenuVersion(UUID id) {
        jdbc.update("""
                INSERT INTO dining_menu_version(menu_id,revision,content,note,name,meal_period,deleted,actor)
                SELECT id,revision,content,note,name,meal_period,deleted_at IS NOT NULL,updated_by FROM dining_menu WHERE id=?
                """, id);
    }

    Optional<ResolvedMenuRow> findResolvedMenu(UUID menuId, Instant cutoff) {
        if (cutoff == null) {
            return jdbc.query("SELECT name,content::text,note FROM dining_menu WHERE id=?",
                    (rs, n) -> new ResolvedMenuRow(rs.getString(1), rs.getString(2), rs.getString(3)), menuId)
                    .stream().findFirst();
        }
        return jdbc.query("""
                SELECT name,content::text,note FROM dining_menu_version
                WHERE menu_id=? AND created_at<=? ORDER BY created_at DESC,revision DESC LIMIT 1
                """, (rs, n) -> new ResolvedMenuRow(rs.getString(1), rs.getString(2), rs.getString(3)),
                menuId, Timestamp.from(cutoff)).stream().findFirst();
    }

    List<PlanEntryRow> findPlanEntriesForMenu(UUID menuId) {
        return jdbc.query("SELECT restaurant_id,voyage_id,plan_date,meal_period FROM dining_menu_plan WHERE menu_id=? ORDER BY plan_date,meal_period,voyage_id",
                (rs, n) -> new PlanEntryRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getDate(3).toLocalDate(), rs.getString(4)), menuId);
    }

    boolean hasAnyPlanEntryForMenu(UUID menuId) {
        return !jdbc.queryForList("SELECT 1 FROM dining_menu_plan WHERE menu_id=? LIMIT 1", menuId).isEmpty();
    }

    boolean isDifferentMenuInUse(UUID menuId, boolean futureOnly) {
        return !jdbc.queryForList("""
                SELECT 1 FROM dining_session_menu m JOIN dining_session s ON s.id=m.session_id
                WHERE m.menu_id=?""" + (futureOnly ? " AND s.ends_at>clock_timestamp()" : "") + " LIMIT 1", menuId)
                .isEmpty();
    }

    List<AffectedSessionRow> findAffectedSessions(UUID menuId) {
        return jdbc.query("""
                SELECT DISTINCT s.id,s.session_date,s.local_start,s.local_end FROM dining_session s
                JOIN dining_session_menu sm ON sm.session_id=s.id
                LEFT JOIN dining_menu_plan p ON p.restaurant_id=s.restaurant_id AND p.voyage_id=s.voyage_id
                  AND p.plan_date=s.session_date AND p.meal_period=s.meal_period
                WHERE s.ends_at>clock_timestamp() AND (sm.mode IN ('CHANGED','DIFFERENT') OR sm.note IS NOT NULL)
                  AND (p.menu_id=? OR sm.menu_id=?)
                ORDER BY s.session_date,s.local_start,s.id
                """, (rs, n) -> new AffectedSessionRow(
                rs.getObject(1, UUID.class),
                rs.getDate(2).toLocalDate(),
                rs.getTime(3).toString().substring(0, 5),
                rs.getTime(4).toString().substring(0, 5)), menuId, menuId);
    }

    Optional<PermanentMenuRow> findPermanentMenu(UUID restaurantId) {
        return jdbc.query("SELECT content::text,revision,updated_at,updated_by FROM dining_permanent_menu WHERE restaurant_id=?",
                (rs, n) -> new PermanentMenuRow(rs.getString(1), rs.getLong(2),
                        rs.getTimestamp(3).toInstant(), rs.getObject(4, UUID.class)), restaurantId)
                .stream().findFirst();
    }

    Optional<String> findPermanentContentJson(UUID restaurantId, Instant cutoff) {
        if (cutoff == null) {
            return jdbc.query("SELECT content::text FROM dining_permanent_menu WHERE restaurant_id=?",
                    (rs, n) -> rs.getString(1), restaurantId).stream().findFirst();
        }
        return jdbc.query("""
                SELECT content::text FROM dining_permanent_menu_version
                WHERE restaurant_id=? AND created_at<=? ORDER BY created_at DESC,revision DESC LIMIT 1
                """, (rs, n) -> rs.getString(1), restaurantId, Timestamp.from(cutoff)).stream().findFirst();
    }

    void upsertPermanentMenu(UUID restaurantId, String contentJson, UUID updatedBy) {
        jdbc.update("""
                INSERT INTO dining_permanent_menu(restaurant_id,content,revision,updated_by) VALUES (?,?::jsonb,1,?)
                ON CONFLICT(restaurant_id) DO UPDATE SET content=excluded.content,revision=dining_permanent_menu.revision+1,
                  updated_by=excluded.updated_by,updated_at=clock_timestamp()
                """, restaurantId, contentJson, updatedBy);
    }

    void insertPermanentMenuVersion(UUID restaurantId) {
        jdbc.update("""
                INSERT INTO dining_permanent_menu_version(restaurant_id,revision,content,actor)
                SELECT restaurant_id,revision,content,updated_by FROM dining_permanent_menu WHERE restaurant_id=?
                """, restaurantId);
    }

    Optional<Instant> findLatestSessionEnd(UUID restaurantId, UUID voyageId, LocalDate date, String mealPeriod) {
        Timestamp latest = jdbc.queryForObject("""
                SELECT max(ends_at) FROM dining_session
                WHERE restaurant_id=? AND voyage_id=? AND session_date=? AND meal_period=?
                """, Timestamp.class, restaurantId, voyageId, date, mealPeriod);
        return Optional.ofNullable(latest).map(Timestamp::toInstant);
    }

    Optional<PlanRow> findPlanRow(UUID restaurantId, UUID voyageId, LocalDate date, String mealPeriod, Instant cutoff) {
        if (cutoff == null) {
            return jdbc.query("""
                    SELECT menu_id,note,revision FROM dining_menu_plan
                    WHERE restaurant_id=? AND voyage_id=? AND plan_date=? AND meal_period=?
                    """, (rs, n) -> new PlanRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)),
                    restaurantId, voyageId, date, mealPeriod).stream().findFirst();
        }
        return jdbc.query("""
                SELECT menu_id,note,revision FROM dining_menu_plan_history
                WHERE restaurant_id=? AND voyage_id=? AND plan_date=? AND meal_period=? AND created_at<=?
                ORDER BY created_at DESC,revision DESC LIMIT 1
                """, (rs, n) -> new PlanRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3)),
                restaurantId, voyageId, date, mealPeriod, Timestamp.from(cutoff)).stream().findFirst();
    }

    int upsertPlanCell(UUID restaurantId, UUID voyageId, LocalDate date, String mealPeriod, UUID menuId, String note,
            UUID updatedBy, long expectedRowRevision) {
        return jdbc.update("""
                INSERT INTO dining_menu_plan(restaurant_id,voyage_id,plan_date,meal_period,menu_id,note,revision,updated_by)
                VALUES (?,?,?,?,?,?,1,?) ON CONFLICT(restaurant_id,voyage_id,plan_date,meal_period)
                DO UPDATE SET menu_id=excluded.menu_id,note=excluded.note,revision=dining_menu_plan.revision+1,
                  updated_by=excluded.updated_by,updated_at=clock_timestamp()
                WHERE dining_menu_plan.revision=?
                """, restaurantId, voyageId, date, mealPeriod, menuId, note, updatedBy, expectedRowRevision);
    }

    void insertPlanHistory(UUID restaurantId, UUID voyageId, LocalDate date, String mealPeriod,
            UUID earlierMenuId, String earlierNote) {
        jdbc.update("""
                INSERT INTO dining_menu_plan_history(restaurant_id,voyage_id,plan_date,meal_period,revision,
                    earlier_menu_id,earlier_note,menu_id,note,actor)
                SELECT restaurant_id,voyage_id,plan_date,meal_period,revision,?,?,menu_id,note,updated_by
                FROM dining_menu_plan
                WHERE restaurant_id=? AND voyage_id=? AND plan_date=? AND meal_period=?
                """, earlierMenuId, earlierNote, restaurantId, voyageId, date, mealPeriod);
    }

    List<DiningSession> findMealSessions(UUID restaurantId, UUID voyageId, LocalDate date, String mealPeriod) {
        return jdbc.query("""
                SELECT * FROM dining_session
                WHERE restaurant_id=? AND voyage_id=? AND session_date=? AND meal_period=?
                ORDER BY local_start
                """, DiningSession::read, restaurantId, voyageId, date, mealPeriod);
    }

    Optional<SessionCellChangeRow> findSessionMenuSummaryForCell(UUID sessionId) {
        return jdbc.query("""
                SELECT m.mode,m.menu_id,m.note IS NOT NULL AS has_note,d.name AS menu_name
                FROM dining_session_menu m LEFT JOIN dining_menu d ON d.id=m.menu_id
                WHERE m.session_id=? AND (m.mode<>'PLANNED' OR m.note IS NOT NULL)
                """, (rs, n) -> new SessionCellChangeRow(
                rs.getString(1), rs.getObject(2, UUID.class), rs.getBoolean(3),
                "DIFFERENT".equals(rs.getString(1)) ? rs.getString(4) : null), sessionId)
                .stream().findFirst();
    }

    List<DiningSession> findChangedSessions(UUID restaurantId, UUID voyageId, LocalDate date, String mealPeriod) {
        return jdbc.query("""
                SELECT s.* FROM dining_session s JOIN dining_session_menu m ON m.session_id=s.id
                WHERE s.restaurant_id=? AND s.voyage_id=? AND s.session_date=? AND s.meal_period=? AND m.mode='CHANGED'
                ORDER BY s.local_start
                """, DiningSession::read, restaurantId, voyageId, date, mealPeriod);
    }

    List<DiningSession> findSameMenuSessions(UUID restaurantId, UUID voyageId, LocalDate date, String mealPeriod, UUID menuId) {
        if (menuId == null) {
            return List.of();
        }
        return jdbc.query("""
                SELECT s.* FROM dining_session s JOIN dining_session_menu m ON m.session_id=s.id
                WHERE s.restaurant_id=? AND s.voyage_id=? AND s.session_date=? AND s.meal_period=?
                  AND m.mode='DIFFERENT' AND m.menu_id=?
                ORDER BY s.local_start
                """, DiningSession::read, restaurantId, voyageId, date, mealPeriod, menuId);
    }

    void resetSessionMenuToPlanned(UUID sessionId, UUID updatedBy) {
        jdbc.update("""
                UPDATE dining_session_menu SET mode='PLANNED',menu_id=NULL,changes='[]'::jsonb,
                    revision=revision+1,updated_by=?,updated_at=clock_timestamp()
                WHERE session_id=? AND mode IN ('CHANGED','DIFFERENT')
                """, updatedBy, sessionId);
    }

    Optional<SessionMenuRow> findSessionMenuState(UUID sessionId, Instant cutoff) {
        if (cutoff == null) {
            return jdbc.query("SELECT mode,menu_id,changes::text,note,revision FROM dining_session_menu WHERE session_id=?",
                    (rs, n) -> new SessionMenuRow(rs.getString(1), rs.getObject(2, UUID.class),
                            rs.getString(3), rs.getString(4), rs.getLong(5)), sessionId)
                    .stream().findFirst();
        }
        return jdbc.query("""
                SELECT mode,menu_id,changes::text,note,revision FROM dining_session_menu_version
                WHERE session_id=? AND created_at<=? ORDER BY created_at DESC,revision DESC LIMIT 1
                """, (rs, n) -> new SessionMenuRow(rs.getString(1), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getLong(5)), sessionId, Timestamp.from(cutoff))
                .stream().findFirst();
    }

    void upsertSessionMenu(UUID sessionId, String mode, UUID menuId, String changesJson, String note, UUID updatedBy) {
        jdbc.update("""
                INSERT INTO dining_session_menu(session_id,mode,menu_id,changes,note,revision,updated_by)
                VALUES (?,?,?,?::jsonb,?,1,?)
                ON CONFLICT(session_id) DO UPDATE SET mode=excluded.mode,menu_id=excluded.menu_id,
                  changes=excluded.changes,note=excluded.note,revision=dining_session_menu.revision+1,
                  updated_by=excluded.updated_by,updated_at=clock_timestamp()
                """, sessionId, mode, menuId, changesJson, note, updatedBy);
    }

    void insertSessionMenuVersion(UUID sessionId) {
        jdbc.update("""
                INSERT INTO dining_session_menu_version(session_id,revision,mode,menu_id,changes,note,actor)
                SELECT session_id,revision,mode,menu_id,changes,note,updated_by FROM dining_session_menu WHERE session_id=?
                """, sessionId);
    }

    private static MenuRow menuRow(ResultSet rs, int row) throws SQLException {
        return new MenuRow(
                rs.getObject("id", UUID.class),
                rs.getObject("restaurant_id", UUID.class),
                rs.getString("name"),
                rs.getString("meal_period"),
                rs.getString("format"),
                rs.getString("content"),
                rs.getString("note"),
                rs.getLong("revision"),
                rs.getTimestamp("deleted_at") == null ? null : rs.getTimestamp("deleted_at").toInstant(),
                rs.getObject("updated_by", UUID.class),
                rs.getTimestamp("updated_at").toInstant());
    }
}
