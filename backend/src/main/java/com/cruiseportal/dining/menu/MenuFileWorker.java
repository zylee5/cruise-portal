package com.cruiseportal.dining.menu;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.dining.menu.MenuFileRepository.MenuFileRow;
import com.cruiseportal.dining.menu.file.MenuFileChecks;
import com.cruiseportal.dining.menu.file.MenuScanner;
import com.cruiseportal.dining.menu.file.MenuStorage;
import com.cruiseportal.staffaccess.api.StaffAccess;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Background jobs for menu file verification, unpublished file-menu discard, and object cleanup (TDD §7.2, D-01-D-02). */
@Component
class MenuFileWorker {
    private static final int MAX_FILES_PER_POLL = 10;

    private final MenuFileRepository files;
    private final StaffAccess access;
    private final AuditTrail audit;
    private final MenuStorage storage;
    private final MenuScanner scanner;
    private final TransactionTemplate transactions;
    private volatile UUID lastRestaurantId;

    MenuFileWorker(MenuFileRepository files, StaffAccess access, AuditTrail audit,
            MenuStorage storage, MenuScanner scanner, PlatformTransactionManager manager) {
        this.files = files;
        this.access = access;
        this.audit = audit;
        this.storage = storage;
        this.scanner = scanner;
        this.transactions = new TransactionTemplate(manager);
    }

    @Scheduled(fixedDelayString = "${dining.files.poll-ms:2000}", initialDelay = 5000)
    void poll() {
        try {
            for (int count = 0; count < MAX_FILES_PER_POLL; count++) {
                UUID previousRestaurant = lastRestaurantId;
                var claimed = transactions.execute(status -> files.claimNextChecking(previousRestaurant).orElse(null));
                if (claimed == null) {
                    break;
                }
                lastRestaurantId = claimed.restaurantId();
                check(claimed);
            }
            // Recover a process that stopped after claiming a file. Never publish its late result.
            for (var row : files.findTimedOutChecking()) {
                finish(row, new MenuFileChecks.Result(null, null, "SCAN_UNAVAILABLE"));
            }
        } catch (RuntimeException unavailable) {
            // No content, object client errors, SQL arguments, or credentials enter logs.
            // Durable CHECKING rows are recovered on the next poll.
        }
    }

    void check(MenuFileRow row) {
        MenuFileChecks.Result result;
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            long remaining = 120_000 - (Instant.now().toEpochMilli() - row.createdAt().toEpochMilli());
            var future = executor.submit(() -> MenuFileChecks.check(storage.get(row.objectKey().toString()), scanner));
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

    private void finish(MenuFileRow claimed, MenuFileChecks.Result checked) {
        transactions.executeWithoutResult(status -> {
            // Match the staff writer lock order. Then lock the file before updating its state.
            files.lockRestaurant(claimed.restaurantId());
            if (claimed.menuId() != null) {
                files.lockMenu(claimed.menuId());
            }
            var locked = files.lockFileSkipLocked(claimed.id()).orElse(null);
            if (locked == null || !"CHECKING".equals(locked.status())) {
                return;
            }
            String failure = checked.failure();
            if (locked.createdAt().plusSeconds(120).isBefore(Instant.now())) {
                failure = "SCAN_UNAVAILABLE";
            }
            if (locked.menuId() != null && files.isMenuDeleted(locked.menuId())) {
                files.markCancelled(locked.id());
                return;
            }
            // A passed file records whether ClamAV scanned it (D-01-D-02 contract, Decision 9).
            String scanResult = failure != null ? null : scanner.skipsMalwareScan() ? "SKIPPED" : "CLEAN";
            files.markChecked(locked.id(), failure == null ? "PASSED" : "FAILED",
                    failure, checked.type(), checked.pages(), scanResult);
            // A passed file only becomes ready. Staff publish it with Save to library or Publish changes (developer decision, 23 November 2026).
            if (failure != null) {
                audit.append(new AuditEventDetails(Instant.now(), locked.actor(), locked.actorStaffId(),
                        "MENU_FILE_REJECT", "DINING_MENU_FILE", locked.id().toString(),
                        "FAILURE", UUID.randomUUID(), failure));
            }
        });
    }

    /**
     * Removes file menus that never got a published file. Such menus exist only from before the decision of 23 November 2026.
     * The deletion is recorded for the staff member who last changed the menu.
     */
    @Scheduled(fixedDelayString = "${dining.files.discard-ms:60000}", initialDelay = 10000)
    void discardUnpublished() {
        try {
            for (var row : files.findStaleUnpublishedMenus()) {
                transactions.executeWithoutResult(status -> {
                    files.lockMenu(row.id());
                    if (files.discardUnpublishedMenu(row.id(), row.updatedBy())) {
                        audit.append(new AuditEventDetails(Instant.now(), row.updatedBy(), access.staffId(row.updatedBy()),
                                "MENU_DELETE", "DINING_MENU", row.id().toString(), "SUCCESS", UUID.randomUUID(), null));
                    }
                });
            }
        } catch (RuntimeException unavailable) {
            // The next run retries. No SQL arguments enter logs.
        }
    }

    @Scheduled(fixedDelay = 900_000, initialDelay = 900_000)
    void cleanup() {
        transactions.executeWithoutResult(status -> {
            files.lockCleanup();
            files.enqueueCleanupDeletions();
            for (UUID key : files.findCleanupCandidateKeys()) {
                // A live upload can acquire its reference after candidate creation.
                if (files.isObjectReferencedByVersion(key)) {
                    files.deleteDeletionCandidate(key);
                    continue;
                }
                try {
                    storage.delete(key.toString());
                    files.markObjectDeleted(key);
                } catch (RuntimeException unavailable) {
                    // Store an error category, never a storage exception that can contain credentials.
                    files.recordDeletionError(key);
                }
            }
        });
    }
}
