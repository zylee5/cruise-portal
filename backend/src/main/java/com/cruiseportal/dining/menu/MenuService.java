package com.cruiseportal.dining.menu;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.menu.MenuContent.ChangeInput;
import com.cruiseportal.dining.menu.MenuContent.DishChange;
import com.cruiseportal.dining.menu.MenuContent.PermanentSection;
import com.cruiseportal.dining.menu.MenuContent.PublicSection;
import com.cruiseportal.dining.menu.MenuContent.Section;
import com.cruiseportal.dining.menu.MenuContent.SectionInput;
import com.cruiseportal.dining.menu.MenuFileService.FileSummary;
import com.cruiseportal.dining.menu.MenuFileService.PassengerFileSummary;
import com.cruiseportal.dining.menu.MenuPlanService.UsageItem;
import com.cruiseportal.dining.menu.MenuRepository.MenuRow;
import com.cruiseportal.dining.menu.MenuRepository.SessionMenuRow;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** Staff library menus, permanent menu, session menu overrides, and effective passenger menu views (D-01-D-02). */
@Service
class MenuService {
    private static final String PERMISSION = "dining.menus.manage";

    record MenuSummary(UUID id, String name, String mealPeriod, String format, int dishCount, FileSummary file,
            boolean hasNote, List<String> plannedDates, long otherVoyageDateCount, String updatedAt,
            String updatedByName, boolean deletable, long revision) {}

    record AffectedSession(UUID sessionId, String date, String localStart, String localEnd) {}

    record MenuDetail(MenuSummary summary, List<Section> sections, String note, List<UsageItem> usage,
            List<AffectedSession> sessionsWithChanges, FileSummary pendingFile, FileSummary lastFailedFile,
            FileSummary readyFile) {}

    record PermanentMenu(List<PermanentSection> sections, long revision, String updatedAt, String updatedByName) {}

    record StaffSessionInfo(UUID id, UUID restaurantId, UUID voyageId, String sessionDate, String mealPeriod,
            String localStart, String localEnd) {}

    record PassengerSessionInfo(UUID id, String restaurantName, String sessionDate, String mealPeriod,
            String localStart, String localEnd) {}

    record BaseMenu(UUID id, String name, String format, List<Section> sections, String fileType) {}

    record SessionBase(String kind, BaseMenu menu) {}

    record EffectiveMenu(String name, List<String> notes, String format, List<PublicSection> sections,
            PassengerFileSummary file, List<PublicSection> everyDay) {}

    record SessionMenuView(StaffSessionInfo session, SessionBase base, String mode, UUID menuId,
            List<DishChange> changes, String note, EffectiveMenu effective, boolean editable, long revision) {}

    record CreateMenuCommand(UUID restaurantId, UUID mutationId, String name, String mealPeriod, String format,
            Optional<List<SectionInput>> sections, Optional<String> fileId, Optional<String> note, UUID requestId) {}

    record ChangeMenuCommand(UUID menuId, UUID mutationId, Long expectedRevision, String name, String mealPeriod,
            Optional<List<SectionInput>> sections, Optional<String> fileId, Optional<String> note, UUID requestId) {}

    record DeleteMenuCommand(UUID menuId, UUID mutationId, Long expectedRevision, UUID requestId) {}

    record SavePermanentCommand(UUID restaurantId, UUID mutationId, Long expectedRevision,
            List<SectionInput> sections, UUID requestId) {}

    record SaveSessionMenuCommand(UUID sessionId, UUID mutationId, Long expectedRevision, String mode,
            Optional<String> menuId, List<ChangeInput> changes, Optional<String> note, UUID requestId) {}

    record MenuMutation(int status, MenuDetail menu) {}

    private final MenuRepository menus;
    private final MenuPlanService plan;
    private final MenuFileService files;
    private final RestaurantRepository restaurants;
    private final DiningSessionRepository sessions;
    private final StaffAccess access;
    private final AuditTrail audit;
    private final DiningSavepoint savepoint;
    private final ObjectMapper mapper;

    MenuService(MenuRepository menus, MenuPlanService plan, MenuFileService files,
            RestaurantRepository restaurants, DiningSessionRepository sessions, StaffAccess access,
            AuditTrail audit, DiningSavepoint savepoint, ObjectMapper mapper) {
        this.menus = menus;
        this.plan = plan;
        this.files = files;
        this.restaurants = restaurants;
        this.sessions = sessions;
        this.access = access;
        this.audit = audit;
        this.savepoint = savepoint;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    List<MenuSummary> listMenus(UUID restaurantId, String voyageIdParam) {
        requirePermission(restaurantId);
        UUID voyageId = optionalVoyage(voyageIdParam);
        return menus.findPublishedLibraryIds(restaurantId).stream()
                .map(id -> summary(id, voyageId))
                .toList();
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    MenuDetail getMenu(UUID menuId, String voyageIdParam) {
        MenuRow row = findMenu(menuId, true);
        requirePermission(row.restaurantId());
        if (row.deletedAt() != null) {
            throw new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist.");
        }
        return menuView(menuId, optionalVoyage(voyageIdParam));
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    MenuMutation createMenu(CreateMenuCommand command) {
        requirePermission(command.restaurantId());
        String operation = "POST /dining/restaurants/" + command.restaurantId() + "/menus";
        return savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(command.mutationId() != null, "mutationId");
            byte[] digest = menus.jsonDigest(createMenuDigestBody(command));
            menus.lockReceipt(actor.accountId(), command.mutationId());
            var existing = menus.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return new MenuMutation(existing.status(), mapper.readValue(existing.body(), MenuDetail.class));
            }
            restaurants.findById(command.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            var saved = saveMenu(null, command.restaurantId(), null, command.name(), command.mealPeriod(),
                    command.format(), command.sections(), command.fileId(), command.note(), command.requestId());
            menus.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, command.restaurantId(),
                    201, mapper.writeValueAsString(saved));
            return new MenuMutation(201, saved);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    MenuDetail changeMenu(ChangeMenuCommand command) {
        MenuRow authorized = findMenu(command.menuId(), true);
        requirePermission(authorized.restaurantId());
        String operation = "PUT /dining/menus/" + command.menuId();
        return savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(command.mutationId() != null, "mutationId");
            byte[] digest = menus.jsonDigest(changeMenuDigestBody(command));
            menus.lockReceipt(actor.accountId(), command.mutationId());
            var existing = menus.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return mapper.readValue(existing.body(), MenuDetail.class);
            }
            restaurants.findById(authorized.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            MenuRow current = findMenu(command.menuId(), false);
            var saved = saveMenu(current, authorized.restaurantId(), command.expectedRevision(), command.name(),
                    command.mealPeriod(), current.format(), command.sections(), command.fileId(), command.note(),
                    command.requestId());
            menus.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, authorized.restaurantId(),
                    200, mapper.writeValueAsString(saved));
            return saved;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    void deleteMenu(DeleteMenuCommand command) {
        MenuRow authorized = findMenu(command.menuId(), true);
        requirePermission(authorized.restaurantId());
        String operation = "POST /dining/menus/" + command.menuId() + "/delete";
        savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(command.mutationId() != null, "mutationId");
            byte[] digest = menus.deleteMenuDigest(command.mutationId(), command.expectedRevision());
            menus.lockReceipt(actor.accountId(), command.mutationId());
            var existing = menus.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return null;
            }
            restaurants.findById(authorized.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            MenuRow current = findMenu(command.menuId(), false);
            checkRevision(command.expectedRevision(), current.revision());
            if (!plan.usage(current.id()).isEmpty() || menus.isDifferentMenuInUse(current.id(), true)) {
                throw MenuPlanService.conflict("MENU_IN_USE");
            }
            menus.softDeleteMenu(current.id(), actor.accountId());
            menus.insertMenuVersion(current.id());
            appendAudit("MENU_DELETE", "DINING_MENU", current.id(), command.requestId());
            menus.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, authorized.restaurantId(),
                    204, "null");
            return null;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    PermanentMenu getPermanentMenu(UUID restaurantId) {
        requirePermission(restaurantId);
        return readPermanentMenu(restaurantId);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    PermanentMenu savePermanentMenu(SavePermanentCommand command) {
        requirePermission(command.restaurantId());
        String operation = "PUT /dining/restaurants/" + command.restaurantId() + "/permanent-menu";
        return savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(command.mutationId() != null, "mutationId");
            byte[] digest = menus.jsonDigest(savePermanentDigestBody(command));
            menus.lockReceipt(actor.accountId(), command.mutationId());
            var existing = menus.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return mapper.readValue(existing.body(), PermanentMenu.class);
            }
            restaurants.findById(command.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            long currentRevision = menus.findPermanentMenu(command.restaurantId())
                    .map(MenuRepository.PermanentMenuRow::revision).orElse(0L);
            checkRevision(command.expectedRevision(), currentRevision);
            var validated = MenuContent.permanentSections(command.sections());
            menus.upsertPermanentMenu(command.restaurantId(), MenuContent.writePermanentContent(mapper, validated),
                    actor.accountId());
            menus.insertPermanentMenuVersion(command.restaurantId());
            appendAudit("PERMANENT_MENU_CHANGE", "DINING_PERMANENT_MENU", command.restaurantId(), command.requestId());
            var result = readPermanentMenu(command.restaurantId());
            menus.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, command.restaurantId(),
                    200, mapper.writeValueAsString(result));
            return result;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    SessionMenuView getSessionMenu(UUID sessionId) {
        DiningSession session = findSession(sessionId);
        requirePermission(session.restaurantId());
        return sessionView(session);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    SessionMenuView saveSessionMenu(SaveSessionMenuCommand command) {
        DiningSession authorized = findSession(command.sessionId());
        requirePermission(authorized.restaurantId());
        String operation = "PUT /dining/sessions/" + command.sessionId() + "/menu";
        return savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(command.mutationId() != null, "mutationId");
            byte[] digest = menus.jsonDigest(saveSessionMenuDigestBody(command));
            menus.lockReceipt(actor.accountId(), command.mutationId());
            var existing = menus.findReceipt(actor.accountId(), command.mutationId()).orElse(null);
            if (existing != null) {
                verifyReplay(existing, operation, digest);
                return mapper.readValue(existing.body(), SessionMenuView.class);
            }
            DiningSession session = sessions.lockSession(command.sessionId())
                    .orElseThrow(() -> new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist."));
            restaurants.findById(session.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            if (!menus.now().isBefore(session.endsAt())) {
                throw MenuPlanService.conflict("SESSION_ENDED");
            }
            var current = sessionState(session.id(), null);
            checkRevision(command.expectedRevision(), current.revision());
            String mode = MenuContent.choice(command.mode(), MenuContent.SESSION_MODES, "mode");
            UUID menuId = "DIFFERENT".equals(mode)
                    ? MenuContent.parseUuid(command.menuId() == null ? null : command.menuId().orElse(null), "menuId")
                    : null;
            if (menuId != null) {
                plan.checkMenu(menuId, session.restaurantId(), session.settings().mealPeriod());
            }
            var changes = MenuContent.changes(command.changes());
            DiningProblem.require("CHANGED".equals(mode) || changes.isEmpty(), "changes");
            if ("CHANGED".equals(mode)) {
                var base = sessionView(session).base().menu();
                DiningProblem.require(base != null && "DISHES".equals(base.format()) && !base.sections().isEmpty(), "mode");
                var effective = MenuContent.projectSections(base.sections(), changes);
                DiningProblem.require(effective.stream().allMatch(s -> s.dishes().size() <= 40)
                        && effective.stream().mapToInt(s -> s.dishes().size()).sum() <= 200, "changes");
            }
            String note = MenuContent.note(command.note() == null ? null : command.note().orElse(null));
            menus.upsertSessionMenu(session.id(), mode, menuId, MenuContent.writeChanges(mapper, changes),
                    note, actor.accountId());
            menus.insertSessionMenuVersion(session.id());
            appendAudit("SESSION_MENU_CHANGE", "DINING_SESSION_MENU", session.id(), command.requestId());
            var result = sessionView(session);
            menus.saveReceipt(actor.accountId(), command.mutationId(), operation, digest, session.restaurantId(),
                    200, mapper.writeValueAsString(result));
            return result;
        });
    }

    PassengerSessionInfo passengerSessionInfo(DiningSession session) {
        String restaurantName = restaurants.findById(session.restaurantId(), false).orElseThrow().name();
        return new PassengerSessionInfo(session.id(), restaurantName, session.settings().date().toString(),
                session.settings().mealPeriod(), session.settings().start().toString(),
                session.settings().end().toString());
    }

    EffectiveMenu effectivePassengerMenu(DiningSession session) {
        var voyage = plan.voyage(session.voyageId());
        var cutoff = plan.cutoff(session.restaurantId(), voyage, session.settings().date(), session.settings().mealPeriod());
        var planRow = menus.findPlanRow(session.restaurantId(), session.voyageId(),
                session.settings().date(), session.settings().mealPeriod(), cutoff).orElse(null);
        var state = sessionState(session.id(), cutoff);
        UUID menuId = "DIFFERENT".equals(state.mode()) ? state.menuId()
                : planRow == null ? null : planRow.menuId();
        var menu = menuId == null ? null : menus.findResolvedMenu(menuId, cutoff).orElse(null);
        var permanent = readPermanentSections(session.restaurantId(), cutoff);
        var changes = "CHANGED".equals(state.mode()) ? MenuContent.readChanges(mapper, state.changesJson()) : List.<DishChange>of();
        var everyDay = MenuContent.projectPermanent(permanent, List.of(), session.settings().mealPeriod());
        var menuBody = menu == null ? null : MenuContent.readMenuBody(mapper, menu.contentJson());
        var sections = menu == null
                ? MenuContent.projectPermanent(permanent, changes, session.settings().mealPeriod())
                : MenuContent.projectSections(menuBody.sections(), changes);
        var notes = new ArrayList<String>();
        if (state.note() != null) {
            notes.add(state.note());
        }
        if (planRow != null && planRow.note() != null) {
            notes.add(planRow.note());
        }
        if (menu != null && menu.note() != null) {
            notes.add(menu.note());
        }
        var file = menuBody == null || menuBody.fileId() == null ? null : files.passengerSummary(menuBody.fileId());
        if (menu == null && sections.isEmpty() && notes.isEmpty()) {
            return null;
        }
        String format = menuId == null ? "DISHES" : findMenu(menuId, true).format();
        return new EffectiveMenu(menu == null ? null : menu.name(), List.copyOf(notes), format, sections, file,
                menu == null ? List.of() : everyDay);
    }

    private MenuDetail saveMenu(MenuRow current, UUID restaurantId, Long expectedRevision, String rawName,
            String rawMeal, String rawFormat, Optional<List<SectionInput>> rawSections, Optional<String> rawFileId,
            Optional<String> rawNote, UUID requestId) {
        String name = MenuContent.menuName(rawName);
        String meal = MenuContent.choice(rawMeal, MenuContent.MEALS, "mealPeriod");
        String format = current == null ? MenuContent.choice(rawFormat, MenuContent.FORMATS, "format") : current.format();
        UUID id = current == null ? menus.nextUuid() : current.id();
        if (current != null) {
            checkRevision(expectedRevision, current.revision());
            if (!meal.equals(current.mealPeriod())
                    && (menus.hasAnyPlanEntryForMenu(id) || menus.isDifferentMenuInUse(id, false))) {
                throw MenuPlanService.conflict("MENU_IN_USE");
            }
        }
        if (menus.existsActiveMenuWithName(restaurantId, name, id)) {
            throw MenuPlanService.conflict("MENU_NAME_TAKEN");
        }
        // Every screen calls the restaurant's fixed menu "the permanent menu", so a library menu cannot use that name (developer decision, 23 November 2026).
        if ("permanent menu".equals(name.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT))) {
            throw MenuPlanService.conflict("MENU_NAME_RESERVED");
        }
        // Save to library needs the checked file of a new file menu. Publish changes on a file menu can also publish its ready replacement file.
        boolean hasFileId = rawFileId != null && rawFileId.isPresent();
        UUID readyFile = "FILE".equals(format) && (current == null || hasFileId)
                ? MenuContent.parseUuid(hasFileId ? rawFileId.get() : null, "fileId")
                : null;
        if (readyFile != null && current != null) {
            files.requireReady(id, readyFile);
        }
        String contentJson;
        if ("DISHES".equals(format)) {
            var validated = MenuContent.librarySections(rawSections == null ? null : rawSections.orElse(null));
            contentJson = MenuContent.writeLibraryContent(mapper, validated);
        } else if (readyFile != null) {
            contentJson = MenuContent.writeFileContent(mapper, readyFile);
        } else {
            contentJson = current.contentJson();
        }
        String note = MenuContent.note(rawNote == null ? null : rawNote.orElse(null));
        var actor = access.currentActor();
        if (current == null) {
            menus.insertMenu(id, restaurantId, name, meal, format, contentJson, note, actor.accountId());
            if (readyFile != null) {
                files.attach(restaurantId, id, readyFile);
            }
        } else {
            menus.updateMenu(id, name, meal, contentJson, note, actor.accountId());
        }
        menus.insertMenuVersion(id);
        appendAudit(current == null ? "MENU_CREATE" : "MENU_CHANGE", "DINING_MENU", id, requestId);
        if (readyFile != null) {
            files.recordPublished(readyFile, actor, requestId);
        }
        return menuView(id, null);
    }

    private MenuSummary summary(UUID menuId, UUID voyageId) {
        MenuRow row = findMenu(menuId, true);
        var body = MenuContent.readMenuBody(mapper, row.contentJson());
        var usage = plan.usage(menuId);
        FileSummary file = body.fileId() == null ? null : files.summary(body.fileId());
        var plannedDates = usage.stream()
                .filter(item -> voyageId != null && voyageId.equals(item.voyageId()))
                .map(UsageItem::date)
                .toList();
        long otherVoyageDateCount = usage.stream()
                .filter(item -> !Objects.equals(voyageId, item.voyageId()))
                .count();
        return new MenuSummary(menuId, row.name(), row.mealPeriod(), row.format(), body.dishCount(), file,
                row.note() != null, plannedDates, otherVoyageDateCount, row.updatedAt().toString(),
                access.displayName(row.updatedBy()),
                usage.isEmpty() && !menus.isDifferentMenuInUse(menuId, true), row.revision());
    }

    private MenuDetail menuView(UUID menuId, UUID voyageId) {
        MenuRow row = findMenu(menuId, true);
        var body = MenuContent.readMenuBody(mapper, row.contentJson());
        var summary = summary(menuId, voyageId);
        var usage = plan.usage(menuId);
        var affected = menus.findAffectedSessions(menuId).stream()
                .map(item -> new AffectedSession(item.sessionId(), item.sessionDate().toString(),
                        item.localStart(), item.localEnd()))
                .toList();
        return new MenuDetail(summary, body.sections(), row.note(), usage, affected,
                files.latest(menuId, "CHECKING", false),
                files.latest(menuId, "FAILED", true),
                files.latest(menuId, "PASSED", true));
    }

    private PermanentMenu readPermanentMenu(UUID restaurantId) {
        var row = menus.findPermanentMenu(restaurantId).orElse(null);
        if (row == null) {
            return new PermanentMenu(List.of(), 0, null, null);
        }
        return new PermanentMenu(MenuContent.readPermanentSections(mapper, row.contentJson()),
                row.revision(), row.updatedAt().toString(), access.displayName(row.updatedBy()));
    }

    private SessionMenuView sessionView(DiningSession session) {
        var voyage = plan.voyage(session.voyageId());
        var cutoff = plan.cutoff(session.restaurantId(), voyage, session.settings().date(), session.settings().mealPeriod());
        var state = sessionState(session.id(), cutoff);
        var planRow = menus.findPlanRow(session.restaurantId(), voyage.id(),
                session.settings().date(), session.settings().mealPeriod(), cutoff).orElse(null);
        var baseMenu = planRow == null || planRow.menuId() == null ? null
                : menus.findResolvedMenu(planRow.menuId(), cutoff).orElse(null);
        var permanent = readPermanentSections(session.restaurantId(), cutoff);
        var permanentForMeal = MenuContent.filterPermanentForMeal(permanent, session.settings().mealPeriod());
        SessionBase base;
        if (baseMenu != null) {
            var body = MenuContent.readMenuBody(mapper, baseMenu.contentJson());
            String format = findMenu(planRow.menuId(), true).format();
            String fileType = body.fileId() == null ? null : files.detectedType(body.fileId());
            base = new SessionBase("PLANNED", new BaseMenu(planRow.menuId(), baseMenu.name(), format,
                    body.sections(), fileType));
        } else if (!permanentForMeal.isEmpty()) {
            base = new SessionBase("PERMANENT", new BaseMenu(null, null, "DISHES", permanentForMeal, null));
        } else {
            base = new SessionBase("NONE", null);
        }
        var info = new StaffSessionInfo(session.id(), session.restaurantId(), session.voyageId(),
                session.settings().date().toString(), session.settings().mealPeriod(),
                session.settings().start().toString(), session.settings().end().toString());
        return new SessionMenuView(info, base, state.mode(), state.menuId(),
                MenuContent.readChanges(mapper, state.changesJson()), state.note(),
                effectivePassengerMenu(session), menus.now().isBefore(session.endsAt()), state.revision());
    }

    private List<PermanentSection> readPermanentSections(UUID restaurantId, Instant cutoff) {
        return MenuContent.readPermanentSections(mapper, menus.findPermanentContentJson(restaurantId, cutoff).orElse(null));
    }

    private SessionMenuRow sessionState(UUID sessionId, Instant cutoff) {
        return menus.findSessionMenuState(sessionId, cutoff)
                .orElse(new SessionMenuRow("PLANNED", null, "[]", null, 0L));
    }

    private UUID optionalVoyage(String voyageIdParam) {
        return voyageIdParam == null ? null : plan.voyage(MenuContent.parseUuid(voyageIdParam, "voyageId")).id();
    }

    private MenuRow findMenu(UUID menuId, boolean includeDeleted) {
        return menus.findMenuById(menuId, includeDeleted)
                .orElseThrow(() -> new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist."));
    }

    private DiningSession findSession(UUID sessionId) {
        return sessions.findById(sessionId, false)
                .orElseThrow(() -> new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist."));
    }

    private void requirePermission(UUID restaurantId) {
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, restaurantId), PERMISSION);
    }

    private void appendAudit(String action, String targetType, UUID targetId, UUID requestId) {
        var actor = access.currentActor();
        audit.append(new AuditEventDetails(menus.now(), actor.accountId(), actor.staffId(),
                action, targetType, targetId.toString(), "SUCCESS", requestId, null));
    }

    private static void checkRevision(Long expectedRevision, long actualRevision) {
        DiningProblem.require(expectedRevision != null && expectedRevision >= 0, "expectedRevision");
        if (expectedRevision != actualRevision) {
            throw MenuPlanService.conflict("REVISION_CONFLICT");
        }
    }

    private static void verifyReplay(MenuRepository.Receipt receipt, String operation, byte[] digest) {
        if (!operation.equals(receipt.operation()) || !MessageDigest.isEqual(digest, receipt.digest())) {
            throw MenuPlanService.conflict("REQUEST_ID_REUSED");
        }
    }

    static Map<String, Object> createMenuDigestBody(CreateMenuCommand command) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", command.mutationId().toString());
        if (command.name() != null) {
            body.put("name", command.name());
        }
        if (command.mealPeriod() != null) {
            body.put("mealPeriod", command.mealPeriod());
        }
        if (command.format() != null) {
            body.put("format", command.format());
        }
        if (command.sections() != null) {
            body.put("sections", sectionsToDigestList(command.sections().orElse(null), false));
        }
        if (command.fileId() != null) {
            body.put("fileId", command.fileId().orElse(null));
        }
        if (command.note() != null) {
            body.put("note", command.note().orElse(null));
        }
        return body;
    }

    static Map<String, Object> changeMenuDigestBody(ChangeMenuCommand command) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", command.mutationId().toString());
        if (command.expectedRevision() != null) {
            body.put("expectedRevision", command.expectedRevision());
        }
        if (command.name() != null) {
            body.put("name", command.name());
        }
        if (command.mealPeriod() != null) {
            body.put("mealPeriod", command.mealPeriod());
        }
        if (command.sections() != null) {
            body.put("sections", sectionsToDigestList(command.sections().orElse(null), false));
        }
        if (command.fileId() != null) {
            body.put("fileId", command.fileId().orElse(null));
        }
        if (command.note() != null) {
            body.put("note", command.note().orElse(null));
        }
        return body;
    }

    static Map<String, Object> savePermanentDigestBody(SavePermanentCommand command) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", command.mutationId().toString());
        if (command.expectedRevision() != null) {
            body.put("expectedRevision", command.expectedRevision());
        }
        if (command.sections() != null) {
            body.put("sections", sectionsToDigestList(command.sections(), true));
        }
        return body;
    }

    static Map<String, Object> saveSessionMenuDigestBody(SaveSessionMenuCommand command) {
        var body = new LinkedHashMap<String, Object>();
        body.put("mutationId", command.mutationId().toString());
        if (command.expectedRevision() != null) {
            body.put("expectedRevision", command.expectedRevision());
        }
        if (command.mode() != null) {
            body.put("mode", command.mode());
        }
        if (command.menuId() != null) {
            body.put("menuId", command.menuId().orElse(null));
        }
        if (command.changes() != null) {
            body.put("changes", command.changes().stream().map(change -> {
                if (change == null) {
                    return null;
                }
                var map = new LinkedHashMap<String, Object>();
                if (change.type() != null) {
                    map.put("type", change.type());
                }
                if (change.dishId() != null) {
                    map.put("dishId", change.dishId());
                }
                if (change.sectionId() != null) {
                    map.put("sectionId", change.sectionId());
                }
                if (change.name() != null) {
                    map.put("name", change.name());
                }
                if (change.description() != null) {
                    map.put("description", change.description());
                }
                return map;
            }).toList());
        }
        if (command.note() != null) {
            body.put("note", command.note().orElse(null));
        }
        return body;
    }

    private static List<Map<String, Object>> sectionsToDigestList(List<SectionInput> sections, boolean permanent) {
        if (sections == null) {
            return null;
        }
        return sections.stream().<Map<String, Object>>map(section -> {
            if (section == null) {
                return null;
            }
            var map = new LinkedHashMap<String, Object>();
            if (section.id() != null) {
                map.put("id", section.id());
            }
            if (section.name() != null) {
                map.put("name", section.name());
            }
            if (permanent && section.meals() != null) {
                map.put("meals", section.meals());
            }
            if (section.dishes() != null) {
                map.put("dishes", section.dishes().stream().map(dish -> {
                    if (dish == null) {
                        return null;
                    }
                    var d = new LinkedHashMap<String, Object>();
                    if (dish.id() != null) {
                        d.put("id", dish.id());
                    }
                    if (dish.name() != null) {
                        d.put("name", dish.name());
                    }
                    if (dish.description() != null) {
                        d.put("description", dish.description());
                    }
                    return d;
                }).toList());
            }
            return map;
        }).toList();
    }
}
