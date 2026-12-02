package com.cruiseportal.dining.menu;

import com.cruiseportal.ApiError;
import com.cruiseportal.DeferredTransfer;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.dining.DiningJson;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.menu.MenuContent.ChangeInput;
import com.cruiseportal.dining.menu.MenuContent.Dish;
import com.cruiseportal.dining.menu.MenuContent.DishChange;
import com.cruiseportal.dining.menu.MenuContent.DishInput;
import com.cruiseportal.dining.menu.MenuContent.PermanentSection;
import com.cruiseportal.dining.menu.MenuContent.PublicDish;
import com.cruiseportal.dining.menu.MenuContent.PublicSection;
import com.cruiseportal.dining.menu.MenuContent.Section;
import com.cruiseportal.dining.menu.MenuContent.SectionInput;
import com.cruiseportal.dining.menu.MenuFileService.FileSummary;
import com.cruiseportal.dining.menu.MenuFileService.UploadCommand;
import com.cruiseportal.dining.menu.MenuPlanService.CellMenu;
import com.cruiseportal.dining.menu.MenuPlanService.CellSessionChange;
import com.cruiseportal.dining.menu.MenuPlanService.MenuPlan;
import com.cruiseportal.dining.menu.MenuPlanService.PlanCell;
import com.cruiseportal.dining.menu.MenuPlanService.PlanDayRow;
import com.cruiseportal.dining.menu.MenuPlanService.RemovePlanCellCommand;
import com.cruiseportal.dining.menu.MenuPlanService.RotationApplyCommand;
import com.cruiseportal.dining.menu.MenuPlanService.RotationItem;
import com.cruiseportal.dining.menu.MenuPlanService.RotationPreviewCommand;
import com.cruiseportal.dining.menu.MenuPlanService.RotationResult;
import com.cruiseportal.dining.menu.MenuPlanService.SetPlanCellCommand;
import com.cruiseportal.dining.menu.MenuPlanService.UsageItem;
import com.cruiseportal.dining.menu.MenuService.AffectedSession;
import com.cruiseportal.dining.menu.MenuService.BaseMenu;
import com.cruiseportal.dining.menu.MenuService.ChangeMenuCommand;
import com.cruiseportal.dining.menu.MenuService.CreateMenuCommand;
import com.cruiseportal.dining.menu.MenuService.DeleteMenuCommand;
import com.cruiseportal.dining.menu.MenuService.EffectiveMenu;
import com.cruiseportal.dining.menu.MenuService.MenuDetail;
import com.cruiseportal.dining.menu.MenuService.MenuSummary;
import com.cruiseportal.dining.menu.MenuService.PermanentMenu;
import com.cruiseportal.dining.menu.MenuService.SavePermanentCommand;
import com.cruiseportal.dining.menu.MenuService.SaveSessionMenuCommand;
import com.cruiseportal.dining.menu.MenuService.SessionBase;
import com.cruiseportal.dining.menu.MenuService.SessionMenuView;
import com.cruiseportal.dining.menu.MenuService.StaffSessionInfo;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/** Staff dining menu, permanent menu, menu plan, session menu, and two-phase file routes (D-01-D-02). */
@RestController
@RequestMapping(value = "/api/v1/staff/dining", produces = MediaType.APPLICATION_JSON_VALUE)
class StaffMenuController {
    record DishRequest(
            @JsonDeserialize(using = DiningJson.StrictNullableString.class) String id,
            @JsonDeserialize(using = DiningJson.StrictString.class) String name,
            @JsonDeserialize(using = DiningJson.StrictNullableString.class) String description) {}

    record SectionRequest(
            @JsonDeserialize(using = DiningJson.StrictNullableString.class) String id,
            @JsonDeserialize(using = DiningJson.StrictString.class) String name,
            List<String> meals,
            List<DishRequest> dishes) {}

    record ChangeRequest(
            @JsonDeserialize(using = DiningJson.StrictString.class) String type,
            @JsonDeserialize(using = DiningJson.StrictNullableString.class) String dishId,
            @JsonDeserialize(using = DiningJson.StrictNullableString.class) String sectionId,
            @JsonDeserialize(using = DiningJson.StrictNullableString.class) String name,
            @JsonDeserialize(using = DiningJson.StrictNullableString.class) String description) {}

    record CreateMenuRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictString.class) String name,
            @JsonDeserialize(using = DiningJson.StrictString.class) String mealPeriod,
            @JsonDeserialize(using = DiningJson.StrictString.class) String format,
            @JsonDeserialize(using = PresentSectionList.class) Optional<List<SectionRequest>> sections,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> fileId,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> note) {}

    record ChangeMenuRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictLong.class) Long expectedRevision,
            @JsonDeserialize(using = DiningJson.StrictString.class) String name,
            @JsonDeserialize(using = DiningJson.StrictString.class) String mealPeriod,
            @JsonDeserialize(using = PresentSectionList.class) Optional<List<SectionRequest>> sections,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> fileId,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> note) {}

    record DeleteMenuRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictLong.class) Long expectedRevision) {}

    record SavePermanentMenuRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictLong.class) Long expectedRevision,
            List<SectionRequest> sections) {}

    record SetPlanCellRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID voyageId,
            @JsonDeserialize(using = DiningJson.StrictString.class) String date,
            @JsonDeserialize(using = DiningJson.StrictString.class) String mealPeriod,
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID menuId,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> note,
            @JsonDeserialize(using = DiningJson.PresentLong.class) Optional<Long> expectedRevision) {}

    record RemovePlanCellRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID voyageId,
            @JsonDeserialize(using = DiningJson.StrictString.class) String date,
            @JsonDeserialize(using = DiningJson.StrictString.class) String mealPeriod,
            @JsonDeserialize(using = DiningJson.PresentLong.class) Optional<Long> expectedRevision) {}

    record PreviewMenuRotationRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID voyageId,
            @JsonDeserialize(using = DiningJson.StrictString.class) String mealPeriod,
            @JsonDeserialize(using = DiningJson.StrictString.class) String startDate,
            List<String> menuIds) {}

    record ApplyMenuRotationRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID voyageId,
            @JsonDeserialize(using = DiningJson.StrictString.class) String mealPeriod,
            @JsonDeserialize(using = DiningJson.StrictString.class) String startDate,
            List<String> menuIds) {}

    record SaveSessionMenuRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictLong.class) Long expectedRevision,
            @JsonDeserialize(using = DiningJson.StrictString.class) String mode,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> menuId,
            List<ChangeRequest> changes,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> note) {}

    record MenuFileActionRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId) {}

    record MenuFileUploadRequest(
            @Schema(type = "string", format = "binary", requiredMode = Schema.RequiredMode.REQUIRED) byte[] file,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID mutationId) {}

    record MenuFileResponse(UUID id, String status, String failureReason, String detectedType, long sizeBytes,
            Integer pages, String originalName, String createdAt, String createdByName) {}

    record DishResponse(String id, String name, String description) {}

    record SectionResponse(String id, String name, List<DishResponse> dishes) {}

    record PermanentSectionResponse(String id, String name, List<String> meals, List<DishResponse> dishes) {}

    record MenuUsageResponse(UUID voyageId, String voyageName, String date, String mealPeriod) {}

    record MenuAffectedSessionResponse(UUID sessionId, String date, String localStart, String localEnd) {}

    record MenuSummaryResponse(UUID id, String name, String mealPeriod, String format, int dishCount,
            MenuFileResponse file, boolean hasNote, List<String> plannedDates, long otherVoyageDateCount,
            String updatedAt, String updatedByName, boolean deletable, long revision) {}

    record MenuListResponse(List<MenuSummaryResponse> items) {}

    record MenuResponse(UUID id, String name, String mealPeriod, String format, int dishCount,
            MenuFileResponse file, boolean hasNote, List<String> plannedDates, long otherVoyageDateCount,
            String updatedAt, String updatedByName, boolean deletable, long revision, List<SectionResponse> sections,
            String note, List<MenuUsageResponse> usage, List<MenuAffectedSessionResponse> sessionsWithChanges,
            MenuFileResponse pendingFile, MenuFileResponse lastFailedFile, MenuFileResponse readyFile) {}

    record PermanentMenuResponse(List<PermanentSectionResponse> sections, long revision, String updatedAt,
            String updatedByName) {}

    record MenuPlanVoyageResponse(UUID id, String name, LocalDate startDate, LocalDate endDate, String status,
            String shipTimezone) {}

    record MenuPlanCellMenuResponse(UUID id, String name, String format, int dishCount, String fileType,
            boolean hasNote) {}

    record MenuPlanSessionChangeResponse(UUID sessionId, String localStart, String mode, UUID menuId,
            String menuName, boolean hasNote) {}

    record MenuPlanCellResponse(MenuPlanCellMenuResponse menu, String note, Long revision, boolean editable,
            boolean served, boolean hasSessions, List<MenuPlanSessionChangeResponse> sessionsWithChanges) {}

    record MenuPlanRowResponse(String date, Map<String, MenuPlanCellResponse> meals) {}

    record MenuPlanResponse(MenuPlanVoyageResponse voyage, String today, String windowEnd,
            List<MenuPlanRowResponse> rows) {}

    record MenuRotationItemResponse(String date, UUID menuId, String menuName, String result, String reason,
            List<String> removesChangesAt, List<String> followsPlanAt) {}

    record MenuRotationResponse(List<MenuRotationItemResponse> items) {}

    record SessionMenuInfoResponse(UUID id, UUID restaurantId, UUID voyageId, String sessionDate, String mealPeriod,
            String localStart, String localEnd) {}

    record SessionMenuBaseMenuResponse(UUID id, String name, String format, List<SectionResponse> sections,
            String fileType) {}

    record SessionMenuBaseResponse(String kind, SessionMenuBaseMenuResponse menu) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SessionMenuChangeResponse(String type, String dishId, String sectionId, String name, String description) {}

    record PublicDishResponse(String name, String description) {}

    record PublicSectionResponse(String name, List<PublicDishResponse> dishes) {}

    record PassengerMenuFileResponse(UUID id, String detectedType, long sizeBytes, Integer pages) {}

    record EffectiveMenuResponse(String name, List<String> notes, String format, List<PublicSectionResponse> sections,
            PassengerMenuFileResponse file, List<PublicSectionResponse> everyDay) {}

    record SessionMenuResponse(SessionMenuInfoResponse session, SessionMenuBaseResponse base, String mode,
            UUID menuId, List<SessionMenuChangeResponse> changes, String note, EffectiveMenuResponse effective,
            boolean editable, long revision) {}

    private final MenuService menus;
    private final MenuPlanService plans;
    private final MenuFileService files;

    StaffMenuController(MenuService menus, MenuPlanService plans, MenuFileService files) {
        this.menus = menus;
        this.plans = plans;
        this.files = files;
    }

    @GetMapping("/restaurants/{restaurantId}/menus")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "List library menus of a restaurant")
    MenuListResponse listMenus(@PathVariable UUID restaurantId, @RequestParam(required = false) String voyageId) {
        return new MenuListResponse(menus.listMenus(restaurantId, voyageId).stream()
                .map(StaffMenuController::menuSummary).toList());
    }

    @PostMapping("/restaurants/{restaurantId}/menus")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Create a library menu", responses = @ApiResponse(responseCode = "201", description = "Created"))
    ResponseEntity<MenuResponse> createMenu(@PathVariable UUID restaurantId,
            @RequestBody CreateMenuRequest request, HttpServletRequest http) {
        var result = menus.createMenu(new CreateMenuCommand(
                restaurantId, request.mutationId(), request.name(), request.mealPeriod(), request.format(),
                toSectionInputs(request.sections()), request.fileId(), request.note(), requestId(http)));
        return ResponseEntity.status(result.status()).body(menuDetail(result.menu()));
    }

    @GetMapping("/menus/{menuId}")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Read a library menu")
    MenuResponse getMenu(@PathVariable UUID menuId, @RequestParam(required = false) String voyageId) {
        return menuDetail(menus.getMenu(menuId, voyageId));
    }

    @PutMapping("/menus/{menuId}")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Update a library menu")
    MenuResponse changeMenu(@PathVariable UUID menuId, @RequestBody ChangeMenuRequest request, HttpServletRequest http) {
        return menuDetail(menus.changeMenu(new ChangeMenuCommand(
                menuId, request.mutationId(), request.expectedRevision(), request.name(), request.mealPeriod(),
                toSectionInputs(request.sections()), request.fileId(), request.note(), requestId(http))));
    }

    @PostMapping("/menus/{menuId}/delete")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Soft-delete an unused library menu", responses = @ApiResponse(responseCode = "204", description = "Deleted"))
    ResponseEntity<Void> deleteMenu(@PathVariable UUID menuId, @RequestBody DeleteMenuRequest request,
            HttpServletRequest http) {
        menus.deleteMenu(new DeleteMenuCommand(menuId, request.mutationId(), request.expectedRevision(), requestId(http)));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/restaurants/{restaurantId}/menu-files")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Upload a menu file for a new file menu",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                            schema = @Schema(implementation = MenuFileUploadRequest.class))),
            responses = @ApiResponse(responseCode = "202", description = "Accepted",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = MenuFileResponse.class))))
    ResponseEntity<MenuFileResponse> uploadNewMenuFile(@PathVariable UUID restaurantId, HttpServletRequest http) {
        UUID reqId = requestId(http);
        UUID actorAccountId = files.authorizeUploadForRestaurant(restaurantId, reqId);
        http.setAttribute(DeferredTransfer.ATTRIBUTE, new DeferredTransfer.Upload(
                input -> files.stageUpload(actorAccountId, restaurantId, false, input.mutationId(), input.content()),
                staged -> completeUpload(new UploadCommand(restaurantId, false, staged.mutationId(),
                        staged.content(), staged.filename(), staged.stagedKey(), reqId), reqId),
                files::discardStagedUpload,
                files::queueOrphanDeletion));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/menus/{menuId}/file")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Upload a replacement file for a file menu",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = MediaType.MULTIPART_FORM_DATA_VALUE,
                            schema = @Schema(implementation = MenuFileUploadRequest.class))),
            responses = @ApiResponse(responseCode = "202", description = "Accepted",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = MenuFileResponse.class))))
    ResponseEntity<MenuFileResponse> uploadReplacementFile(@PathVariable UUID menuId, HttpServletRequest http) {
        UUID reqId = requestId(http);
        UUID actorAccountId = files.authorizeUploadForMenu(menuId, reqId);
        http.setAttribute(DeferredTransfer.ATTRIBUTE, new DeferredTransfer.Upload(
                input -> files.stageUpload(actorAccountId, menuId, true, input.mutationId(), input.content()),
                staged -> completeUpload(new UploadCommand(menuId, true, staged.mutationId(),
                        staged.content(), staged.filename(), staged.stagedKey(), reqId), reqId),
                files::discardStagedUpload,
                files::queueOrphanDeletion));
        return ResponseEntity.noContent().build();
    }

    @GetMapping(value = "/menu-files/{fileId}", produces = {
            MediaType.APPLICATION_PDF_VALUE, MediaType.IMAGE_PNG_VALUE, MediaType.IMAGE_JPEG_VALUE})
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Download a private menu file",
            responses = @ApiResponse(responseCode = "200", description = "Private menu file with safe response headers",
                    content = {
                            @Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = @Schema(type = "string", format = "binary")),
                            @Content(mediaType = MediaType.IMAGE_PNG_VALUE, schema = @Schema(type = "string", format = "binary")),
                            @Content(mediaType = MediaType.IMAGE_JPEG_VALUE, schema = @Schema(type = "string", format = "binary"))
                    }))
    ResponseEntity<byte[]> downloadMenuFile(@PathVariable UUID fileId, HttpServletRequest http) {
        UUID reqId = requestId(http);
        var prepared = files.prepareStaffDownload(fileId);
        http.setAttribute(DeferredTransfer.ATTRIBUTE, new DeferredTransfer.Download(
                () -> files.fetchBytes(prepared.objectKey()),
                bytes -> completeDownload(fileId, bytes, reqId)));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/menu-files/{fileId}/status")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Read the check status of a menu file")
    MenuFileResponse menuFileStatus(@PathVariable UUID fileId) {
        return menuFile(files.status(fileId));
    }

    @PostMapping("/menu-files/{fileId}/cancel")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Cancel a running menu file check")
    MenuFileResponse cancelMenuFile(@PathVariable UUID fileId, @RequestBody MenuFileActionRequest request,
            HttpServletRequest http) {
        return menuFile(files.cancel(fileId, request.mutationId(), requestId(http)));
    }

    @PostMapping("/menu-files/{fileId}/dismiss")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Dismiss a ready unpublished menu file")
    MenuFileResponse dismissMenuFile(@PathVariable UUID fileId, @RequestBody MenuFileActionRequest request,
            HttpServletRequest http) {
        return menuFile(files.dismiss(fileId, request.mutationId(), requestId(http)));
    }

    @GetMapping("/restaurants/{restaurantId}/permanent-menu")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Read the permanent menu of a restaurant")
    PermanentMenuResponse getPermanentMenu(@PathVariable UUID restaurantId) {
        return permanentMenu(menus.getPermanentMenu(restaurantId));
    }

    @PutMapping("/restaurants/{restaurantId}/permanent-menu")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Save the permanent menu of a restaurant")
    PermanentMenuResponse savePermanentMenu(@PathVariable UUID restaurantId,
            @RequestBody SavePermanentMenuRequest request, HttpServletRequest http) {
        return permanentMenu(menus.savePermanentMenu(new SavePermanentCommand(
                restaurantId, request.mutationId(), request.expectedRevision(),
                toSectionInputList(request.sections()), requestId(http))));
    }

    @GetMapping("/restaurants/{restaurantId}/menu-plan")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Read the menu plan for a restaurant and voyage")
    MenuPlanResponse getMenuPlan(@PathVariable UUID restaurantId, @RequestParam(required = false) String voyageId) {
        return menuPlan(plans.getPlan(restaurantId, voyageId));
    }

    @PutMapping("/restaurants/{restaurantId}/menu-plan/cells")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Set a menu plan cell")
    MenuPlanCellResponse setMenuPlanCell(@PathVariable UUID restaurantId, @RequestBody SetPlanCellRequest request,
            HttpServletRequest http) {
        return planCell(plans.setCell(new SetPlanCellCommand(
                restaurantId, request.mutationId(), request.voyageId(), request.date(), request.mealPeriod(),
                request.menuId(), request.note(), request.expectedRevision(), requestId(http))));
    }

    @PostMapping("/restaurants/{restaurantId}/menu-plan/cells/remove")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Remove a menu plan cell")
    MenuPlanCellResponse removeMenuPlanCell(@PathVariable UUID restaurantId, @RequestBody RemovePlanCellRequest request,
            HttpServletRequest http) {
        return planCell(plans.removeCell(new RemovePlanCellCommand(
                restaurantId, request.mutationId(), request.voyageId(), request.date(), request.mealPeriod(),
                request.expectedRevision(), requestId(http))));
    }

    @PostMapping("/restaurants/{restaurantId}/menu-plan/rotation-preview")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Preview a menu rotation across voyage dates")
    MenuRotationResponse previewMenuRotation(@PathVariable UUID restaurantId,
            @RequestBody PreviewMenuRotationRequest request) {
        return rotation(plans.previewRotation(new RotationPreviewCommand(
                restaurantId, request.voyageId(), request.mealPeriod(), request.startDate(), request.menuIds())));
    }

    @PostMapping("/restaurants/{restaurantId}/menu-plan/rotation")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Apply a menu rotation across voyage dates")
    MenuRotationResponse applyMenuRotation(@PathVariable UUID restaurantId,
            @RequestBody ApplyMenuRotationRequest request, HttpServletRequest http) {
        return rotation(plans.applyRotation(new RotationApplyCommand(
                restaurantId, request.mutationId(), request.voyageId(), request.mealPeriod(),
                request.startDate(), request.menuIds(), requestId(http))));
    }

    @GetMapping("/sessions/{sessionId}/menu")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Read the menu configuration of a dining session")
    SessionMenuResponse getSessionMenu(@PathVariable UUID sessionId) {
        return sessionMenu(menus.getSessionMenu(sessionId));
    }

    @PutMapping("/sessions/{sessionId}/menu")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Save the menu configuration of a dining session")
    SessionMenuResponse saveSessionMenu(@PathVariable UUID sessionId, @RequestBody SaveSessionMenuRequest request,
            HttpServletRequest http) {
        return sessionMenu(menus.saveSessionMenu(new SaveSessionMenuCommand(
                sessionId, request.mutationId(), request.expectedRevision(), request.mode(), request.menuId(),
                toChangeInputs(request.changes()), request.note(), requestId(http))));
    }

    private DeferredTransfer.Result completeUpload(UploadCommand command, UUID requestId) {
        try {
            var result = files.completeUpload(command);
            return new DeferredTransfer.Result(result.status(), menuFile(result.file()),
                    result.replayed() && command.stagedKey() != null);
        } catch (DiningProblem problem) {
            return new DeferredTransfer.Result(problem.status(), problem.toApiError(requestId),
                    command.stagedKey() != null);
        } catch (AccessDeniedException denied) {
            return new DeferredTransfer.Result(403, ApiError.of("ACCESS_DENIED",
                    "You do not have access to this operation.", requestId), command.stagedKey() != null);
        }
    }

    private DeferredTransfer.Result completeDownload(UUID fileId, byte[] bytes, UUID requestId) {
        try {
            var refreshed = files.prepareStaffDownload(fileId);
            return new DeferredTransfer.Result(200, bytes, refreshed.headers());
        } catch (DiningProblem problem) {
            return new DeferredTransfer.Result(problem.status(), problem.toApiError(requestId));
        } catch (AccessDeniedException denied) {
            return new DeferredTransfer.Result(403, ApiError.of("ACCESS_DENIED",
                    "You do not have access to this operation.", requestId));
        }
    }

    private static Optional<List<SectionInput>> toSectionInputs(Optional<List<SectionRequest>> source) {
        if (source == null) {
            return null;
        }
        return source.map(StaffMenuController::toSectionInputList);
    }

    private static List<SectionInput> toSectionInputList(List<SectionRequest> source) {
        if (source == null) {
            return null;
        }
        return source.stream().map(section -> section == null ? null : new SectionInput(
                section.id(), section.name(), section.meals(),
                section.dishes() == null ? null : section.dishes().stream()
                        .map(dish -> dish == null ? null : new DishInput(dish.id(), dish.name(), dish.description()))
                        .toList())).toList();
    }

    private static List<ChangeInput> toChangeInputs(List<ChangeRequest> source) {
        if (source == null) {
            return null;
        }
        return source.stream().map(change -> change == null ? null : new ChangeInput(
                change.type(), change.dishId(), change.sectionId(), change.name(), change.description())).toList();
    }

    private static MenuFileResponse menuFile(FileSummary source) {
        return source == null ? null : new MenuFileResponse(source.id(), source.status(), source.failureReason(),
                source.detectedType(), source.sizeBytes(), source.pages(), source.originalName(),
                source.createdAt(), source.createdByName());
    }

    private static MenuSummaryResponse menuSummary(MenuSummary source) {
        return new MenuSummaryResponse(source.id(), source.name(), source.mealPeriod(), source.format(),
                source.dishCount(), menuFile(source.file()), source.hasNote(), source.plannedDates(),
                source.otherVoyageDateCount(), source.updatedAt(), source.updatedByName(),
                source.deletable(), source.revision());
    }

    private static MenuResponse menuDetail(MenuDetail source) {
        var s = source.summary();
        return new MenuResponse(s.id(), s.name(), s.mealPeriod(), s.format(), s.dishCount(),
                menuFile(s.file()), s.hasNote(), s.plannedDates(), s.otherVoyageDateCount(),
                s.updatedAt(), s.updatedByName(), s.deletable(), s.revision(),
                sections(source.sections()), source.note(),
                source.usage().stream().map(StaffMenuController::usage).toList(),
                source.sessionsWithChanges().stream().map(StaffMenuController::affected).toList(),
                menuFile(source.pendingFile()), menuFile(source.lastFailedFile()), menuFile(source.readyFile()));
    }

    private static List<SectionResponse> sections(List<Section> source) {
        return source.stream().map(section -> new SectionResponse(
                section.id(), section.name(),
                section.dishes().stream().map(StaffMenuController::dish).toList())).toList();
    }

    private static DishResponse dish(Dish source) {
        return new DishResponse(source.id(), source.name(), source.description());
    }

    private static MenuUsageResponse usage(UsageItem source) {
        return new MenuUsageResponse(source.voyageId(), source.voyageName(), source.date(), source.mealPeriod());
    }

    private static MenuAffectedSessionResponse affected(AffectedSession source) {
        return new MenuAffectedSessionResponse(source.sessionId(), source.date(), source.localStart(), source.localEnd());
    }

    private static PermanentMenuResponse permanentMenu(PermanentMenu source) {
        return new PermanentMenuResponse(
                source.sections().stream().map(StaffMenuController::permanentSection).toList(),
                source.revision(), source.updatedAt(), source.updatedByName());
    }

    private static PermanentSectionResponse permanentSection(PermanentSection source) {
        return new PermanentSectionResponse(source.id(), source.name(), source.meals(),
                source.dishes().stream().map(StaffMenuController::dish).toList());
    }

    private static MenuPlanResponse menuPlan(MenuPlan source) {
        return new MenuPlanResponse(voyage(source.voyage()), source.today(), source.windowEnd(),
                source.rows().stream().map(StaffMenuController::planRow).toList());
    }

    private static MenuPlanVoyageResponse voyage(Schedule source) {
        return new MenuPlanVoyageResponse(source.id(), source.name(), source.startDate(), source.endDate(),
                source.status(), source.shipTimezone());
    }

    private static MenuPlanRowResponse planRow(PlanDayRow source) {
        var meals = new LinkedHashMap<String, MenuPlanCellResponse>();
        source.meals().forEach((meal, cell) -> meals.put(meal, planCell(cell)));
        return new MenuPlanRowResponse(source.date(), meals);
    }

    private static MenuPlanCellResponse planCell(PlanCell source) {
        return new MenuPlanCellResponse(
                cellMenu(source.menu()), source.note(), source.revision(), source.editable(), source.served(),
                source.hasSessions(),
                source.sessionsWithChanges().stream().map(StaffMenuController::cellChange).toList());
    }

    private static MenuPlanCellMenuResponse cellMenu(CellMenu source) {
        return source == null ? null : new MenuPlanCellMenuResponse(source.id(), source.name(), source.format(),
                source.dishCount(), source.fileType(), source.hasNote());
    }

    private static MenuPlanSessionChangeResponse cellChange(CellSessionChange source) {
        return new MenuPlanSessionChangeResponse(source.sessionId(), source.localStart(), source.mode(),
                source.menuId(), source.menuName(), source.hasNote());
    }

    private static MenuRotationResponse rotation(RotationResult source) {
        return new MenuRotationResponse(source.items().stream().map(StaffMenuController::rotationItem).toList());
    }

    private static MenuRotationItemResponse rotationItem(RotationItem source) {
        return new MenuRotationItemResponse(source.date(), source.menuId(), source.menuName(),
                source.result(), source.reason(), source.removesChangesAt(), source.followsPlanAt());
    }

    private static SessionMenuResponse sessionMenu(SessionMenuView source) {
        return new SessionMenuResponse(sessionInfo(source.session()), sessionBase(source.base()),
                source.mode(), source.menuId(),
                source.changes().stream().map(StaffMenuController::sessionChange).toList(),
                source.note(), effectiveMenu(source.effective()), source.editable(), source.revision());
    }

    private static SessionMenuInfoResponse sessionInfo(StaffSessionInfo source) {
        return new SessionMenuInfoResponse(source.id(), source.restaurantId(), source.voyageId(),
                source.sessionDate(), source.mealPeriod(), source.localStart(), source.localEnd());
    }

    private static SessionMenuBaseResponse sessionBase(SessionBase source) {
        return new SessionMenuBaseResponse(source.kind(), baseMenu(source.menu()));
    }

    private static SessionMenuBaseMenuResponse baseMenu(BaseMenu source) {
        return source == null ? null : new SessionMenuBaseMenuResponse(source.id(), source.name(), source.format(),
                sections(source.sections()), source.fileType());
    }

    private static SessionMenuChangeResponse sessionChange(DishChange source) {
        return new SessionMenuChangeResponse(source.type(), source.dishId(), source.sectionId(),
                source.name(), source.description());
    }

    private static EffectiveMenuResponse effectiveMenu(EffectiveMenu source) {
        if (source == null) {
            return null;
        }
        return new EffectiveMenuResponse(source.name(), source.notes(), source.format(),
                publicSections(source.sections()),
                source.file() == null ? null : new PassengerMenuFileResponse(source.file().id(),
                        source.file().detectedType(), source.file().sizeBytes(), source.file().pages()),
                publicSections(source.everyDay()));
    }

    private static List<PublicSectionResponse> publicSections(List<PublicSection> source) {
        return source.stream().map(section -> new PublicSectionResponse(
                section.name(),
                section.dishes().stream().map(StaffMenuController::publicDish).toList())).toList();
    }

    private static PublicDishResponse publicDish(PublicDish source) {
        return new PublicDishResponse(source.name(), source.description());
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }

    /** Distinguishes absent sections (null), explicit JSON null (Optional.empty()), and a JSON array of sections. */
    static final class PresentSectionList extends ValueDeserializer<Optional<List<SectionRequest>>> {
        @Override
        public Optional<List<SectionRequest>> deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.START_ARRAY) {
                context.handleUnexpectedToken(List.class, parser);
                return Optional.empty();
            }
            var result = new ArrayList<SectionRequest>();
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                result.add(context.readValue(parser, SectionRequest.class));
            }
            return Optional.of(List.copyOf(result));
        }

        @Override
        public Optional<List<SectionRequest>> getNullValue(DeserializationContext context) {
            return Optional.empty();
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }
    }
}
