package com.cruiseportal.staffaccess.venue;

import com.cruiseportal.ApiError;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.staffaccess.StaffJson;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.venue.AssignmentService.AssignmentEntryInput;
import com.cruiseportal.staffaccess.venue.AssignmentService.AssignmentList;
import com.cruiseportal.staffaccess.venue.AssignmentService.ReplaceCommand;
import com.cruiseportal.staffaccess.venue.AssignmentService.SingleCommand;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping(value = "/api/v1/staff/accounts/{staffId}/assignments", produces = MediaType.APPLICATION_JSON_VALUE)
class AssignmentController {
    private static final Pattern STAFF_ID = Pattern.compile("^STAFF-[0-9]{6,19}$");
    private static final Pattern VENUE_TYPE = Pattern.compile("^[A-Za-z0-9_-]+$");

    record AssignmentEntryRequest(
            @JsonDeserialize(using = StaffJson.StrictString.class) String venueType,
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID venueId,
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID roleId) {}

    record ReplaceAssignmentsRequest(
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = StaffJson.StrictLong.class) Long expectedAssignmentRevision,
            List<AssignmentEntryRequest> assignments) {}

    record ChangeAssignmentRequest(
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = StaffJson.StrictLong.class) Long expectedAssignmentRevision,
            @JsonDeserialize(using = StaffJson.NullableUuid.class) Optional<UUID> roleId) {}

    record AssignmentItemResponse(String venueType, UUID venueId, UUID roleId, String roleName) {}

    record AssignmentListResponse(List<AssignmentItemResponse> items, long assignmentRevision) {
        static AssignmentListResponse from(AssignmentList source) {
            return new AssignmentListResponse(
                    source.items().stream().map(i -> new AssignmentItemResponse(
                            i.venueType(), i.venueId(), i.roleId(), i.roleName())).toList(),
                    source.assignmentRevision());
        }
    }

    private final AssignmentService service;

    AssignmentController(AssignmentService service) {
        this.service = service;
    }

    @GetMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AssignmentListResponse list(@PathVariable String staffId) {
        requireStaffId(staffId);
        return AssignmentListResponse.from(service.list(staffId));
    }

    @PutMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AssignmentListResponse replaceAll(@PathVariable String staffId, @RequestBody ReplaceAssignmentsRequest body,
            HttpServletRequest http) {
        requireStaffId(staffId);
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        List<AssignmentEntryInput> entries = body.assignments() == null ? null
                : body.assignments().stream()
                        .map(e -> e == null ? null : new AssignmentEntryInput(e.venueType(), e.venueId(), e.roleId()))
                        .toList();
        var result = service.replaceAll(new ReplaceCommand(staffId, body.mutationId(),
                body.expectedAssignmentRevision(), entries, requestId(http)));
        return AssignmentListResponse.from(result);
    }

    @PutMapping("/{venueType}/{venueId}")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AssignmentListResponse changeSingle(@PathVariable String staffId, @PathVariable String venueType,
            @PathVariable UUID venueId, @RequestBody ChangeAssignmentRequest body, HttpServletRequest http) {
        requireStaffId(staffId);
        if (venueType == null || !VENUE_TYPE.matcher(venueType).matches()) {
            throw StaffProblem.invalidRequest();
        }
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        var result = service.changeSingle(new SingleCommand(staffId, venueType, venueId, body.mutationId(),
                body.expectedAssignmentRevision(), body.roleId(), requestId(http)));
        return AssignmentListResponse.from(result);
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
