package com.cruiseportal.staffaccess.account;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.StaffSavepoint;
import com.cruiseportal.staffaccess.account.StaffAccountRepository.AccountReceiptRow;
import com.cruiseportal.staffaccess.account.StaffAccountRepository.AccountRow;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.CountryOption;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.IdentityInput;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.ProtectedIdentity;
import com.cruiseportal.staffaccess.api.StaffActor;
import com.cruiseportal.staffaccess.authorization.StaffAuthorization;
import com.cruiseportal.staffaccess.portal.StaffSessions;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Staff account lifecycle, encrypted identity history, search, and recovery credential service (F-06). */
@Service
class StaffAccountService {
    private static final String MANAGE_PERMISSION = "staff.accounts.manage";
    private static final Set<String> STATES = Set.of("PENDING_ACTIVATION", "ACTIVE", "DISABLED", "ARCHIVED");

    public record SearchCommand(String queryText, String state, Boolean attention, UUID before, Integer limit,
            UUID requestId) {}

    public record CreateCommand(UUID mutationId, IdentityInput identity, Boolean identityVerified,
            String duplicateJustification, boolean temporaryPasswordPresent, UUID requestId) {}

    public record ChangeIdentityCommand(String staffId, UUID mutationId, Long expectedRevision,
            IdentityInput identity, Boolean identityVerified, String duplicateJustification,
            String confirmedStaffId, UUID requestId) {}

    public record ChangeStatusCommand(String staffId, UUID mutationId, Long expectedRevision,
            String confirmedStaffId, String state, Optional<String> reason, Boolean accessReviewed,
            boolean resetPasswordPresent, boolean temporaryPasswordPresent, UUID requestId) {}

    public record IssueRecoveryCommand(String staffId, UUID mutationId, Long expectedRevision,
            String confirmedStaffId, boolean temporaryPasswordPresent, UUID requestId) {}

    public record AccountSummary(UUID id, String staffId, String name, String state, long revision,
            boolean activated, List<String> attention, Instant lastSignInAt) {}

    public record AccountList(List<AccountSummary> items, UUID nextCursor, List<CountryOption> countries,
            String shipLocalDate) {}

    public record VenueAssignment(String venueType, UUID venueId, UUID roleId, String roleName) {}

    public record StatusChange(String fromState, String toState, String reason, String changedBy, Instant changedAt) {}

    public record AccountDetail(UUID id, String staffId, String name, String state, long revision,
            boolean activated, ProtectedIdentity identity, List<String> administrativePermissions,
            List<VenueAssignment> venueAssignments, String signInStatus, boolean signedInNow,
            Instant temporaryPasswordExpiresAt, Instant createdAt, String createdBy, Instant lastSignInAt,
            StatusChange lastStatusChange) {}

    public record IdentityChange(String field, String before, String after) {}

    public record IdentityHistoryEntry(UUID id, long version, ProtectedIdentity identity, List<IdentityChange> changes,
            String changedBy, Instant changedAt) {}

    public record IdentityHistory(List<IdentityHistoryEntry> items, UUID nextCursor) {}

    public record AccountMutationResult(int status, String staffId, long revision, String state,
            List<String> warnings, Instant expiresAt, String temporaryPassword) {}

    private record ListFilter(String normalizedText, String state, boolean attention, UUID before, int limit) {}

    private record PageQuery(UUID before, int limit) {}

    private final StaffAccountRepository repository;
    private final StaffIdentityProtection protection;
    private final StaffAuthorization authorization;
    private final StaffSessions sessions;
    private final StaffSavepoint savepoint;
    private final AuditTrail audit;
    private final Argon2PasswordEncoder encoder;

    StaffAccountService(StaffAccountRepository repository, StaffIdentityProtection protection,
            StaffAuthorization authorization, StaffSessions sessions, StaffSavepoint savepoint,
            AuditTrail audit, Argon2PasswordEncoder encoder) {
        this.repository = repository;
        this.protection = protection;
        this.authorization = authorization;
        this.sessions = sessions;
        this.savepoint = savepoint;
        this.audit = audit;
        this.encoder = encoder;
    }

    public String fullName(UUID accountId) {
        return repository.findCurrentIdentityId(accountId)
                .flatMap(repository::findIdentityVersion)
                .map(row -> protection.decrypt(row.accountId(), row.id(), row.nonce(), row.ciphertext()).fullName())
                .orElse(null);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    public AccountList list(String beforeParam, String limitParam, UUID requestId) {
        StaffActor actor = requireManage("STAFF_ACCOUNT_LIST_READ", null, requestId);
        PageQuery page = parsePage(beforeParam, limitParam);
        AccountList result = listAccounts(new ListFilter(null, null, false, page.before(), page.limit()));
        event("STAFF_ACCOUNT_LIST_READ", actor, null, requestId, false);
        return result;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    public AccountList search(SearchCommand command) {
        StaffActor actor = requireManage("STAFF_ACCOUNT_LIST_READ", null, command.requestId());
        ListFilter filter = validateSearch(command);
        AccountList result = listAccounts(filter);
        event("STAFF_ACCOUNT_LIST_READ", actor, null, command.requestId(), false);
        return result;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    public AccountDetail read(String staffId, UUID requestId) {
        StaffActor actor = requireManage("STAFF_ACCOUNT_READ", staffId, requestId);
        AccountRow account = lockAccount(staffId);
        ProtectedIdentity identity = currentIdentity(account);
        var permissions = authorization.administrativePermissions(account.id());
        var assignments = repository.findVenueAssignments(account.id()).stream()
                .map(a -> new VenueAssignment(a.venueType(), a.venueId(), a.roleId(), a.roleName()))
                .toList();
        var credential = repository.findCredentialStatus(account.id());
        boolean temporary = credential.isPresent() && "TEMPORARY".equals(credential.get().kind());
        boolean expired = temporary && credential.get().expired();
        String signIn = !("ACTIVE".equals(account.state()) || "PENDING_ACTIVATION".equals(account.state()))
                || credential.isEmpty() ? "BLOCKED"
                : temporary ? (expired ? "TEMPORARY_PASSWORD_EXPIRED" : "PASSWORD_CHANGE_REQUIRED")
                : "ACTIVE".equals(account.state()) ? "CAN_SIGN_IN" : "BLOCKED";
        boolean signedInNow = sessions.hasActiveSession(account.id());
        Instant temporaryExpiresAt = temporary ? credential.get().expiresAt() : null;
        String createdBy = audit.latest("STAFF_ACCOUNT_CREATE", account.staffId(), "SUCCESS")
                .map(e -> e.entry().actorStaffId()).orElse(null);
        Instant lastSignInAt = audit.latest("STAFF_LOGIN", account.staffId(), "SUCCESS")
                .map(e -> e.entry().occurredAt()).orElse(null);
        StatusChange lastStatusChange = repository.findLatestStatusChange(account.id())
                .map(row -> new StatusChange(row.fromState(), row.toState(), row.reason(), row.changedBy(), row.changedAt()))
                .orElse(null);
        event("STAFF_ACCOUNT_READ", actor, staffId, requestId, false);
        return new AccountDetail(account.id(), account.staffId(),
                identity == null ? "Identity incomplete" : identity.fullName(),
                account.state(), account.revision(), account.activatedAt() != null, identity, permissions,
                assignments, signIn, signedInNow, temporaryExpiresAt, account.createdAt(), createdBy, lastSignInAt,
                lastStatusChange);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    public IdentityHistory identityHistory(String staffId, String beforeParam, String limitParam, UUID requestId) {
        StaffActor actor = requireManage("STAFF_IDENTITY_HISTORY_READ", staffId, requestId);
        AccountRow account = lockAccount(staffId);
        PageQuery page = parsePage(beforeParam, limitParam);
        var versions = repository.listIdentityVersions(account.id(), page.before(), page.limit() + 1);
        var items = new ArrayList<IdentityHistoryEntry>();
        for (int index = 0; index < Math.min(versions.size(), page.limit()); index++) {
            var row = versions.get(index);
            ProtectedIdentity snapshot = protection.decrypt(row.accountId(), row.id(), row.nonce(), row.ciphertext());
            ProtectedIdentity previous = index + 1 < versions.size()
                    ? protection.decrypt(versions.get(index + 1).accountId(), versions.get(index + 1).id(),
                            versions.get(index + 1).nonce(), versions.get(index + 1).ciphertext())
                    : null;
            items.add(new IdentityHistoryEntry(row.id(), row.version(), snapshot, changes(snapshot, previous),
                    row.changedByStaffId(), row.changedAt()));
        }
        UUID nextCursor = versions.size() > page.limit() ? versions.get(page.limit() - 1).id() : null;
        event("STAFF_IDENTITY_HISTORY_READ", actor, staffId, requestId, false);
        return new IdentityHistory(items, nextCursor);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    public AccountMutationResult create(CreateCommand command) {
        StaffActor actor = requireManage("STAFF_ACCOUNT_CREATE", null, command.requestId());
        return savepoint.run(() -> {
            UUID mutationId = requireMutationId(command.mutationId());
            byte[] digest = createDigest(command);
            var replay = findReplay(actor.accountId(), mutationId, digest);
            if (replay.isPresent()) {
                return replay.get();
            }
            ProtectedIdentity identity = protection.validateIdentity(command.identity());
            checkDuplicate(identity, null, command.identityVerified(), command.duplicateJustification());
            StaffProblem.require(!command.temporaryPasswordPresent(), 400, "INVALID_REQUEST");
            String generated = protection.generateTemporaryPassword();
            AccountRow account = repository.insertPendingAccount();
            appendIdentity(account.id(), identity, actor, command.duplicateJustification());
            Instant expiry = sessions.now().plusSeconds(86400);
            repository.insertTemporaryCredential(account.id(), encoder.encode(generated), expiry);
            List<String> warnings = protection.warnings(identity);
            event("STAFF_ACCOUNT_CREATE", actor, account.staffId(), command.requestId(), false);
            AccountReceiptRow stored = repository.insertAndReadReceipt(actor.accountId(), mutationId, "POST /accounts",
                    digest, account.staffId(), 201, account.revision(), account.state(), warnings, expiry);
            return fromReceipt(stored, generated);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    public AccountMutationResult changeIdentity(ChangeIdentityCommand command) {
        StaffActor actor = authorization.currentActor();
        requireManage(actor, "STAFF_IDENTITY_CHANGE", command.staffId(), command.requestId());
        if (authorization.refuseGuardedAccountChange(command.staffId(), actor, command.requestId())) {
            throw StaffProblem.of(403, "DEMO_ACCOUNT_PROTECTED");
        }
        return savepoint.run(() -> {
            UUID mutationId = requireMutationId(command.mutationId());
            String path = "/accounts/" + command.staffId() + "/identity";
            byte[] digest = changeIdentityDigest(path, command);
            var replay = findReplay(actor.accountId(), mutationId, digest);
            if (replay.isPresent()) {
                return replay.get();
            }
            AccountRow account = lockAccount(command.staffId());
            StaffProblem.require(!"ARCHIVED".equals(account.state()), 409, "INVALID_STATE_TRANSITION");
            StaffProblem.require(command.expectedRevision() != null, 400, "INVALID_REQUEST");
            StaffProblem.require(command.expectedRevision() == account.revision(), 409, "REVISION_CONFLICT");
            ProtectedIdentity identity = protection.validateIdentity(command.identity());
            ProtectedIdentity current = currentIdentity(account);
            boolean changed = current == null || !identity.sameFieldsAs(current);
            long revision = account.revision();
            if (changed) {
                checkDuplicate(identity, account.id(), command.identityVerified(), command.duplicateJustification());
                appendIdentity(account.id(), identity, actor, command.duplicateJustification());
                repository.incrementRevision(account.id());
                revision++;
                event("STAFF_IDENTITY_CHANGE", actor, account.staffId(), command.requestId(), false);
            }
            List<String> warnings = protection.warnings(identity);
            AccountReceiptRow stored = repository.insertAndReadReceipt(actor.accountId(), mutationId, "PUT " + path,
                    digest, account.staffId(), 200, revision, account.state(), warnings, null);
            return fromReceipt(stored, null);
        });
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    public AccountMutationResult changeStatus(ChangeStatusCommand command) {
        StaffActor actor = authorization.currentActor();
        requireManage(actor, "STAFF_ACCOUNT_STATUS_CHANGE", command.staffId(), command.requestId());
        if (authorization.refuseGuardedAccountChange(command.staffId(), actor, command.requestId())) {
            throw StaffProblem.of(403, "DEMO_ACCOUNT_PROTECTED");
        }
        try {
            return savepoint.run(() -> {
                UUID mutationId = requireMutationId(command.mutationId());
                String path = "/accounts/" + command.staffId() + "/status";
                byte[] digest = changeStatusDigest(path, command);
                var replay = findReplay(actor.accountId(), mutationId, digest);
                if (replay.isPresent()) {
                    return replay.get();
                }
                AccountRow account = lockAccount(command.staffId());
                StaffProblem.require(!"ARCHIVED".equals(account.state()), 409, "INVALID_STATE_TRANSITION");
                StaffProblem.require(command.expectedRevision() != null, 400, "INVALID_REQUEST");
                StaffProblem.require(command.expectedRevision() == account.revision(), 409, "REVISION_CONFLICT");
                StaffProblem.requireField(command.confirmedStaffId() != null, "confirmedStaffId");
                StaffProblem.require(command.confirmedStaffId().equals(command.staffId()), 400, "INVALID_REQUEST");
                StaffProblem.require(!command.resetPasswordPresent() && !command.temporaryPasswordPresent(),
                        400, "INVALID_REQUEST");
                StaffProblem.requireField(command.state() != null, "state");
                String requested = command.state();
                String current = account.state();
                String reasonValue = null;
                if ("DISABLED".equals(requested)) {
                    StaffProblem.require(!actor.accountId().equals(account.id()), 403, "ACCESS_DENIED");
                }
                // SEC-06: accounts with any administrative permission are managed only via the operator CLI.
                StaffProblem.require(authorization.administrativePermissions(account.id()).isEmpty(),
                        403, "ACCESS_DENIED");
                if ("DISABLED".equals(requested)) {
                    reasonValue = validateReason(command.reason());
                    StaffProblem.require("ACTIVE".equals(current) || "PENDING_ACTIVATION".equals(current),
                            409, "INVALID_STATE_TRANSITION");
                } else {
                    String restored = account.activatedAt() == null ? "PENDING_ACTIVATION" : "ACTIVE";
                    StaffProblem.require(command.reason() == null, 400, "INVALID_REQUEST");
                    StaffProblem.require("DISABLED".equals(current) && requested.equals(restored),
                            409, "INVALID_STATE_TRANSITION");
                    StaffProblem.require(Boolean.TRUE.equals(command.accessReviewed()), 400, "INVALID_REQUEST");
                }
                repository.updateAccountState(account.id(), current, requested, reasonValue, actor.accountId());
                sessions.revokeAll(account.id());
                repository.incrementRevision(account.id());
                long revision = account.revision() + 1;
                event("STAFF_ACCOUNT_STATUS_CHANGE", actor, account.staffId(), command.requestId(), false);
                AccountReceiptRow stored = repository.insertAndReadReceipt(actor.accountId(), mutationId, "POST " + path,
                        digest, account.staffId(), 200, revision, requested, List.of(), null);
                return fromReceipt(stored, null);
            });
        } catch (StaffProblem problem) {
            if (problem.status() == 403) {
                event("STAFF_ACCOUNT_STATUS_CHANGE", actor, command.staffId(), command.requestId(), true);
            }
            throw problem;
        }
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {StaffProblem.class, AccessDeniedException.class})
    public AccountMutationResult issueRecovery(IssueRecoveryCommand command) {
        StaffActor actor = authorization.currentActor();
        requireManage(actor, "STAFF_RECOVERY_ISSUE", command.staffId(), command.requestId());
        if (authorization.refuseGuardedAccountChange(command.staffId(), actor, command.requestId())) {
            throw StaffProblem.of(403, "DEMO_ACCOUNT_PROTECTED");
        }
        try {
            return savepoint.run(() -> {
                UUID mutationId = requireMutationId(command.mutationId());
                String path = "/accounts/" + command.staffId() + "/recovery";
                byte[] digest = issueRecoveryDigest(path, command);
                var replay = findReplay(actor.accountId(), mutationId, digest);
                if (replay.isPresent()) {
                    return replay.get();
                }
                AccountRow account = lockAccount(command.staffId());
                StaffProblem.require(!"ARCHIVED".equals(account.state()), 409, "INVALID_STATE_TRANSITION");
                StaffProblem.require(command.expectedRevision() != null, 400, "INVALID_REQUEST");
                StaffProblem.require(command.expectedRevision() == account.revision(), 409, "REVISION_CONFLICT");
                StaffProblem.requireField(command.confirmedStaffId() != null, "confirmedStaffId");
                StaffProblem.require(command.confirmedStaffId().equals(command.staffId()), 400, "INVALID_REQUEST");
                StaffProblem.require(!actor.accountId().equals(account.id()), 403, "ACCESS_DENIED");
                // SEC-06: accounts with any administrative permission are managed only via the operator CLI.
                StaffProblem.require(authorization.administrativePermissions(account.id()).isEmpty(),
                        403, "ACCESS_DENIED");
                StaffProblem.require(!command.temporaryPasswordPresent(), 400, "INVALID_REQUEST");
                String generated = protection.generateTemporaryPassword();
                Instant expiry = sessions.now().plusSeconds(86400);
                repository.updateTemporaryCredential(account.id(), encoder.encode(generated), expiry);
                sessions.revokeAll(account.id());
                repository.incrementRevision(account.id());
                long revision = account.revision() + 1;
                event("STAFF_RECOVERY_ISSUE", actor, account.staffId(), command.requestId(), false);
                AccountReceiptRow stored = repository.insertAndReadReceipt(actor.accountId(), mutationId, "POST " + path,
                        digest, account.staffId(), 200, revision, account.state(), List.of(), expiry);
                return fromReceipt(stored, generated);
            });
        } catch (StaffProblem problem) {
            if (problem.status() == 403) {
                event("STAFF_RECOVERY_ISSUE", actor, command.staffId(), command.requestId(), true);
            }
            throw problem;
        }
    }

    /** Attention reasons apply to pending and active accounts only. A null expiration date never counts. */
    static List<String> attention(String state, boolean temporaryExpired, String expirationDate, LocalDate today) {
        return StaffIdentityProtection.attention(state, temporaryExpired, expirationDate, today);
    }

    private StaffActor requireManage(String action, String target, UUID requestId) {
        return requireManage(authorization.currentActor(), action, target, requestId);
    }

    private StaffActor requireManage(StaffActor actor, String action, String target, UUID requestId) {
        if (!authorization.hasAdministrativePermission(actor, MANAGE_PERMISSION)) {
            // A denied creation has no allocated Staff ID. Attribute it to the requesting account.
            String auditTarget = target == null && !"STAFF_ACCOUNT_LIST_READ".equals(action) ? actor.staffId() : target;
            event(action, actor, auditTarget, requestId, true);
            throw StaffProblem.of(403, "ACCESS_DENIED");
        }
        return actor;
    }

    private void event(String action, StaffActor actor, String target, UUID requestId, boolean denied) {
        audit.append(new AuditEventDetails(Instant.now(), actor == null ? null : actor.accountId(),
                actor == null ? null : actor.staffId(), action,
                "STAFF_ACCOUNT_LIST_READ".equals(action) ? "STAFF_ACCOUNTS" : "STAFF_ACCOUNT",
                target, denied ? "DENIED" : "SUCCESS", requestId, denied ? "ACCESS_DENIED" : null));
    }

    private AccountRow lockAccount(String staffId) {
        return repository.lockByStaffId(staffId).orElseThrow(() -> StaffProblem.of(404, "ACCOUNT_NOT_FOUND"));
    }

    private ProtectedIdentity currentIdentity(AccountRow account) {
        return repository.findIdentityVersion(account.currentIdentityId())
                .map(row -> protection.decrypt(row.accountId(), row.id(), row.nonce(), row.ciphertext()))
                .orElse(null);
    }

    private void checkDuplicate(ProtectedIdentity identity, UUID excludedAccountId, Boolean identityVerified,
            String duplicateJustification) {
        StaffProblem.require(!repository.existsDocumentDigest(protection.documentDigest(identity), excludedAccountId),
                409, "DUPLICATE_IDENTITY");
        if (repository.existsNameBirthDigest(protection.nameDigest(identity), excludedAccountId)) {
            StaffProblem.require(Boolean.TRUE.equals(identityVerified), 409, "DUPLICATE_REVIEW_REQUIRED");
            if (duplicateJustification == null || duplicateJustification.isBlank()
                    || duplicateJustification.codePointCount(0, duplicateJustification.length()) > 1000) {
                throw StaffProblem.invalidField("duplicateJustification");
            }
        }
    }

    private void appendIdentity(UUID accountId, ProtectedIdentity identity, StaffActor actor,
            String duplicateJustification) {
        ProtectedIdentity toStore = duplicateJustification == null
                ? identity : identity.withDuplicateJustification(duplicateJustification);
        UUID versionId = repository.nextVersionId();
        var encrypted = protection.encrypt(accountId, versionId, toStore);
        repository.insertIdentityVersion(versionId, accountId, encrypted.ciphertext(), encrypted.nonce(),
                protection.documentDigest(identity), protection.nameDigest(identity), actor.accountId());
    }

    private AccountList listAccounts(ListFilter filter) {
        LocalDate today = protection.today();
        var matches = repository.scanAccountCandidates(filter.state(), filter.before(), filter.limit(), candidate -> {
            ProtectedIdentity identity = candidate.versionId() == null ? null
                    : protection.decrypt(candidate.id(), candidate.versionId(), candidate.nonce(), candidate.ciphertext());
            var reasons = attention(candidate.state(), candidate.temporaryExpired(),
                    identity == null ? null : identity.expirationDate(), today);
            boolean found = filter.normalizedText() == null
                    || protection.normalize(candidate.staffId(), false).contains(filter.normalizedText())
                    || (identity != null && identity.fullName() != null
                            && protection.normalize(identity.fullName(), false).contains(filter.normalizedText()));
            if (!found || (filter.attention() && reasons.isEmpty())) {
                return Optional.empty();
            }
            return Optional.of(new AccountSummary(candidate.id(), candidate.staffId(),
                    identity == null ? "Identity incomplete" : identity.fullName(),
                    candidate.state(), candidate.revision(), candidate.activated(), reasons, null));
        });
        var pageItems = matches.stream().limit(filter.limit()).map(item -> new AccountSummary(
                item.id(), item.staffId(), item.name(), item.state(), item.revision(), item.activated(),
                item.attention(), audit.latest("STAFF_LOGIN", item.staffId(), "SUCCESS")
                        .map(e -> e.entry().occurredAt()).orElse(null)))
                .toList();
        UUID nextCursor = matches.size() > filter.limit() ? matches.get(filter.limit() - 1).id() : null;
        return new AccountList(pageItems, nextCursor, protection.countries(), today.toString());
    }

    private ListFilter validateSearch(SearchCommand command) {
        String normalizedText = null;
        if (command.queryText() != null) {
            String value = command.queryText();
            if (value.codePoints().anyMatch(Character::isISOControl) || value.isBlank()) {
                throw StaffProblem.invalidField("q");
            }
            String stripped = value.strip();
            if (stripped.codePointCount(0, stripped.length()) > 100) {
                throw StaffProblem.invalidField("q");
            }
            normalizedText = protection.normalize(stripped, false);
        }
        String state = null;
        if (command.state() != null) {
            if (!STATES.contains(command.state())) {
                throw StaffProblem.invalidField("state");
            }
            state = command.state();
        }
        int limit = command.limit() == null ? 20 : command.limit();
        if (limit < 1 || limit > 100) {
            throw StaffProblem.invalidField("limit");
        }
        return new ListFilter(normalizedText, state, Boolean.TRUE.equals(command.attention()), command.before(), limit);
    }

    private static PageQuery parsePage(String beforeParam, String limitParam) {
        int limit = 20;
        if (limitParam != null) {
            try {
                limit = Integer.parseInt(limitParam);
            } catch (NumberFormatException invalid) {
                throw StaffProblem.invalidRequest();
            }
            StaffProblem.require(limit >= 1 && limit <= 100, 400, "INVALID_REQUEST");
        }
        UUID before = null;
        if (beforeParam != null) {
            try {
                before = UUID.fromString(beforeParam);
            } catch (IllegalArgumentException invalid) {
                throw StaffProblem.invalidRequest();
            }
        }
        return new PageQuery(before, limit);
    }

    private static UUID requireMutationId(UUID mutationId) {
        if (mutationId == null) {
            throw StaffProblem.invalidField("mutationId");
        }
        return mutationId;
    }

    private static String validateReason(Optional<String> reason) {
        if (reason == null || reason.isEmpty()) {
            throw StaffProblem.invalidField("reason");
        }
        String value = reason.get();
        int length = value.codePointCount(0, value.length());
        if (length < 1 || length > 500 || value.isBlank() || value.codePoints().anyMatch(Character::isISOControl)) {
            throw StaffProblem.invalidField("reason");
        }
        return value;
    }

    private static List<IdentityChange> changes(ProtectedIdentity after, ProtectedIdentity before) {
        var list = new ArrayList<IdentityChange>();
        for (String field : StaffIdentityProtection.FIELDS) {
            String next = after.fieldValue(field);
            String previous = before == null ? null : before.fieldValue(field);
            if (before != null && java.util.Objects.equals(next, previous)) {
                continue;
            }
            list.add(new IdentityChange(field, previous, next));
        }
        return list;
    }

    private Optional<AccountMutationResult> findReplay(UUID actorAccountId, UUID mutationId, byte[] digest) {
        var existing = repository.findReceipt(actorAccountId, mutationId);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        var receipt = existing.get();
        StaffProblem.require(MessageDigest.isEqual(digest, receipt.payloadDigest()), 409, "REQUEST_ID_REUSED");
        return Optional.of(fromReceipt(receipt, null));
    }

    private static AccountMutationResult fromReceipt(AccountReceiptRow receipt, String temporaryPassword) {
        return new AccountMutationResult(receipt.resultStatus(), receipt.targetStaffId(), receipt.resultRevision(),
                receipt.resultState(), receipt.resultWarnings(), receipt.credentialExpiresAt(), temporaryPassword);
    }

    byte[] createDigest(CreateCommand command) {
        var canonical = new TreeMap<String, Object>();
        canonical.put("mutationId", command.mutationId().toString());
        if (command.identity() != null) {
            canonical.put("identity", canonicalIdentity(command.identity()));
        }
        if (command.identityVerified() != null) {
            canonical.put("identityVerified", command.identityVerified());
        }
        if (command.duplicateJustification() != null) {
            canonical.put("duplicateJustification", command.duplicateJustification());
        }
        if (command.temporaryPasswordPresent()) {
            canonical.put("temporaryPassword", true);
        }
        return protection.digest("mutation-v1", List.of("POST", "/accounts", canonical));
    }

    byte[] changeIdentityDigest(String path, ChangeIdentityCommand command) {
        var canonical = new TreeMap<String, Object>();
        canonical.put("mutationId", command.mutationId().toString());
        if (command.expectedRevision() != null) {
            canonical.put("expectedRevision", command.expectedRevision());
        }
        if (command.confirmedStaffId() != null) {
            canonical.put("confirmedStaffId", command.confirmedStaffId());
        }
        if (command.identity() != null) {
            canonical.put("identity", canonicalIdentity(command.identity()));
        }
        if (command.identityVerified() != null) {
            canonical.put("identityVerified", command.identityVerified());
        }
        if (command.duplicateJustification() != null) {
            canonical.put("duplicateJustification", command.duplicateJustification());
        }
        return protection.digest("mutation-v1", List.of("PUT", path, canonical));
    }

    byte[] changeStatusDigest(String path, ChangeStatusCommand command) {
        var canonical = new TreeMap<String, Object>();
        canonical.put("mutationId", command.mutationId().toString());
        if (command.expectedRevision() != null) {
            canonical.put("expectedRevision", command.expectedRevision());
        }
        if (command.confirmedStaffId() != null) {
            canonical.put("confirmedStaffId", command.confirmedStaffId());
        }
        if (command.state() != null) {
            canonical.put("state", command.state());
        }
        if (command.reason() != null) {
            canonical.put("reason", command.reason().orElse(null));
        }
        if (command.accessReviewed() != null) {
            canonical.put("accessReviewed", command.accessReviewed());
        }
        if (command.resetPasswordPresent()) {
            canonical.put("resetPassword", true);
        }
        if (command.temporaryPasswordPresent()) {
            canonical.put("temporaryPassword", true);
        }
        return protection.digest("mutation-v1", List.of("POST", path, canonical));
    }

    byte[] issueRecoveryDigest(String path, IssueRecoveryCommand command) {
        var canonical = new TreeMap<String, Object>();
        canonical.put("mutationId", command.mutationId().toString());
        if (command.expectedRevision() != null) {
            canonical.put("expectedRevision", command.expectedRevision());
        }
        if (command.confirmedStaffId() != null) {
            canonical.put("confirmedStaffId", command.confirmedStaffId());
        }
        if (command.temporaryPasswordPresent()) {
            canonical.put("temporaryPassword", true);
        }
        return protection.digest("mutation-v1", List.of("POST", path, canonical));
    }

    private static Map<String, Object> canonicalIdentity(IdentityInput input) {
        var map = new TreeMap<String, Object>();
        if (input.fullName() != null) {
            map.put("fullName", input.fullName());
        }
        if (input.dateOfBirth() != null) {
            map.put("dateOfBirth", input.dateOfBirth());
        }
        if (input.documentType() != null) {
            map.put("documentType", input.documentType());
        }
        if (input.issuingCountry() != null) {
            map.put("issuingCountry", input.issuingCountry());
        }
        if (input.documentNumber() != null) {
            map.put("documentNumber", input.documentNumber());
        }
        if (input.expirationDatePresent() || input.expirationDate() != null) {
            map.put("expirationDate", input.expirationDate());
        }
        return map;
    }
}
