package com.cruiseportal.staffaccess.account;

import com.cruiseportal.ApiError;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.staffaccess.StaffJson;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.account.StaffAccountService.AccountDetail;
import com.cruiseportal.staffaccess.account.StaffAccountService.AccountList;
import com.cruiseportal.staffaccess.account.StaffAccountService.AccountMutationResult;
import com.cruiseportal.staffaccess.account.StaffAccountService.ChangeIdentityCommand;
import com.cruiseportal.staffaccess.account.StaffAccountService.ChangeStatusCommand;
import com.cruiseportal.staffaccess.account.StaffAccountService.CreateCommand;
import com.cruiseportal.staffaccess.account.StaffAccountService.IdentityHistory;
import com.cruiseportal.staffaccess.account.StaffAccountService.IssueRecoveryCommand;
import com.cruiseportal.staffaccess.account.StaffAccountService.SearchCommand;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.IdentityInput;
import com.cruiseportal.staffaccess.account.StaffIdentityProtection.ProtectedIdentity;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping(value = "/api/v1/staff/accounts", produces = MediaType.APPLICATION_JSON_VALUE)
class StaffAccountController {
    private static final Pattern STAFF_ID = Pattern.compile("^STAFF-[0-9]{6,19}$");

    record IdentityRequest(
            @JsonDeserialize(using = StaffJson.StrictString.class) String fullName,
            @JsonDeserialize(using = StaffJson.StrictString.class) String dateOfBirth,
            @JsonDeserialize(using = StaffJson.StrictString.class) String documentType,
            @JsonDeserialize(using = StaffJson.StrictString.class) String issuingCountry,
            @JsonDeserialize(using = StaffJson.StrictString.class) String documentNumber,
            @JsonDeserialize(using = StaffJson.PresentString.class) Optional<String> expirationDate) {
        IdentityInput toDomain() {
            return new IdentityInput(fullName, dateOfBirth, documentType, issuingCountry, documentNumber,
                    expirationDate == null ? null : expirationDate.orElse(null), expirationDate != null);
        }
    }

    record SearchAccountsRequest(
            @JsonDeserialize(using = StaffJson.StrictString.class) String q,
            @JsonDeserialize(using = StaffJson.StrictString.class) String state,
            @JsonDeserialize(using = StaffJson.StrictBoolean.class) Boolean attention,
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID before,
            @JsonDeserialize(using = StaffJson.StrictInt.class) Integer limit) {}

    record CreateAccountRequest(
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID mutationId,
            IdentityRequest identity,
            @JsonDeserialize(using = StaffJson.StrictBoolean.class) Boolean identityVerified,
            @JsonDeserialize(using = StaffJson.StrictString.class) String duplicateJustification,
            @JsonDeserialize(using = StaffJson.PresentFlag.class) Boolean temporaryPassword) {}

    record ChangeIdentityRequest(
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = StaffJson.StrictLong.class) Long expectedRevision,
            IdentityRequest identity,
            @JsonDeserialize(using = StaffJson.StrictBoolean.class) Boolean identityVerified,
            @JsonDeserialize(using = StaffJson.StrictString.class) String duplicateJustification,
            @JsonDeserialize(using = StaffJson.StrictString.class) String confirmedStaffId) {}

    record ChangeStatusRequest(
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = StaffJson.StrictLong.class) Long expectedRevision,
            @JsonDeserialize(using = StaffJson.StrictString.class) String confirmedStaffId,
            @JsonDeserialize(using = StaffJson.StrictString.class) String state,
            @JsonDeserialize(using = StaffJson.PresentString.class) Optional<String> reason,
            @JsonDeserialize(using = StaffJson.StrictBoolean.class) Boolean accessReviewed,
            @JsonDeserialize(using = StaffJson.PresentFlag.class) Boolean resetPassword,
            @JsonDeserialize(using = StaffJson.PresentFlag.class) Boolean temporaryPassword) {}

    record IssueRecoveryRequest(
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = StaffJson.StrictLong.class) Long expectedRevision,
            @JsonDeserialize(using = StaffJson.StrictString.class) String confirmedStaffId,
            @JsonDeserialize(using = StaffJson.PresentFlag.class) Boolean temporaryPassword) {}

    record CountryOptionResponse(String code, String name) {}

    record AccountListItemResponse(UUID id, String staffId, String name, String state, long revision,
            boolean activated, List<String> attention, Instant lastSignInAt) {}

    record AccountListResponse(List<AccountListItemResponse> items, UUID nextCursor,
            List<CountryOptionResponse> countries, String shipLocalDate) {
        static AccountListResponse from(AccountList source) {
            return new AccountListResponse(
                    source.items().stream().map(i -> new AccountListItemResponse(
                            i.id(), i.staffId(), i.name(), i.state(), i.revision(), i.activated(),
                            i.attention(), i.lastSignInAt())).toList(),
                    source.nextCursor(),
                    source.countries().stream().map(c -> new CountryOptionResponse(c.code(), c.name())).toList(),
                    source.shipLocalDate());
        }
    }

    record IdentitySnapshotResponse(String fullName, String dateOfBirth, String documentType,
            String issuingCountry, String documentNumber, String expirationDate,
            @JsonInclude(JsonInclude.Include.NON_NULL) String duplicateJustification) {
        static IdentitySnapshotResponse from(ProtectedIdentity source) {
            return source == null ? null : new IdentitySnapshotResponse(
                    source.fullName(), source.dateOfBirth(), source.documentType(), source.issuingCountry(),
                    source.documentNumber(), source.expirationDate(), source.duplicateJustification());
        }
    }

    record VenueAssignmentResponse(String venueType, UUID venueId, UUID roleId, String roleName) {}

    record StatusChangeResponse(String fromState, String toState, String reason, String changedBy, Instant changedAt) {}

    record AccountDetailResponse(UUID id, String staffId, String name, String state, long revision,
            boolean activated, IdentitySnapshotResponse identity, List<String> administrativePermissions,
            List<VenueAssignmentResponse> venueAssignments, List<VenueAssignmentResponse> assignments,
            String signInStatus, boolean signedInNow, Instant temporaryPasswordExpiresAt, Instant createdAt,
            String createdBy, Instant lastSignInAt, StatusChangeResponse lastStatusChange) {
        static AccountDetailResponse from(AccountDetail source) {
            var assignments = source.venueAssignments().stream()
                    .map(a -> new VenueAssignmentResponse(a.venueType(), a.venueId(), a.roleId(), a.roleName()))
                    .toList();
            StatusChangeResponse statusChange = source.lastStatusChange() == null ? null
                    : new StatusChangeResponse(source.lastStatusChange().fromState(), source.lastStatusChange().toState(),
                            source.lastStatusChange().reason(), source.lastStatusChange().changedBy(),
                            source.lastStatusChange().changedAt());
            return new AccountDetailResponse(source.id(), source.staffId(), source.name(), source.state(),
                    source.revision(), source.activated(), IdentitySnapshotResponse.from(source.identity()),
                    source.administrativePermissions(), assignments, assignments, source.signInStatus(),
                    source.signedInNow(), source.temporaryPasswordExpiresAt(), source.createdAt(),
                    source.createdBy(), source.lastSignInAt(), statusChange);
        }
    }

    record IdentityFieldChangeResponse(String field, String before, String after) {}

    record IdentityHistoryItemResponse(UUID id, long version, IdentitySnapshotResponse identity,
            List<IdentityFieldChangeResponse> changes, String changedBy, Instant changedAt) {}

    record IdentityHistoryResponse(List<IdentityHistoryItemResponse> items, UUID nextCursor) {
        static IdentityHistoryResponse from(IdentityHistory source) {
            return new IdentityHistoryResponse(
                    source.items().stream().map(item -> new IdentityHistoryItemResponse(
                            item.id(), item.version(), IdentitySnapshotResponse.from(item.identity()),
                            item.changes().stream().map(c -> new IdentityFieldChangeResponse(
                                    c.field(), c.before(), c.after())).toList(),
                            item.changedBy(), item.changedAt())).toList(),
                    source.nextCursor());
        }
    }

    record AccountMutationResponse(String staffId, long revision, String state, List<String> warnings,
            Instant expiresAt, @JsonInclude(JsonInclude.Include.NON_NULL) String temporaryPassword) {
        static AccountMutationResponse from(AccountMutationResult source) {
            return new AccountMutationResponse(source.staffId(), source.revision(), source.state(),
                    source.warnings(), source.expiresAt(), source.temporaryPassword());
        }
    }

    private final StaffAccountService service;

    StaffAccountController(StaffAccountService service) {
        this.service = service;
    }

    @GetMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AccountListResponse list(@RequestParam(required = false) String before,
            @RequestParam(required = false) String limit, HttpServletRequest http) {
        return AccountListResponse.from(service.list(before, limit, requestId(http)));
    }

    @PostMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ResponseEntity<AccountMutationResponse> create(@RequestBody CreateAccountRequest body, HttpServletRequest http) {
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        var result = service.create(new CreateCommand(
                body.mutationId(),
                body.identity() == null ? null : body.identity().toDomain(),
                body.identityVerified(),
                body.duplicateJustification(),
                Boolean.TRUE.equals(body.temporaryPassword()),
                requestId(http)));
        return ResponseEntity.status(result.status()).body(AccountMutationResponse.from(result));
    }

    @PostMapping("/search")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AccountListResponse search(@RequestBody(required = false) SearchAccountsRequest body, HttpServletRequest http) {
        var command = body == null
                ? new SearchCommand(null, null, null, null, null, requestId(http))
                : new SearchCommand(body.q(), body.state(), body.attention(), body.before(), body.limit(), requestId(http));
        return AccountListResponse.from(service.search(command));
    }

    @GetMapping("/{staffId}")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AccountDetailResponse read(@PathVariable String staffId, HttpServletRequest http) {
        requireStaffId(staffId);
        return AccountDetailResponse.from(service.read(staffId, requestId(http)));
    }

    @GetMapping("/{staffId}/identity-history")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    IdentityHistoryResponse identityHistory(@PathVariable String staffId,
            @RequestParam(required = false) String before,
            @RequestParam(required = false) String limit, HttpServletRequest http) {
        requireStaffId(staffId);
        return IdentityHistoryResponse.from(service.identityHistory(staffId, before, limit, requestId(http)));
    }

    @PutMapping("/{staffId}/identity")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AccountMutationResponse changeIdentity(@PathVariable String staffId, @RequestBody ChangeIdentityRequest body,
            HttpServletRequest http) {
        requireStaffId(staffId);
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        var result = service.changeIdentity(new ChangeIdentityCommand(
                staffId, body.mutationId(), body.expectedRevision(),
                body.identity() == null ? null : body.identity().toDomain(),
                body.identityVerified(), body.duplicateJustification(), body.confirmedStaffId(), requestId(http)));
        return AccountMutationResponse.from(result);
    }

    @PostMapping("/{staffId}/status")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AccountMutationResponse changeStatus(@PathVariable String staffId, @RequestBody ChangeStatusRequest body,
            HttpServletRequest http) {
        requireStaffId(staffId);
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        var result = service.changeStatus(new ChangeStatusCommand(
                staffId, body.mutationId(), body.expectedRevision(), body.confirmedStaffId(), body.state(),
                body.reason(), body.accessReviewed(), Boolean.TRUE.equals(body.resetPassword()),
                Boolean.TRUE.equals(body.temporaryPassword()), requestId(http)));
        return AccountMutationResponse.from(result);
    }

    @PostMapping("/{staffId}/recovery")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AccountMutationResponse issueRecovery(@PathVariable String staffId, @RequestBody IssueRecoveryRequest body,
            HttpServletRequest http) {
        requireStaffId(staffId);
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        var result = service.issueRecovery(new IssueRecoveryCommand(
                staffId, body.mutationId(), body.expectedRevision(), body.confirmedStaffId(),
                Boolean.TRUE.equals(body.temporaryPassword()), requestId(http)));
        return AccountMutationResponse.from(result);
    }

    private static void requireStaffId(String staffId) {
        if (staffId == null || !STAFF_ID.matcher(staffId).matches()) {
            throw StaffProblem.invalidRequest();
        }
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }
}
