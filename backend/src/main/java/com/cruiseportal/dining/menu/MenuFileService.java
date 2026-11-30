package com.cruiseportal.dining.menu;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.menu.MenuFileRepository.MenuFileRow;
import com.cruiseportal.dining.menu.MenuRepository.MenuRow;
import com.cruiseportal.dining.menu.file.MenuFileChecks;
import com.cruiseportal.dining.menu.file.MenuStorage;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffActor;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Staff menu file authorization, two-phase upload staging/commit, download preparation, cancel, and dismiss (D-01-D-02). */
@Service
class MenuFileService {
    private static final String PERMISSION = "dining.menus.manage";

    record FileSummary(UUID id, String status, String failureReason, String detectedType, long sizeBytes,
            Integer pages, String originalName, String createdAt, String createdByName) {}

    record PassengerFileSummary(UUID id, String detectedType, long sizeBytes, Integer pages) {}

    record PreparedDownload(String objectKey, Map<String, String> headers) {}

    record FileDownload(byte[] bytes, Map<String, String> headers) {}

    record UploadCommand(UUID targetId, boolean forMenu, String mutationId, byte[] content, String filename,
            String stagedKey, UUID requestId) {}

    record UploadResult(int status, FileSummary file) {}

    private final MenuFileRepository files;
    private final MenuRepository menus;
    private final RestaurantRepository restaurants;
    private final MenuStorage storage;
    private final StaffAccess access;
    private final AuditTrail audit;
    private final DiningSavepoint savepoint;
    private final ObjectMapper mapper;
    private final TransactionTemplate separate;

    MenuFileService(MenuFileRepository files, MenuRepository menus, RestaurantRepository restaurants,
            MenuStorage storage, StaffAccess access, AuditTrail audit, DiningSavepoint savepoint,
            ObjectMapper mapper, PlatformTransactionManager manager) {
        this.files = files;
        this.menus = menus;
        this.restaurants = restaurants;
        this.storage = storage;
        this.access = access;
        this.audit = audit;
        this.savepoint = savepoint;
        this.mapper = mapper;
        this.separate = new TransactionTemplate(manager);
        this.separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    void authorizeUploadForRestaurant(UUID restaurantId, UUID requestId) {
        checkDemoUploadGuard(restaurantId.toString(), requestId);
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, restaurantId), PERMISSION);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    void authorizeUploadForMenu(UUID menuId, UUID requestId) {
        checkDemoUploadGuard(menuId.toString(), requestId);
        MenuRow menu = menus.findMenuById(menuId, true)
                .orElseThrow(() -> new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist."));
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, menu.restaurantId()), PERMISSION);
    }

    /**
     * Stages upload bytes in private object storage outside the shared staff advisory lock and request transaction
     * (F-06 §4, D-01-D-02). Returns null when pre-storage validation fails so the locked transaction returns the
     * standard error without writing an unused object.
     */
    String stageUpload(String mutationId, byte[] content) {
        if (content == null || mutationId == null) {
            return null;
        }
        try {
            if (!UUID.fromString(mutationId).toString().equalsIgnoreCase(mutationId)) {
                return null;
            }
        } catch (RuntimeException invalid) {
            return null;
        }
        if (content.length > MenuFileChecks.LIMIT) {
            return null;
        }
        UUID key = UUID.randomUUID();
        // Record the key before the external write. A failed or rejected request leaves a cleanup candidate.
        separate.executeWithoutResult(status -> files.insertDeletionCandidate(key));
        storage.put(key.toString(), content);
        return key.toString();
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    UploadResult completeUpload(UploadCommand command) {
        checkDemoUploadGuard(command.targetId().toString(), command.requestId());
        UUID restaurantId;
        if (command.forMenu()) {
            MenuRow menu = menus.findMenuById(command.targetId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist."));
            restaurantId = menu.restaurantId();
        } else {
            restaurantId = command.targetId();
        }
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, restaurantId), PERMISSION);
        String operation = command.forMenu()
                ? "POST /dining/menus/" + command.targetId() + "/file"
                : "POST /dining/restaurants/" + command.targetId() + "/menu-files";
        return savepoint.run(() -> {
            var actor = access.currentActor();
            UUID mutationId = MenuContent.parseUuid(command.mutationId(), "mutationId");
            DiningProblem.require(command.content() != null, "file");
            byte[] digest = menus.uploadDigest(mutationId, command.content(), command.filename());
            menus.lockReceipt(actor.accountId(), mutationId);
            var existing = menus.findReceipt(actor.accountId(), mutationId).orElse(null);
            if (existing != null) {
                if (!operation.equals(existing.operation()) || !MessageDigest.isEqual(digest, existing.digest())) {
                    throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different change.");
                }
                return new UploadResult(existing.status(), mapper.readValue(existing.body(), FileSummary.class));
            }
            restaurants.findById(restaurantId, true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            MenuRow currentMenu = null;
            if (command.forMenu()) {
                currentMenu = menus.findMenuById(command.targetId(), false)
                        .orElseThrow(() -> new DiningProblem(404, "MENU_NOT_FOUND", "The menu does not exist."));
                DiningProblem.require("FILE".equals(currentMenu.format()), "file");
                if (latest(currentMenu.id(), "CHECKING", false) != null) {
                    throw new DiningProblem(409, "FILE_CHECK_RUNNING", "A file check is already running.");
                }
            }
            if (command.content().length > MenuFileChecks.LIMIT) {
                throw new DiningProblem(413, "FILE_TOO_LARGE", "Use a file of 5 MB or less.");
            }
            UUID key;
            if (command.stagedKey() != null) {
                key = UUID.fromString(command.stagedKey());
            } else {
                key = UUID.randomUUID();
                separate.executeWithoutResult(status -> files.insertDeletionCandidate(key));
                storage.put(key.toString(), command.content());
            }
            String safeName = MenuContent.originalName(command.filename() == null ? "file" : command.filename());
            UUID fileId = files.insertFile(restaurantId, currentMenu == null ? null : currentMenu.id(),
                    key, safeName, command.content(), actor.accountId(), actor.staffId());
            files.deleteDeletionCandidate(key);
            appendAudit("MENU_FILE_UPLOAD", fileId, actor.accountId(), actor.staffId(), command.requestId(), null);
            var summary = summary(fileId);
            menus.saveReceipt(actor.accountId(), mutationId, operation, digest, restaurantId,
                    202, mapper.writeValueAsString(summary));
            return new UploadResult(202, summary);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    FileSummary status(UUID fileId) {
        var row = findFile(fileId);
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, row.restaurantId()), PERMISSION);
        return toSummary(row);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    FileSummary cancel(UUID fileId, UUID mutationId, UUID requestId) {
        var row = findFile(fileId);
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, row.restaurantId()), PERMISSION);
        String operation = "POST /dining/menu-files/" + fileId + "/cancel";
        return savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(mutationId != null, "mutationId");
            byte[] digest = menus.mutationOnlyDigest(mutationId);
            menus.lockReceipt(actor.accountId(), mutationId);
            var existing = menus.findReceipt(actor.accountId(), mutationId).orElse(null);
            if (existing != null) {
                if (!operation.equals(existing.operation()) || !MessageDigest.isEqual(digest, existing.digest())) {
                    throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different change.");
                }
                return mapper.readValue(existing.body(), FileSummary.class);
            }
            restaurants.findById(row.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            files.cancel(fileId);
            var summary = summary(fileId);
            menus.saveReceipt(actor.accountId(), mutationId, operation, digest, row.restaurantId(),
                    200, mapper.writeValueAsString(summary));
            return summary;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    FileSummary dismiss(UUID fileId, UUID mutationId, UUID requestId) {
        var row = findFile(fileId);
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, row.restaurantId()), PERMISSION);
        String operation = "POST /dining/menu-files/" + fileId + "/dismiss";
        return savepoint.run(() -> {
            var actor = access.currentActor();
            DiningProblem.require(mutationId != null, "mutationId");
            byte[] digest = menus.mutationOnlyDigest(mutationId);
            menus.lockReceipt(actor.accountId(), mutationId);
            var existing = menus.findReceipt(actor.accountId(), mutationId).orElse(null);
            if (existing != null) {
                if (!operation.equals(existing.operation()) || !MessageDigest.isEqual(digest, existing.digest())) {
                    throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different change.");
                }
                return mapper.readValue(existing.body(), FileSummary.class);
            }
            restaurants.findById(row.restaurantId(), true)
                    .orElseThrow(() -> new DiningProblem(404, "RESTAURANT_NOT_FOUND", "The restaurant does not exist."));
            if (files.dismiss(fileId, actor.accountId()) > 0) {
                appendAudit("MENU_FILE_DISMISS", fileId, actor.accountId(), actor.staffId(), requestId, null);
            }
            var summary = summary(fileId);
            menus.saveReceipt(actor.accountId(), mutationId, operation, digest, row.restaurantId(),
                    200, mapper.writeValueAsString(summary));
            return summary;
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    PreparedDownload prepareStaffDownload(UUID fileId) {
        var row = findFile(fileId);
        access.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, row.restaurantId()), PERMISSION);
        return buildDownload(row);
    }

    /** Runs outside the shared staff advisory lock and request transaction (F-06 §4, ARC-10). */
    byte[] fetchBytes(String objectKey) {
        return storage.get(objectKey);
    }

    /** Passenger file download runs within the passenger request transaction (ARC-07). */
    FileDownload downloadForPassenger(UUID fileId) {
        var prepared = buildDownload(findFile(fileId));
        return new FileDownload(storage.get(prepared.objectKey()), prepared.headers());
    }

    FileSummary summary(UUID fileId) {
        return toSummary(findFile(fileId));
    }

    PassengerFileSummary passengerSummary(UUID fileId) {
        var row = findFile(fileId);
        return new PassengerFileSummary(row.id(), row.detectedType(), row.sizeBytes(), row.pages());
    }

    String detectedType(UUID fileId) {
        return findFile(fileId).detectedType();
    }

    FileSummary latest(UUID menuId, String status, boolean afterPublished) {
        var row = files.findLatestForMenu(menuId, status, afterPublished).orElse(null);
        // A removed newest ready file hides the older ones too: staff removed the result of the latest attempt.
        return row == null || row.dismissedAt() != null ? null : toSummary(row);
    }

    /** The ready file that Publish changes may publish: the newest passed file after the published one, not dismissed and still stored. */
    void requireReady(UUID menuId, UUID fileId) {
        var ready = latest(menuId, "PASSED", true);
        if (ready == null || !fileId.equals(ready.id()) || findFile(fileId).objectDeletedAt() != null) {
            throw new DiningProblem(409, "FILE_NOT_READY", "This file is not ready to publish.");
        }
    }

    void attach(UUID restaurantId, UUID menuId, UUID fileId) {
        if (files.attach(restaurantId, menuId, fileId) == 0) {
            throw new DiningProblem(409, "FILE_NOT_READY", "This file is not ready to publish.");
        }
    }

    void recordPublished(UUID fileId, StaffActor actor, UUID requestId) {
        appendAudit("MENU_FILE_PUBLISH", fileId, actor.accountId(), actor.staffId(), requestId, null);
    }

    private PreparedDownload buildDownload(MenuFileRow row) {
        if (!"PASSED".equals(row.status()) || row.objectDeletedAt() != null) {
            throw new DiningProblem(404, "FILE_NOT_FOUND", "The file is not available.");
        }
        String type = row.detectedType();
        String name = row.menuId() == null ? "menu" : files.findMenuName(row.menuId()).orElse("menu");
        String slug = Normalizer.normalize(name, Normalizer.Form.NFKD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        if (slug.isEmpty()) {
            slug = "menu";
        }
        String ext = "PDF".equals(type) ? "pdf" : "PNG".equals(type) ? "png" : "jpg";
        var headers = Map.of(
                "Content-Type", "PDF".equals(type) ? "application/pdf" : "image/" + ("PNG".equals(type) ? "png" : "jpeg"),
                "Content-Disposition", "inline; filename=\"" + slug + "." + ext + "\"",
                "X-Content-Type-Options", "nosniff",
                "Content-Security-Policy", "sandbox; default-src 'none'",
                "Cache-Control", "private, no-store");
        return new PreparedDownload(row.objectKey().toString(), headers);
    }

    private void checkDemoUploadGuard(String targetId, UUID requestId) {
        // F-10 contract, Decision 13: published demo accounts cannot upload menu files in the cloud demo.
        if (access.refuseDemoGuardedUpload(targetId, requestId)) {
            throw new DiningProblem(403, "DEMO_ACCOUNT_PROTECTED",
                    "This account is part of the public demo, so file uploads are blocked. The seeded menus stay available.");
        }
    }

    private MenuFileRow findFile(UUID fileId) {
        return files.findById(fileId)
                .orElseThrow(() -> new DiningProblem(404, "FILE_NOT_FOUND", "The file does not exist."));
    }

    private FileSummary toSummary(MenuFileRow row) {
        return new FileSummary(row.id(), row.status(), row.failureReason(), row.detectedType(), row.sizeBytes(),
                row.pages(), row.originalName(), row.createdAt().toString(), access.displayName(row.actor()));
    }

    private void appendAudit(String action, UUID fileId, UUID actorId, String staffId, UUID requestId, String failure) {
        audit.append(new AuditEventDetails(Instant.now(), actorId, staffId, action, "DINING_MENU_FILE",
                fileId.toString(), failure == null ? "SUCCESS" : "FAILURE", requestId, failure));
    }
}
