package com.cruiseportal.dining.menu;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.menu.MenuRepository.MenuRow;
import com.cruiseportal.dining.menu.MenuRepository.PlanRow;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.voyage.api.VoyageDirectory;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Dining menu plan reads, cell updates, removals, and rotations (D-01-D-02). */
@Service
class MenuPlanService {
    private static final String PERMISSION = "dining.menus.manage";
    private static final List<String> MEALS = List.of("BREAKFAST", "LUNCH", "DINNER");

    record CellMenu(UUID id, String name, String format, int dishCount, String fileType, boolean hasNote) {}

    record CellSessionChange(UUID sessionId, String localStart, String mode, UUID menuId, String menuName, boolean hasNote) {}

    record PlanCell(CellMenu menu, String note, Long revision, boolean editable, boolean served,
            boolean hasSessions, List<CellSessionChange> sessionsWithChanges) {}

    record PlanDayRow(String date, Map<String, PlanCell> meals) {}

    record MenuPlan(Schedule voyage, String today, String windowEnd, List<PlanDayRow> rows) {}

    record RotationItem(String date, UUID menuId, String menuName, String result, String reason,
            List<String> removesChangesAt, List<String> followsPlanAt) {}

    record RotationResult(List<RotationItem> items) {}

    record UsageItem(UUID voyageId, String voyageName, String date, String mealPeriod) {}

    record SetPlanCellCommand(UUID restaurantId, UUID mutationId, UUID voyageId, String date, String mealPeriod,
            UUID menuId, Optional<String> note, Optional<Long> expectedRevision, UUID requestId) {}

    record RemovePlanCellCommand(UUID restaurantId, UUID mutationId, UUID voyageId, String date, String mealPeriod,
            Optional<Long> expectedRevision, UUID requestId) {}

    record RotationPreviewCommand(UUID restaurantId, UUID voyageId, String mealPeriod, String startDate,
            List<String> menuIds) {}

    record RotationApplyCommand(UUID restaurantId, UUID mutationId, UUID voyageId, String mealPeriod, String startDate,
            List<String> menuIds, UUID requestId) {}

    private final MenuRepository menus;
    private final MenuFileService files;
    private final RestaurantRepository restaurants;
    private final VoyageDirectory voyages;
    private final StaffAccess access;
    private final AuditTrail audit;
    private final DiningSavepoint savepoint;
    private final ObjectMapper mapper;

    MenuPlanService(MenuRepository menus, MenuFileService files, RestaurantRepository restaurants,
            VoyageDirectory voyages, StaffAccess access, AuditTrail audit, DiningSavepoint savepoint,
            ObjectMapper mapper) {
        this.menus = menus;
        this.files = files;
        this.restaurants = restaurants;
        this.voyages = voyages;
        this.access = access;
        this.audit = audit;
        this.savepoint = savepoint;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    MenuPlan getPlan(UUID restaurantId, String voyageIdParam) {
        requirePermission(restaurantId);
        Schedule voyage = voyage(MenuContent.parseUuid(voyageIdParam, "voyageId"));
        LocalDate today = menus.now().atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate();
        var rows = voyage.startDate().datesUntil(voyage.endDate().plusDays(1)).map(date -> {
            var meals = new LinkedHashMap<String, PlanCell>();
            MEALS.forEach(meal -> meals.put(meal, cell(restaurantId, voyage, date, meal)));
            return new PlanDayRow(date.toString(), meals);
        }).toList();
        return new MenuPlan(voyage, today.toString(), today.plusDays(2).toString(), rows);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    PlanCell setCell(SetPlanCellCommand command) {
        requirePermission(command.restaurantId());
        String operation = "PUT /dining/restaurants/" + command.restaurantId() + "/menu-plan/cells";
        return savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(command.mutationId() != null, "mutationId");
            byte[] digest = menus.jsonDigest(setCellDigestBody(command));
            menus.lockReceipt(actor.accountId(), command.mutationId());
            var existing = menus.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return mapper.readValue(existing.body(), PlanCell.class);
            }
            restaurants.findById(command.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            DiningProblem.require(command.voyageId() != null, "voyageId");
            var voyage = voyage(command.voyageId());
            LocalDate date = MenuContent.parseDate(command.date(), "date");
            String meal = MenuContent.choice(command.mealPeriod(), MenuContent.MEALS, "mealPeriod");
            editable(command.restaurantId(), voyage, date, meal);
            var current = menus.findPlanRow(command.restaurantId(), voyage.id(), date, meal, null).orElse(null);
            verifyCellRevision(command.expectedRevision(), current);
            DiningProblem.require(command.menuId() != null, "menuId");
            String note = MenuContent.note(command.note() == null ? null : command.note().orElse(null));
            checkMenu(command.menuId(), command.restaurantId(), meal);
            writeCell(command.restaurantId(), voyage.id(), date, meal, command.menuId(), note, current);
            appendAudit("MENU_PLAN_SET", "DINING_MENU_PLAN", command.restaurantId(), command.requestId());
            if (!Objects.equals(command.menuId(), current == null ? null : current.menuId())) {
                clearChanges(command.restaurantId(), voyage.id(), date, meal, command.menuId(), command.requestId());
            }
            var result = cell(command.restaurantId(), voyage, date, meal);
            menus.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, command.restaurantId(),
                    200, mapper.writeValueAsString(result));
            return result;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    PlanCell removeCell(RemovePlanCellCommand command) {
        requirePermission(command.restaurantId());
        String operation = "POST /dining/restaurants/" + command.restaurantId() + "/menu-plan/cells/remove";
        return savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(command.mutationId() != null, "mutationId");
            byte[] digest = menus.jsonDigest(removeCellDigestBody(command));
            menus.lockReceipt(actor.accountId(), command.mutationId());
            var existing = menus.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return mapper.readValue(existing.body(), PlanCell.class);
            }
            restaurants.findById(command.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            DiningProblem.require(command.voyageId() != null, "voyageId");
            var voyage = voyage(command.voyageId());
            LocalDate date = MenuContent.parseDate(command.date(), "date");
            String meal = MenuContent.choice(command.mealPeriod(), MenuContent.MEALS, "mealPeriod");
            editable(command.restaurantId(), voyage, date, meal);
            var current = menus.findPlanRow(command.restaurantId(), voyage.id(), date, meal, null).orElse(null);
            verifyCellRevision(command.expectedRevision(), current);
            writeCell(command.restaurantId(), voyage.id(), date, meal, null, null, current);
            appendAudit("MENU_PLAN_REMOVE", "DINING_MENU_PLAN", command.restaurantId(), command.requestId());
            if (!Objects.equals(null, current == null ? null : current.menuId())) {
                clearChanges(command.restaurantId(), voyage.id(), date, meal, null, command.requestId());
            }
            var result = cell(command.restaurantId(), voyage, date, meal);
            menus.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, command.restaurantId(),
                    200, mapper.writeValueAsString(result));
            return result;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    RotationResult previewRotation(RotationPreviewCommand command) {
        requirePermission(command.restaurantId());
        return evaluateRotation(command.restaurantId(), command.voyageId(), command.mealPeriod(),
                command.startDate(), command.menuIds(), false, null);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    RotationResult applyRotation(RotationApplyCommand command) {
        requirePermission(command.restaurantId());
        String operation = "POST /dining/restaurants/" + command.restaurantId() + "/menu-plan/rotation";
        return savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(command.mutationId() != null, "mutationId");
            byte[] digest = menus.jsonDigest(rotationDigestBody(command));
            menus.lockReceipt(actor.accountId(), command.mutationId());
            var existing = menus.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return mapper.readValue(existing.body(), RotationResult.class);
            }
            restaurants.findById(command.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            var result = evaluateRotation(command.restaurantId(), command.voyageId(), command.mealPeriod(),
                    command.startDate(), command.menuIds(), true, command.requestId());
            menus.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, command.restaurantId(),
                    200, mapper.writeValueAsString(result));
            return result;
        });
    }

    List<UsageItem> usage(UUID menuId) {
        var result = new ArrayList<UsageItem>();
        for (var entry : menus.findPlanEntriesForMenu(menuId)) {
            var voyage = voyage(entry.voyageId());
            if (!served(entry.restaurantId(), voyage, entry.planDate(), entry.mealPeriod())) {
                result.add(new UsageItem(voyage.id(), voyage.name(), entry.planDate().toString(), entry.mealPeriod()));
            }
        }
        return List.copyOf(result);
    }

    Instant cutoff(UUID restaurantId, Schedule voyage, LocalDate date, String meal) {
        Instant now = menus.now();
        LocalDate today = now.atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate();
        var latest = menus.findLatestSessionEnd(restaurantId, voyage.id(), date, meal).orElse(null);
        if (latest != null && !latest.isAfter(now)) {
            return latest;
        }
        return date.isBefore(today) ? date.plusDays(1).atStartOfDay(ZoneId.of(voyage.shipTimezone())).toInstant() : null;
    }

    boolean served(UUID restaurantId, Schedule voyage, LocalDate date, String meal) {
        return cutoff(restaurantId, voyage, date, meal) != null;
    }

    Schedule voyage(UUID id) {
        return voyages.find(id)
                .orElseThrow(() -> new DiningProblem(404, "VOYAGE_NOT_FOUND", "The voyage does not exist."));
    }

    void checkMenu(UUID menuId, UUID restaurantId, String meal) {
        var menu = menus.findMenuById(menuId, false)
                .orElseThrow(() -> new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist."));
        DiningProblem.require(restaurantId.equals(menu.restaurantId()), "menuId");
        if (!meal.equals(menu.mealPeriod())) {
            throw conflict("MENU_MEAL_MISMATCH");
        }
        if ("FILE".equals(menu.format()) && MenuContent.readMenuBody(mapper, menu.contentJson()).fileId() == null) {
            throw conflict("MENU_HAS_NO_FILE");
        }
    }

    private PlanCell cell(UUID restaurantId, Schedule voyage, LocalDate date, String meal) {
        Instant cutoff = cutoff(restaurantId, voyage, date, meal);
        var row = menus.findPlanRow(restaurantId, voyage.id(), date, meal, cutoff).orElse(null);
        CellMenu menu = null;
        if (row != null && row.menuId() != null) {
            var resolved = menus.findResolvedMenu(row.menuId(), cutoff).orElse(null);
            if (resolved != null) {
                var body = MenuContent.readMenuBody(mapper, resolved.contentJson());
                var source = menus.findMenuById(row.menuId(), true)
                        .orElseThrow(() -> new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist."));
                menu = new CellMenu(row.menuId(), resolved.name(), source.format(), body.dishCount(),
                        body.fileId() == null ? null : files.detectedType(body.fileId()), resolved.note() != null);
            }
        }
        boolean served = cutoff != null;
        var sessions = menus.findMealSessions(restaurantId, voyage.id(), date, meal);
        var changes = new ArrayList<CellSessionChange>();
        for (var session : sessions) {
            menus.findSessionMenuSummaryForCell(session.id()).ifPresent(item -> changes.add(new CellSessionChange(
                    session.id(), session.settings().start().toString(), item.mode(),
                    item.menuId(), item.menuName(), item.hasNote())));
        }
        return new PlanCell(menu, row == null ? null : row.note(),
                row == null || row.menuId() == null ? null : row.revision(),
                !served && !"COMPLETED".equals(voyage.status()), served, !sessions.isEmpty(), List.copyOf(changes));
    }

    private RotationResult evaluateRotation(UUID restaurantId, UUID voyageId, String mealPeriod, String startDate,
            List<String> menuIds, boolean apply, UUID requestId) {
        DiningProblem.require(voyageId != null, "voyageId");
        var voyage = voyage(voyageId);
        schedulable(voyage);
        LocalDate start = MenuContent.parseDate(startDate, "startDate");
        inVoyage(voyage, start);
        String meal = MenuContent.choice(mealPeriod, MenuContent.MEALS, "mealPeriod");
        DiningProblem.require(menuIds != null && !menuIds.isEmpty() && menuIds.size() <= 14, "menuIds");
        var selectedMenus = new ArrayList<MenuRow>(menuIds.size());
        for (String rawId : menuIds) {
            UUID id = MenuContent.parseUuid(rawId, "menuIds");
            var menu = menus.findMenuById(id, false)
                    .orElseThrow(() -> new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist."));
            DiningProblem.require(restaurantId.equals(menu.restaurantId()), "menuIds");
            if (!meal.equals(menu.mealPeriod())) {
                throw conflict("MENU_MEAL_MISMATCH");
            }
            selectedMenus.add(menu);
        }
        var result = new ArrayList<RotationItem>();
        for (var date = start; !date.isAfter(voyage.endDate()); date = date.plusDays(1)) {
            var selected = selectedMenus.get((int) ChronoUnit.DAYS.between(start, date) % selectedMenus.size());
            var current = menus.findPlanRow(restaurantId, voyage.id(), date, meal, null).orElse(null);
            String reason = null;
            if (served(restaurantId, voyage, date, meal)) {
                reason = "The date has passed.";
            } else if (current != null && current.menuId() != null) {
                var currentMenu = menus.findMenuById(current.menuId(), true)
                        .orElseThrow(() -> new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist."));
                reason = currentMenu.name() + " is already set.";
            } else if ("FILE".equals(selected.format())
                    && MenuContent.readMenuBody(mapper, selected.contentJson()).fileId() == null) {
                reason = selected.name() + " has no published file.";
            }
            var removes = reason == null ? times(menus.findChangedSessions(restaurantId, voyage.id(), date, meal)) : List.<String>of();
            var follows = reason == null ? times(menus.findSameMenuSessions(restaurantId, voyage.id(), date, meal, selected.id())) : List.<String>of();
            result.add(new RotationItem(date.toString(), selected.id(), selected.name(),
                    reason == null ? "SET" : "SKIPPED", reason, removes, follows));
            if (apply && reason == null) {
                writeCell(restaurantId, voyage.id(), date, meal, selected.id(), null, current);
                clearChanges(restaurantId, voyage.id(), date, meal, selected.id(), requestId);
            }
        }
        if (apply) {
            appendAudit("MENU_ROTATION_APPLY", "DINING_MENU_PLAN", restaurantId, requestId);
        }
        return new RotationResult(List.copyOf(result));
    }

    private void writeCell(UUID restaurantId, UUID voyageId, LocalDate date, String meal, UUID menuId,
            String note, PlanRow earlier) {
        int saved = menus.upsertPlanCell(restaurantId, voyageId, date, meal, menuId, note,
                access.currentActor().accountId(), earlier == null ? -1L : earlier.revision());
        if (saved != 1) {
            throw conflict("REVISION_CONFLICT");
        }
        menus.insertPlanHistory(restaurantId, voyageId, date, meal,
                earlier == null ? null : earlier.menuId(), earlier == null ? null : earlier.note());
    }

    /**
     * Session changes name dishes of one base menu. When the plan gives the meal another base, they no longer apply, so the
     * sessions return to the planned menu. A session that chose the new plan menu as its different menu also follows the plan
     * from then on. A session note and another different menu stay (decisions of 23 November 2026).
     */
    private void clearChanges(UUID restaurantId, UUID voyageId, LocalDate date, String meal, UUID menuId, UUID requestId) {
        var sessions = new ArrayList<>(menus.findChangedSessions(restaurantId, voyageId, date, meal));
        sessions.addAll(menus.findSameMenuSessions(restaurantId, voyageId, date, meal, menuId));
        var actorId = access.currentActor().accountId();
        for (var session : sessions) {
            menus.resetSessionMenuToPlanned(session.id(), actorId);
            menus.insertSessionMenuVersion(session.id());
            appendAudit("SESSION_MENU_CHANGE", "DINING_SESSION_MENU", session.id(), requestId);
        }
    }

    private static List<String> times(List<DiningSession> sessions) {
        return sessions.stream().map(s -> s.settings().start().toString()).toList();
    }

    private void verifyCellRevision(Optional<Long> expectedRevision, PlanRow current) {
        if (current == null || current.menuId() == null) {
            DiningProblem.require(expectedRevision != null, "expectedRevision");
            if (expectedRevision.isPresent()) {
                throw conflict("REVISION_CONFLICT");
            }
        } else {
            DiningProblem.require(expectedRevision != null, "expectedRevision");
            if (expectedRevision.isEmpty()) {
                throw conflict("REVISION_CONFLICT");
            }
            long expected = expectedRevision.get();
            DiningProblem.require(expected >= 0, "expectedRevision");
            if (expected != current.revision()) {
                throw conflict("REVISION_CONFLICT");
            }
        }
    }

    private void editable(UUID restaurantId, Schedule voyage, LocalDate date, String meal) {
        inVoyage(voyage, date);
        if (served(restaurantId, voyage, date, meal)) {
            throw conflict("MEAL_SERVED");
        }
        schedulable(voyage);
    }

    private void schedulable(Schedule voyage) {
        if (!List.of("ACTIVE", "PLANNED").contains(voyage.status())) {
            throw conflict("VOYAGE_NOT_SCHEDULABLE");
        }
    }

    private void inVoyage(Schedule voyage, LocalDate date) {
        DiningProblem.require(!date.isBefore(voyage.startDate()) && !date.isAfter(voyage.endDate()), "date");
    }

    private void requirePermission(UUID restaurantId) {
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, restaurantId), PERMISSION);
    }

    private void appendAudit(String action, String targetType, UUID targetId, UUID requestId) {
        var actor = access.currentActor();
        audit.append(new AuditEventDetails(menus.now(), actor.accountId(), actor.staffId(),
                action, targetType, targetId.toString(), "SUCCESS", requestId, null));
    }

    private static void verifyReplay(MenuRepository.Receipt receipt, String operation, byte[] digest) {
        if (!operation.equals(receipt.operation()) || !MessageDigest.isEqual(digest, receipt.digest())) {
            throw conflict("REQUEST_ID_REUSED");
        }
    }

    static DiningProblem conflict(String code) {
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

    static Map<String, Object> setCellDigestBody(SetPlanCellCommand command) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", command.mutationId().toString());
        if (command.voyageId() != null) {
            body.put("voyageId", command.voyageId().toString());
        }
        if (command.date() != null) {
            body.put("date", command.date());
        }
        if (command.mealPeriod() != null) {
            body.put("mealPeriod", command.mealPeriod());
        }
        if (command.menuId() != null) {
            body.put("menuId", command.menuId().toString());
        }
        if (command.note() != null) {
            body.put("note", command.note().orElse(null));
        }
        if (command.expectedRevision() != null) {
            body.put("expectedRevision", command.expectedRevision().orElse(null));
        }
        return body;
    }

    static Map<String, Object> removeCellDigestBody(RemovePlanCellCommand command) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", command.mutationId().toString());
        if (command.voyageId() != null) {
            body.put("voyageId", command.voyageId().toString());
        }
        if (command.date() != null) {
            body.put("date", command.date());
        }
        if (command.mealPeriod() != null) {
            body.put("mealPeriod", command.mealPeriod());
        }
        if (command.expectedRevision() != null) {
            body.put("expectedRevision", command.expectedRevision().orElse(null));
        }
        return body;
    }

    static Map<String, Object> rotationDigestBody(RotationApplyCommand command) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", command.mutationId().toString());
        if (command.voyageId() != null) {
            body.put("voyageId", command.voyageId().toString());
        }
        if (command.mealPeriod() != null) {
            body.put("mealPeriod", command.mealPeriod());
        }
        if (command.startDate() != null) {
            body.put("startDate", command.startDate());
        }
        if (command.menuIds() != null) {
            body.put("menuIds", command.menuIds());
        }
        return body;
    }
}
