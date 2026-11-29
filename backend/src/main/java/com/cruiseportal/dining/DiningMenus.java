package com.cruiseportal.dining;

import static com.cruiseportal.dining.MenuContent.map;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffRouteHandler.Response;
import com.cruiseportal.voyage.api.VoyageDirectory;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class DiningMenus {
    public static final String PERMISSION = "dining.menus.manage";
    public static final String SCAN_PERMISSION = "dining.attendance.scan";
    private static final List<String> MEALS = List.of("BREAKFAST", "LUNCH", "DINNER");
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final StaffAccess access;
    private final VoyageDirectory voyages;
    private final RestaurantRepository restaurants;
    private final DiningSessionRepository sessions;
    private final AuditTrail audit;
    private final MenuFiles files;
    private final TransactionTemplate writes;

    DiningMenus(JdbcTemplate jdbc, ObjectMapper mapper, StaffAccess access, VoyageDirectory voyages,
            RestaurantRepository restaurants, DiningSessionRepository sessions,
            AuditTrail audit, MenuFiles files, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.access = access;
        this.voyages = voyages;
        this.restaurants = restaurants;
        this.sessions = sessions;
        this.audit = audit;
        this.files = files;
        writes = new TransactionTemplate(manager);
        writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    boolean supports(String path) {
        return path.contains("/menus") || path.contains("/menu-plan") || path.contains("/permanent-menu")
                || path.contains("/menu-files") || path.endsWith("/menu");
    }

    Response handle(String method, String path, Map<String, String> input, UUID requestId) {
        UUID restaurant = authorizedRestaurant(method, path, requestId);
        var parts = path.split("/");
        UUID id = DiningRequest.uuid(parts[3], "id");
        if (method.equals("GET")) {
            return new Response(200, read(parts, id, restaurant, input));
        }
        var request = new DiningRequest(mapper.readTree(input.getOrDefault("_body", "{}")));
        if (path.endsWith("/rotation-preview")) {
            return new Response(200, rotation(restaurant, request, false, requestId));
        }
        return writes.execute(status -> mutate(method, path, parts, id, restaurant, request, input, requestId));
    }

    UUID authorizedRestaurant(String method, String path, UUID requestId) {
        var parts = path.split("/");
        // F-10 contract, Decision 13: published demo accounts cannot upload menu files in the cloud demo.
        if (method.equals("POST") && (path.endsWith("/file") || path.endsWith("/menu-files")) && access.refuseDemoGuardedUpload(parts[3], requestId)) {
            throw new DiningProblem(403, "DEMO_ACCOUNT_PROTECTED",
                    "This account is part of the public demo, so file uploads are blocked. The seeded menus stay available.");
        }
        UUID id = DiningRequest.uuid(parts[3], "id");
        UUID restaurant = switch (parts[2]) {
            case "restaurants" -> id;
            case "sessions" -> session(id).restaurantId();
            case "menus" -> (UUID) menu(id, true).get("restaurant_id");
            case "menu-files" -> (UUID) files.row(id).get("restaurant_id");
            default -> throw DiningProblem.field("path");
        };
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, restaurant), PERMISSION);
        return restaurant;
    }

    String stageUpload(Map<String, String> input) {
        return files.stageUpload(input);
    }

    private Object read(String[] parts, UUID id, UUID restaurant, Map<String, String> input) {
        if (parts[2].equals("menus")) {
            var row = menu(id, true);
            if (row.get("deleted_at") != null) {
                throw new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist.");
            }
            return menuView(id, optionalVoyage(input));
        }
        if (parts[2].equals("menu-files")) {
            // GET /menu-files/{fileId}/status reads the check result. GET /menu-files/{fileId} opens the file.
            return parts.length > 4 ? files.summary(id) : files.prepareDownload(id);
        }
        if (parts[2].equals("sessions")) {
            return sessionView(session(id));
        }
        return switch (parts[4]) {
            // A file menu shows in the library, the plan picker, and the rotation only after its first file passes.
            case "menus" -> map("items", rows("SELECT id FROM dining_menu WHERE restaurant_id=? AND deleted_at IS NULL"
                    + " AND NOT (format='FILE' AND content->>'fileId' IS NULL) ORDER BY lower(name),id", restaurant)
                    .stream().map(row -> summary((UUID) row.get("id"), optionalVoyage(input))).toList());
            case "permanent-menu" -> permanent(restaurant);
            case "menu-plan" -> plan(restaurant, voyage(DiningRequest.uuid(input.get("voyageId"), "voyageId")));
            default -> throw DiningProblem.field("path");
        };
    }

    private Response mutate(String method, String path, String[] parts, UUID id, UUID restaurant, DiningRequest request,
            Map<String, String> input, UUID requestId) {
        var actor = access.currentActor();
        UUID mutation = request.uuid("mutationId");
        String operation = method + " " + path;
        byte[] digest = jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))", byte[].class,
                mapper.writeValueAsString(map("body", request.body(), "upload", input.get("_file"), "name", input.get("_filename"))));
        // Serialize a receipt even when its retry targets a different restaurant.
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", Object.class, actor.accountId() + ":" + mutation);
        var receipts = rows("SELECT * FROM dining_mutation_receipt WHERE actor_account_id=? AND client_request_id=?", actor.accountId(), mutation);
        if (!receipts.isEmpty()) {
            var receipt = receipts.getFirst();
            if (!operation.equals(receipt.get("operation")) || !java.security.MessageDigest.isEqual(digest, (byte[]) receipt.get("payload_digest"))) {
                throw problem("REQUEST_ID_REUSED");
            }
            int status = (Integer) receipt.get("result_status");
            return new Response(status, status == 204 ? null : tree(receipt.get("result_body")));
        }
        if (parts[2].equals("sessions")) {
            sessions.lockSession(id).orElseThrow(() -> new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist."));
        }
        restaurants.findById(restaurant, true).orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
        Response response;
        if (parts[2].equals("menu-files")) {
            response = new Response(200, path.endsWith("/dismiss") ? files.dismiss(id, actor, requestId) : files.cancel(id));
        } else if (parts[2].equals("sessions")) {
            response = new Response(200, saveSession(session(id), request, requestId));
        } else if (parts[2].equals("menus")) {
            var current = menu(id, false);
            if (path.endsWith("/file")) {
                response = new Response(202, files.upload(restaurant, current, input, actor, requestId));
            } else if (path.endsWith("/delete")) {
                revision(request, current.get("revision"));
                if (!usage(id).isEmpty() || differentInUse(id, true)) {
                    throw problem("MENU_IN_USE");
                }
                jdbc.update("UPDATE dining_menu SET deleted_at=clock_timestamp(),revision=revision+1,updated_by=?,updated_at=clock_timestamp() WHERE id=?", actor.accountId(), id);
                version(id);
                event("MENU_DELETE", "DINING_MENU", id, requestId);
                response = new Response(204, null);
            } else {
                response = new Response(200, saveMenu(current, restaurant, request, requestId));
            }
        } else {
            response = switch (parts[4]) {
                case "menus" -> new Response(201, saveMenu(null, restaurant, request, requestId));
                case "menu-files" -> new Response(202, files.upload(restaurant, null, input, actor, requestId));
                case "permanent-menu" -> new Response(200, savePermanent(restaurant, request, requestId));
                case "menu-plan" -> path.endsWith("/rotation")
                        ? new Response(200, rotation(restaurant, request, true, requestId))
                        : new Response(200, saveCell(restaurant, request, path.endsWith("/remove"), requestId));
                default -> throw DiningProblem.field("path");
            };
        }
        jdbc.update("""
                INSERT INTO dining_mutation_receipt(actor_account_id,client_request_id,operation,payload_digest,restaurant_id,result_status,result_body)
                VALUES (?,?,?,?,?,?,?::jsonb)
                """, actor.accountId(), mutation, operation, digest, restaurant, response.status(), mapper.writeValueAsString(response.body()));
        return response;
    }

    private UUID optionalVoyage(Map<String, String> input) {
        return input.containsKey("voyageId") ? voyage(DiningRequest.uuid(input.get("voyageId"), "voyageId")).id() : null;
    }

    Map<String, Object> menu(UUID id, boolean includeDeleted) {
        var rows = rows("SELECT * FROM dining_menu WHERE id=?" + (includeDeleted ? "" : " AND deleted_at IS NULL"), id);
        if (rows.isEmpty()) {
            throw new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist.");
        }
        return rows.getFirst();
    }

    private Object saveMenu(Map<String, Object> current, UUID restaurant, DiningRequest request, UUID requestId) {
        var body = request.body();
        String name = MenuContent.menuName(body);
        String meal = request.choice("mealPeriod", MenuContent.MEALS);
        String format = current == null ? request.choice("format", java.util.Set.of("DISHES", "FILE")) : (String) current.get("format");
        UUID id = current == null ? jdbc.queryForObject("SELECT uuidv7()", UUID.class) : (UUID) current.get("id");
        if (current != null) {
            revision(request, current.get("revision"));
            if (!meal.equals(current.get("meal_period")) && (!rows("SELECT 1 FROM dining_menu_plan WHERE menu_id=? LIMIT 1", id).isEmpty()
                    || differentInUse(id, false))) {
                throw problem("MENU_IN_USE");
            }
        }
        if (!rows("SELECT 1 FROM dining_menu WHERE restaurant_id=? AND lower(name)=lower(?) AND id<>? AND deleted_at IS NULL", restaurant, name, id).isEmpty()) {
            throw problem("MENU_NAME_TAKEN");
        }
        // Every screen calls the restaurant's fixed menu "the permanent menu", so a library menu cannot use that name (developer decision, 23 November 2026).
        if (name.strip().replaceAll("\\s+", " ").toLowerCase(java.util.Locale.ROOT).equals("permanent menu")) {
            throw problem("MENU_NAME_RESERVED");
        }
        // Save to library needs the checked file of a new file menu. Publish changes on a file menu can also publish its ready replacement file.
        UUID readyFile = format.equals("FILE") && (current == null || body.hasNonNull("fileId")) ? DiningRequest.uuid(body.path("fileId").asString(), "fileId") : null;
        if (readyFile != null && current != null) {
            files.requireReady(id, readyFile);
        }
        Object content = format.equals("DISHES") ? map("sections", MenuContent.sections(body.path("sections"), false))
                : readyFile != null ? map("fileId", readyFile.toString()) : tree(current.get("content"));
        String note = MenuContent.note(body);
        if (current == null) {
            jdbc.update("INSERT INTO dining_menu(id,restaurant_id,name,meal_period,format,content,note,updated_by) VALUES (?,?,?,?,?,?::jsonb,?,?)",
                    id, restaurant, name, meal, format, mapper.writeValueAsString(content), note, access.currentActor().accountId());
            if (readyFile != null) {
                files.attach(restaurant, id, readyFile);
            }
        } else {
            jdbc.update("UPDATE dining_menu SET name=?,meal_period=?,content=?::jsonb,note=?,revision=revision+1,updated_by=?,updated_at=clock_timestamp() WHERE id=?",
                    name, meal, mapper.writeValueAsString(content), note, access.currentActor().accountId(), id);
        }
        version(id);
        event(current == null ? "MENU_CREATE" : "MENU_CHANGE", "DINING_MENU", id, requestId);
        if (readyFile != null) {
            files.published(readyFile, access.currentActor(), requestId);
        }
        return menuView(id, null);
    }

    void version(UUID id) {
        jdbc.update("""
                INSERT INTO dining_menu_version(menu_id,revision,content,note,name,meal_period,deleted,actor)
                SELECT id,revision,content,note,name,meal_period,deleted_at IS NOT NULL,updated_by FROM dining_menu WHERE id=?
                """, id);
    }

    private Map<String, Object> summary(UUID id, UUID voyage) {
        var row = menu(id, true);
        var content = tree(row.get("content"));
        var usage = usage(id);
        Object file = content.hasNonNull("fileId") ? files.summary(UUID.fromString(content.path("fileId").asString())) : null;
        return map("id", id, "name", row.get("name"), "mealPeriod", row.get("meal_period"), "format", row.get("format"),
                "dishCount", dishCount(content), "file", file, "hasNote", row.get("note") != null,
                "plannedDates", usage.stream().filter(item -> voyage != null && voyage.equals(item.get("voyageId"))).map(item -> item.get("date")).toList(),
                "otherVoyageDateCount", usage.stream().filter(item -> !java.util.Objects.equals(voyage, item.get("voyageId"))).count(),
                "updatedAt", instant(row.get("updated_at")), "updatedByName", access.displayName((UUID) row.get("updated_by")),
                "deletable", usage.isEmpty() && !differentInUse(id, true), "revision", row.get("revision"));
    }

    private Object menuView(UUID id, UUID voyage) {
        var row = menu(id, true);
        var result = summary(id, voyage);
        result.put("sections", tree(row.get("content")).path("sections").isArray() ? tree(row.get("content")).path("sections") : List.of());
        result.put("note", row.get("note"));
        result.put("usage", usage(id));
        result.put("sessionsWithChanges", affectedSessions(id));
        result.put("pendingFile", files.latest(id, "CHECKING", false));
        result.put("lastFailedFile", files.latest(id, "FAILED", true));
        result.put("readyFile", files.latest(id, "PASSED", true));
        return result;
    }

    private List<Map<String, Object>> usage(UUID menu) {
        var result = new ArrayList<Map<String, Object>>();
        for (var row : rows("SELECT * FROM dining_menu_plan WHERE menu_id=? ORDER BY plan_date,meal_period,voyage_id", menu)) {
            var voyage = voyage((UUID) row.get("voyage_id"));
            var date = ((java.sql.Date) row.get("plan_date")).toLocalDate();
            if (!served((UUID) row.get("restaurant_id"), voyage, date, (String) row.get("meal_period"))) {
                result.add(map("voyageId", voyage.id(), "voyageName", voyage.name(), "date", date.toString(), "mealPeriod", row.get("meal_period")));
            }
        }
        return result;
    }

    private boolean differentInUse(UUID menu, boolean futureOnly) {
        return !rows("SELECT 1 FROM dining_session_menu m JOIN dining_session s ON s.id=m.session_id WHERE m.menu_id=?"
                + (futureOnly ? " AND s.ends_at>clock_timestamp()" : "") + " LIMIT 1", menu).isEmpty()
;
    }

    private List<Map<String, Object>> affectedSessions(UUID menu) {
        return rows("""
                SELECT DISTINCT s.id,s.session_date,s.local_start,s.local_end FROM dining_session s
                JOIN dining_session_menu sm ON sm.session_id=s.id
                LEFT JOIN dining_menu_plan p ON p.restaurant_id=s.restaurant_id AND p.voyage_id=s.voyage_id
                  AND p.plan_date=s.session_date AND p.meal_period=s.meal_period
                WHERE s.ends_at>clock_timestamp() AND (sm.mode IN ('CHANGED','DIFFERENT') OR sm.note IS NOT NULL)
                 AND (p.menu_id=? OR sm.menu_id=?) ORDER BY s.session_date,s.local_start,s.id
                """, menu, menu).stream().map(row -> map("sessionId", row.get("id"), "date", row.get("session_date").toString(),
                        "localStart", time(row.get("local_start")), "localEnd", time(row.get("local_end")))).toList();
    }

    private Object permanent(UUID restaurant) {
        var rows = rows("SELECT * FROM dining_permanent_menu WHERE restaurant_id=?", restaurant);
        if (rows.isEmpty()) {
            return map("sections", List.of(), "revision", 0, "updatedAt", null, "updatedByName", null);
        }
        var row = rows.getFirst();
        return map("sections", tree(row.get("content")).path("sections"), "revision", row.get("revision"),
                "updatedAt", instant(row.get("updated_at")), "updatedByName", access.displayName((UUID) row.get("updated_by")));
    }

    private Object savePermanent(UUID restaurant, DiningRequest request, UUID requestId) {
        var rows = rows("SELECT * FROM dining_permanent_menu WHERE restaurant_id=?", restaurant);
        revision(request, rows.isEmpty() ? 0L : rows.getFirst().get("revision"));
        String content = mapper.writeValueAsString(map("sections", MenuContent.sections(request.body().path("sections"), true)));
        jdbc.update("""
                INSERT INTO dining_permanent_menu(restaurant_id,content,revision,updated_by) VALUES (?,?::jsonb,1,?)
                ON CONFLICT(restaurant_id) DO UPDATE SET content=excluded.content,revision=dining_permanent_menu.revision+1,
                  updated_by=excluded.updated_by,updated_at=clock_timestamp()
                """, restaurant, content, access.currentActor().accountId());
        jdbc.update("""
                INSERT INTO dining_permanent_menu_version(restaurant_id,revision,content,actor)
                SELECT restaurant_id,revision,content,updated_by FROM dining_permanent_menu WHERE restaurant_id=?
                """, restaurant);
        event("PERMANENT_MENU_CHANGE", "DINING_PERMANENT_MENU", restaurant, requestId);
        return permanent(restaurant);
    }

    private Object plan(UUID restaurant, Schedule voyage) {
        LocalDate today = now().atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate();
        var rows = voyage.startDate().datesUntil(voyage.endDate().plusDays(1)).map(date -> {
            var meals = new java.util.LinkedHashMap<String, Object>();
            MEALS.forEach(meal -> meals.put(meal, cell(restaurant, voyage, date, meal)));
            return map("date", date.toString(), "meals", meals);
        }).toList();
        return map("voyage", voyage, "today", today.toString(), "windowEnd", today.plusDays(2).toString(), "rows", rows);
    }

    private Map<String, Object> cell(UUID restaurant, Schedule voyage, LocalDate date, String meal) {
        var row = planRow(restaurant, voyage.id(), date, meal, cutoff(restaurant, voyage, date, meal));
        Map<String, Object> menu = null;
        if (row != null && row.get("menu_id") != null) {
            var current = resolvedMenu((UUID) row.get("menu_id"), cutoff(restaurant, voyage, date, meal));
            if (current != null) {
                var content = tree(current.get("content"));
                menu = map("id", row.get("menu_id"), "name", current.get("name"), "format", menu((UUID) row.get("menu_id"), true).get("format"),
                        "dishCount", dishCount(content), "fileType", fileType(content), "hasNote", current.get("note") != null);
            }
        }
        boolean served = served(restaurant, voyage, date, meal);
        var sessions = mealSessions(restaurant, voyage.id(), date, meal);
        // Each session with its own menu says what it uses, so the plan cell can name it: changes on the base, a different menu, or a note only.
        var changes = sessions.stream().flatMap(s -> rows("""
                SELECT m.mode,m.menu_id,m.note IS NOT NULL AS has_note,d.name AS menu_name FROM dining_session_menu m
                LEFT JOIN dining_menu d ON d.id=m.menu_id WHERE m.session_id=? AND (m.mode<>'PLANNED' OR m.note IS NOT NULL)
                """, s.id()).stream().map(r -> map("sessionId", s.id(), "localStart", s.settings().start().toString(), "mode", r.get("mode"),
                        "menuId", r.get("menu_id"), "menuName", "DIFFERENT".equals(r.get("mode")) ? r.get("menu_name") : null, "hasNote", r.get("has_note"))))
                .toList();
        return map("menu", menu, "note", row == null ? null : row.get("note"), "revision", row == null || row.get("menu_id") == null ? null : row.get("revision"),
                "editable", !served && !voyage.status().equals("COMPLETED"), "served", served, "hasSessions", !sessions.isEmpty(), "sessionsWithChanges", changes);
    }

    private Object saveCell(UUID restaurant, DiningRequest request, boolean remove, UUID requestId) {
        var voyage = voyage(request.uuid("voyageId"));
        LocalDate date = request.date("date");
        String meal = request.choice("mealPeriod", MenuContent.MEALS);
        editable(restaurant, voyage, date, meal);
        var current = planRow(restaurant, voyage.id(), date, meal, null);
        if (current == null || current.get("menu_id") == null) {
            DiningProblem.require(request.body().has("expectedRevision"), "expectedRevision");
            if (!request.body().path("expectedRevision").isNull()) {
                throw problem("REVISION_CONFLICT");
            }
        } else {
            if (request.body().path("expectedRevision").isNull()) {
                throw problem("REVISION_CONFLICT");
            }
            revision(request, current.get("revision"));
        }
        UUID menu = remove ? null : request.uuid("menuId");
        String note = remove ? null : MenuContent.note(request.body());
        if (menu != null) {
            checkMenu(menu, restaurant, meal);
        }
        setCell(restaurant, voyage.id(), date, meal, menu, note, current);
        event(remove ? "MENU_PLAN_REMOVE" : "MENU_PLAN_SET", "DINING_MENU_PLAN", restaurant, requestId);
        if (!java.util.Objects.equals(menu, current == null ? null : current.get("menu_id"))) {
            clearChanges(restaurant, voyage.id(), date, meal, menu, requestId);
        }
        return cell(restaurant, voyage, date, meal);
    }

    private void setCell(UUID restaurant, UUID voyage, LocalDate date, String meal, UUID menu, String note, Map<String, Object> earlier) {
        int saved = jdbc.update("""
                INSERT INTO dining_menu_plan(restaurant_id,voyage_id,plan_date,meal_period,menu_id,note,revision,updated_by)
                VALUES (?,?,?,?,?,?,1,?) ON CONFLICT(restaurant_id,voyage_id,plan_date,meal_period)
                DO UPDATE SET menu_id=excluded.menu_id,note=excluded.note,revision=dining_menu_plan.revision+1,
                  updated_by=excluded.updated_by,updated_at=clock_timestamp()
                WHERE dining_menu_plan.revision=?
                """, restaurant, voyage, date, meal, menu, note, access.currentActor().accountId(),
                earlier == null ? -1L : ((Number) earlier.get("revision")).longValue());
        if (saved != 1) {
            throw problem("REVISION_CONFLICT");
        }
        jdbc.update("""
                INSERT INTO dining_menu_plan_history(restaurant_id,voyage_id,plan_date,meal_period,revision,earlier_menu_id,earlier_note,menu_id,note,actor)
                SELECT restaurant_id,voyage_id,plan_date,meal_period,revision,?,?,menu_id,note,updated_by FROM dining_menu_plan
                WHERE restaurant_id=? AND voyage_id=? AND plan_date=? AND meal_period=?
                """, earlier == null ? null : earlier.get("menu_id"), earlier == null ? null : earlier.get("note"), restaurant, voyage, date, meal);
    }

    private Object rotation(UUID restaurant, DiningRequest request, boolean apply, UUID requestId) {
        var voyage = voyage(request.uuid("voyageId"));
        schedulable(voyage);
        var start = request.date("startDate");
        inVoyage(voyage, start);
        String meal = request.choice("mealPeriod", MenuContent.MEALS);
        var ids = request.body().path("menuIds");
        DiningProblem.require(ids.isArray() && ids.size() >= 1 && ids.size() <= 14, "menuIds");
        var menus = new ArrayList<Map<String, Object>>();
        for (var id : ids) {
            var menu = menu(DiningRequest.uuid(id.asString(), "menuIds"), false);
            DiningProblem.require(restaurant.equals(menu.get("restaurant_id")), "menuIds");
            if (!meal.equals(menu.get("meal_period"))) {
                throw problem("MENU_MEAL_MISMATCH");
            }
            menus.add(menu);
        }
        var result = new ArrayList<Map<String, Object>>();
        for (var date = start; !date.isAfter(voyage.endDate()); date = date.plusDays(1)) {
            var selected = menus.get((int) java.time.temporal.ChronoUnit.DAYS.between(start, date) % menus.size());
            var current = planRow(restaurant, voyage.id(), date, meal, null);
            String reason = null;
            if (served(restaurant, voyage, date, meal)) {
                reason = "The date has passed.";
            } else if (current != null && current.get("menu_id") != null) {
                reason = menu((UUID) current.get("menu_id"), true).get("name") + " is already set.";
            } else if (selected.get("format").equals("FILE") && !tree(selected.get("content")).hasNonNull("fileId")) {
                reason = selected.get("name") + " has no published file.";
            }
            // A set date changes the base of its sessions from the permanent menu, so their own changes are removed.
            // A session that already uses the rotation's menu follows the plan from then on.
            var removes = reason == null ? times(changedSessions(restaurant, voyage.id(), date, meal)) : List.of();
            var follows = reason == null ? times(sameMenuSessions(restaurant, voyage.id(), date, meal, (UUID) selected.get("id"))) : List.of();
            result.add(map("date", date.toString(), "menuId", selected.get("id"), "menuName", selected.get("name"), "result", reason == null ? "SET" : "SKIPPED", "reason", reason,
                    "removesChangesAt", removes, "followsPlanAt", follows));
            if (apply && reason == null) {
                setCell(restaurant, voyage.id(), date, meal, (UUID) selected.get("id"), null, current);
                clearChanges(restaurant, voyage.id(), date, meal, (UUID) selected.get("id"), requestId);
            }
        }
        if (apply) {
            event("MENU_ROTATION_APPLY", "DINING_MENU_PLAN", restaurant, requestId);
        }
        return map("items", result);
    }

    private List<DiningSession> changedSessions(UUID restaurant, UUID voyage, LocalDate date, String meal) {
        return jdbc.query("""
                SELECT s.* FROM dining_session s JOIN dining_session_menu m ON m.session_id=s.id
                WHERE s.restaurant_id=? AND s.voyage_id=? AND s.session_date=? AND s.meal_period=? AND m.mode='CHANGED' ORDER BY s.local_start
                """, DiningSession::read, restaurant, voyage, date, meal);
    }

    private List<String> times(List<DiningSession> sessions) {
        return sessions.stream().map(s -> s.settings().start().toString()).toList();
    }

    /** Sessions that chose a different menu, which is the given menu. */
    private List<DiningSession> sameMenuSessions(UUID restaurant, UUID voyage, LocalDate date, String meal, UUID menu) {
        return menu == null ? List.of() : jdbc.query("""
                SELECT s.* FROM dining_session s JOIN dining_session_menu m ON m.session_id=s.id
                WHERE s.restaurant_id=? AND s.voyage_id=? AND s.session_date=? AND s.meal_period=? AND m.mode='DIFFERENT' AND m.menu_id=? ORDER BY s.local_start
                """, DiningSession::read, restaurant, voyage, date, meal, menu);
    }

    /**
     * Session changes name dishes of one base menu. When the plan gives the meal another base, they no longer apply, so the
     * sessions return to the planned menu. A session that chose the new plan menu as its different menu also follows the plan
     * from then on. A session note and another different menu stay (decisions of 23 November 2026).
     */
    private void clearChanges(UUID restaurant, UUID voyage, LocalDate date, String meal, UUID menu, UUID requestId) {
        var sessions = new ArrayList<>(changedSessions(restaurant, voyage, date, meal));
        sessions.addAll(sameMenuSessions(restaurant, voyage, date, meal, menu));
        for (var session : sessions) {
            jdbc.update("""
                    UPDATE dining_session_menu SET mode='PLANNED',menu_id=NULL,changes='[]'::jsonb,revision=revision+1,updated_by=?,updated_at=clock_timestamp()
                    WHERE session_id=? AND mode IN ('CHANGED','DIFFERENT')
                    """, access.currentActor().accountId(), session.id());
            jdbc.update("""
                    INSERT INTO dining_session_menu_version(session_id,revision,mode,menu_id,changes,note,actor)
                    SELECT session_id,revision,mode,menu_id,changes,note,updated_by FROM dining_session_menu WHERE session_id=?
                    """, session.id());
            event("SESSION_MENU_CHANGE", "DINING_SESSION_MENU", session.id(), requestId);
        }
    }

    private void checkMenu(UUID id, UUID restaurant, String meal) {
        var menu = menu(id, false);
        DiningProblem.require(restaurant.equals(menu.get("restaurant_id")), "menuId");
        if (!meal.equals(menu.get("meal_period"))) {
            throw problem("MENU_MEAL_MISMATCH");
        }
        if (menu.get("format").equals("FILE") && !tree(menu.get("content")).hasNonNull("fileId")) {
            throw problem("MENU_HAS_NO_FILE");
        }
    }

    private void editable(UUID restaurant, Schedule voyage, LocalDate date, String meal) {
        inVoyage(voyage, date);
        if (served(restaurant, voyage, date, meal)) {
            throw problem("MEAL_SERVED");
        }
        schedulable(voyage);
    }

    private void schedulable(Schedule voyage) {
        if (!List.of("ACTIVE", "PLANNED").contains(voyage.status())) {
            throw problem("VOYAGE_NOT_SCHEDULABLE");
        }
    }

    private void inVoyage(Schedule voyage, LocalDate date) {
        DiningProblem.require(!date.isBefore(voyage.startDate()) && !date.isAfter(voyage.endDate()), "date");
    }

    private boolean served(UUID restaurant, Schedule voyage, LocalDate date, String meal) {
        return cutoff(restaurant, voyage, date, meal) != null;
    }

    private Instant cutoff(UUID restaurant, Schedule voyage, LocalDate date, String meal) {
        var now = now();
        var today = now.atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate();
        Timestamp latest = jdbc.queryForObject("SELECT max(ends_at) FROM dining_session WHERE restaurant_id=? AND voyage_id=? AND session_date=? AND meal_period=?",
                Timestamp.class, restaurant, voyage.id(), date, meal);
        if (latest != null && !latest.toInstant().isAfter(now)) {
            return latest.toInstant();
        }
        return date.isBefore(today) ? date.plusDays(1).atStartOfDay(ZoneId.of(voyage.shipTimezone())).toInstant() : null;
    }

    private Map<String, Object> planRow(UUID restaurant, UUID voyage, LocalDate date, String meal, Instant cutoff) {
        String table = cutoff == null ? "dining_menu_plan" : "dining_menu_plan_history";
        var rows = cutoff == null
                ? rows("SELECT * FROM " + table + " WHERE restaurant_id=? AND voyage_id=? AND plan_date=? AND meal_period=?", restaurant, voyage, date, meal)
                : rows("SELECT * FROM " + table + " WHERE restaurant_id=? AND voyage_id=? AND plan_date=? AND meal_period=? AND created_at<=? ORDER BY created_at DESC,revision DESC LIMIT 1",
                        restaurant, voyage, date, meal, Timestamp.from(cutoff));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Map<String, Object> resolvedMenu(UUID menu, Instant cutoff) {
        var rows = cutoff == null ? rows("SELECT * FROM dining_menu WHERE id=?", menu)
                : rows("SELECT * FROM dining_menu_version WHERE menu_id=? AND created_at<=? ORDER BY created_at DESC,revision DESC LIMIT 1", menu, Timestamp.from(cutoff));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private JsonNode permanentSections(UUID restaurant, Instant cutoff) {
        var rows = cutoff == null ? rows("SELECT content FROM dining_permanent_menu WHERE restaurant_id=?", restaurant)
                : rows("SELECT content FROM dining_permanent_menu_version WHERE restaurant_id=? AND created_at<=? ORDER BY created_at DESC,revision DESC LIMIT 1", restaurant, Timestamp.from(cutoff));
        return rows.isEmpty() ? mapper.createArrayNode() : tree(rows.getFirst().get("content")).path("sections");
    }

    private List<DiningSession> mealSessions(UUID restaurant, UUID voyage, LocalDate date, String meal) {
        return jdbc.query("SELECT * FROM dining_session WHERE restaurant_id=? AND voyage_id=? AND session_date=? AND meal_period=? ORDER BY local_start",
                DiningSession::read, restaurant, voyage, date, meal);
    }

    DiningSession session(UUID id) {
        return jdbc.query("SELECT * FROM dining_session WHERE id=?", DiningSession::read, id).stream().findFirst().orElseThrow(() -> new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist."));
    }

    private Map<String, Object> sessionState(UUID session, Instant cutoff) {
        var rows = cutoff == null ? rows("SELECT * FROM dining_session_menu WHERE session_id=?", session)
                : rows("SELECT * FROM dining_session_menu_version WHERE session_id=? AND created_at<=? ORDER BY created_at DESC,revision DESC LIMIT 1", session, Timestamp.from(cutoff));
        return rows.isEmpty() ? map("mode", "PLANNED", "menu_id", null, "changes", "[]", "note", null, "revision", 0L) : rows.getFirst();
    }

    Object sessionView(DiningSession session) {
        var voyage = voyage(session.voyageId());
        var cutoff = cutoff(session.restaurantId(), voyage, session.settings().date(), session.settings().mealPeriod());
        var state = sessionState(session.id(), cutoff);
        var plan = planRow(session.restaurantId(), voyage.id(), session.settings().date(), session.settings().mealPeriod(), cutoff);
        var baseMenu = plan == null || plan.get("menu_id") == null ? null : resolvedMenu((UUID) plan.get("menu_id"), cutoff);
        var permanent = permanentSections(session.restaurantId(), cutoff);
        var sections = MenuContent.project(permanent, mapper.createArrayNode(), session.settings().mealPeriod(), true, false);
        Object base = baseMenu != null
                ? map("kind", "PLANNED", "menu", map("id", plan.get("menu_id"), "name", baseMenu.get("name"), "format", menu((UUID) plan.get("menu_id"), true).get("format"),
                        "sections", tree(baseMenu.get("content")).path("sections").isArray() ? tree(baseMenu.get("content")).path("sections") : List.of(), "fileType", fileType(tree(baseMenu.get("content")))))
                : map("kind", sections.isEmpty() ? "NONE" : "PERMANENT", "menu", sections.isEmpty() ? null
                        : map("id", null, "name", null, "format", "DISHES", "sections", sections, "fileType", null));
        return map("session", sessionInfo(session, false), "base", base, "mode", state.get("mode"), "menuId", state.get("menu_id"),
                "changes", tree(state.get("changes")), "note", state.get("note"), "effective", passengerMenu(session),
                "editable", now().isBefore(session.endsAt()), "revision", state.get("revision"));
    }

    private Object saveSession(DiningSession session, DiningRequest request, UUID requestId) {
        if (!now().isBefore(session.endsAt())) {
            throw problem("SESSION_ENDED");
        }
        var current = sessionState(session.id(), null);
        revision(request, current.get("revision"));
        String mode = request.choice("mode", java.util.Set.of("PLANNED", "CHANGED", "DIFFERENT"));
        UUID menu = mode.equals("DIFFERENT") ? request.uuid("menuId") : null;
        if (menu != null) {
            checkMenu(menu, session.restaurantId(), session.settings().mealPeriod());
        }
        var changes = MenuContent.changes(request.body().path("changes"));
        DiningProblem.require(mode.equals("CHANGED") || changes.isEmpty(), "changes");
        if (mode.equals("CHANGED")) {
            var view = mapper.valueToTree(sessionView(session));
            var base = view.path("base").path("menu");
            DiningProblem.require(base.path("format").asString("").equals("DISHES") && !base.path("sections").isEmpty(), "mode");
            var effective = MenuContent.project(base.path("sections"), mapper.valueToTree(changes), session.settings().mealPeriod(), false, true);
            DiningProblem.require(effective.stream().allMatch(s -> ((List<?>) s.get("dishes")).size() <= 40)
                    && effective.stream().mapToInt(s -> ((List<?>) s.get("dishes")).size()).sum() <= 200, "changes");
        }
        jdbc.update("""
                INSERT INTO dining_session_menu(session_id,mode,menu_id,changes,note,revision,updated_by) VALUES (?,?,?,?::jsonb,?,1,?)
                ON CONFLICT(session_id) DO UPDATE SET mode=excluded.mode,menu_id=excluded.menu_id,changes=excluded.changes,note=excluded.note,
                  revision=dining_session_menu.revision+1,updated_by=excluded.updated_by,updated_at=clock_timestamp()
                """, session.id(), mode, menu, mapper.writeValueAsString(changes), MenuContent.note(request.body()), access.currentActor().accountId());
        jdbc.update("""
                INSERT INTO dining_session_menu_version(session_id,revision,mode,menu_id,changes,note,actor)
                SELECT session_id,revision,mode,menu_id,changes,note,updated_by FROM dining_session_menu WHERE session_id=?
                """, session.id());
        event("SESSION_MENU_CHANGE", "DINING_SESSION_MENU", session.id(), requestId);
        return sessionView(session);
    }

    public Map<String, Object> sessionInfo(DiningSession s, boolean passenger) {
        var result = map("id", s.id(), "sessionDate", s.settings().date().toString(), "mealPeriod", s.settings().mealPeriod(),
                "localStart", s.settings().start().toString(), "localEnd", s.settings().end().toString());
        if (passenger) {
            result.put("restaurantName", restaurants.findById(s.restaurantId(), false).orElseThrow().name());
        } else {
            result.put("restaurantId", s.restaurantId());
            result.put("voyageId", s.voyageId());
        }
        return result;
    }

    public Map<String, Object> passengerMenu(DiningSession s) {
        var cutoff = cutoff(s.restaurantId(), voyage(s.voyageId()), s.settings().date(), s.settings().mealPeriod());
        var plan = planRow(s.restaurantId(), s.voyageId(), s.settings().date(), s.settings().mealPeriod(), cutoff);
        var state = sessionState(s.id(), cutoff);
        UUID menuId = state.get("mode").equals("DIFFERENT") ? (UUID) state.get("menu_id") : plan == null ? null : (UUID) plan.get("menu_id");
        var menu = menuId == null ? null : resolvedMenu(menuId, cutoff);
        var permanent = permanentSections(s.restaurantId(), cutoff);
        var noChanges = mapper.createArrayNode();
        var changes = state.get("mode").equals("CHANGED") ? tree(state.get("changes")) : noChanges;
        var everyDay = MenuContent.project(permanent, noChanges, s.settings().mealPeriod(), true, true);
        var sections = menu == null ? MenuContent.project(permanent, changes, s.settings().mealPeriod(), true, true)
                : MenuContent.project(tree(menu.get("content")).path("sections"), changes, s.settings().mealPeriod(), false, true);
        var notes = new ArrayList<String>();
        if (state.get("note") != null) {
            notes.add((String) state.get("note"));
        }
        if (plan != null && plan.get("note") != null) {
            notes.add((String) plan.get("note"));
        }
        if (menu != null && menu.get("note") != null) {
            notes.add((String) menu.get("note"));
        }
        Object file = menu == null || !tree(menu.get("content")).hasNonNull("fileId") ? null
                : files.passengerSummary(UUID.fromString(tree(menu.get("content")).path("fileId").asString()));
        if (menu == null && sections.isEmpty() && notes.isEmpty()) {
            return null;
        }
        return map("name", menu == null ? null : menu.get("name"), "notes", notes, "format", menuId == null ? "DISHES" : menu(menuId, true).get("format"),
                "sections", sections, "file", file, "everyDay", menu == null ? List.of() : everyDay);
    }

    private String fileType(JsonNode content) {
        return content.hasNonNull("fileId") ? (String) files.row(UUID.fromString(content.path("fileId").asString())).get("detected_type") : null;
    }

    private int dishCount(JsonNode content) {
        int result = 0;
        for (var section : content.path("sections")) {
            result += section.path("dishes").size();
        }
        return result;
    }

    private void revision(DiningRequest request, Object actual) {
        if (request.revision() != ((Number) actual).longValue()) {
            throw problem("REVISION_CONFLICT");
        }
    }

    private DiningProblem problem(String code) {
        return new DiningProblem(409, code, switch (code) {
            case "REVISION_CONFLICT" -> "Another staff member changed this item. Reload the page.";
            case "MEAL_SERVED" -> "This meal has been served.";
            case "SESSION_ENDED" -> "This session has ended.";
            case "MENU_MEAL_MISMATCH" -> "Select a menu for this meal period.";
            case "MENU_IN_USE" -> "This menu is in use.";
            case "MENU_NAME_TAKEN" -> "Use a unique menu name.";
            case "MENU_NAME_RESERVED" -> "This name is for the permanent menu. Use another menu name.";
            case "MENU_HAS_NO_FILE" -> "This menu has no published file.";
            case "REQUEST_ID_REUSED" -> "Use a new mutation ID for a different change.";
            default -> "The voyage cannot be scheduled.";
        });
    }

    private void event(String action, String type, UUID target, UUID requestId) {
        var actor = access.currentActor();
        audit.append(new AuditEventDetails(now(), actor.accountId(), actor.staffId(), action, type, target.toString(), "SUCCESS", requestId, null));
    }

    private Schedule voyage(UUID id) {
        return voyages.find(id).orElseThrow(() -> new DiningProblem(404, "VOYAGE_NOT_FOUND", "The voyage does not exist."));
    }

    private Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbc.queryForList(sql, args);
    }

    private JsonNode tree(Object value) {
        return mapper.readTree(value.toString());
    }

    private String instant(Object value) {
        return ((Timestamp) value).toInstant().toString();
    }

    private String time(Object value) {
        return value.toString().substring(0, 5);
    }
}
