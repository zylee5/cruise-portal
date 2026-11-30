package com.cruiseportal.staffaccess.venue;

import com.cruiseportal.ApiError;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.staffaccess.StaffJson;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.venue.VenueRoleService.AssignedStaff;
import com.cruiseportal.staffaccess.venue.VenueRoleService.ChangeCommand;
import com.cruiseportal.staffaccess.venue.VenueRoleService.CreateCommand;
import com.cruiseportal.staffaccess.venue.VenueRoleService.DeleteCommand;
import com.cruiseportal.staffaccess.venue.VenueRoleService.PreviewCommand;
import com.cruiseportal.staffaccess.venue.VenueRoleService.Role;
import com.cruiseportal.staffaccess.venue.VenueRoleService.RoleImpact;
import com.cruiseportal.staffaccess.venue.VenueRoleService.RoleList;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping(value = "/api/v1/staff/roles", produces = MediaType.APPLICATION_JSON_VALUE)
class VenueRoleController {
    record CreateVenueRoleRequest(
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = StaffJson.StrictString.class) String venueType,
            @JsonDeserialize(using = StaffJson.StrictString.class) String name,
            @JsonDeserialize(using = StaffJson.StrictStringList.class) List<String> permissions) {}

    record PreviewVenueRoleRequest(
            @JsonDeserialize(using = StaffJson.StrictString.class) String name,
            @JsonDeserialize(using = StaffJson.StrictStringList.class) List<String> permissions) {}

    record ChangeVenueRoleRequest(
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = StaffJson.StrictLong.class) Long expectedRevision,
            @JsonDeserialize(using = StaffJson.StrictBoolean.class) Boolean confirmed,
            @JsonDeserialize(using = StaffJson.StrictString.class) String name,
            @JsonDeserialize(using = StaffJson.StrictStringList.class) List<String> permissions,
            @JsonDeserialize(using = StaffJson.StrictString.class) String impactToken) {}

    record DeleteVenueRoleRequest(
            @JsonDeserialize(using = StaffJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = StaffJson.StrictLong.class) Long expectedRevision,
            @JsonDeserialize(using = StaffJson.StrictBoolean.class) Boolean confirmed) {}

    record VenueRoleResponse(UUID id, VenueType venueType, String name, long revision, List<String> permissions,
            long assignedStaffCount, long assignedVenueCount) {
        static VenueRoleResponse from(Role source) {
            return new VenueRoleResponse(source.id(), source.venueType(), source.name(), source.revision(),
                    source.permissions(), source.assignedStaffCount(), source.assignedVenueCount());
        }
    }

    record VenueRoleListResponse(List<VenueRoleResponse> items, Map<VenueType, List<String>> permissionCatalog) {
        static VenueRoleListResponse from(RoleList source) {
            return new VenueRoleListResponse(
                    source.items().stream().map(VenueRoleResponse::from).toList(),
                    source.permissionCatalog());
        }
    }

    record AffectedVenueResponse(VenueType venueType, UUID venueId) {}

    record AffectedStaffResponse(String staffId, String name, List<AffectedVenueResponse> venues) {}

    record AssignedStaffResponse(String staffId, String name, String accountState, List<AffectedVenueResponse> venues) {}

    record AssignedStaffListResponse(List<AssignedStaffResponse> items) {
        static AssignedStaffListResponse from(List<AssignedStaff> source) {
            return new AssignedStaffListResponse(source.stream().map(staff -> new AssignedStaffResponse(
                    staff.staffId(), staff.name(), staff.accountState(),
                    staff.venues().stream().map(v -> new AffectedVenueResponse(v.venueType(), v.venueId())).toList()))
                    .toList());
        }
    }

    record VenueRoleImpactResponse(List<AffectedStaffResponse> affected, List<String> addedPermissions,
            List<String> removedPermissions, long revision, String impactToken) {
        static VenueRoleImpactResponse from(RoleImpact source) {
            return new VenueRoleImpactResponse(
                    source.affected().stream().map(staff -> new AffectedStaffResponse(
                            staff.staffId(), staff.name(),
                            staff.venues().stream().map(v -> new AffectedVenueResponse(v.venueType(), v.venueId())).toList()))
                            .toList(),
                    source.addedPermissions(), source.removedPermissions(), source.revision(), source.impactToken());
        }
    }

    private final VenueRoleService service;

    VenueRoleController(VenueRoleService service) {
        this.service = service;
    }

    @GetMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    VenueRoleListResponse list() {
        return VenueRoleListResponse.from(service.list());
    }

    @PostMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ResponseEntity<VenueRoleResponse> create(@RequestBody CreateVenueRoleRequest body, HttpServletRequest http) {
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        var created = service.create(new CreateCommand(
                body.mutationId(), body.venueType(), body.name(), body.permissions(), requestId(http)));
        return ResponseEntity.status(201).body(VenueRoleResponse.from(created));
    }

    @GetMapping("/{roleId}/assignments")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AssignedStaffListResponse assignedStaff(@PathVariable UUID roleId, HttpServletRequest http) {
        return AssignedStaffListResponse.from(service.assignedStaff(roleId, requestId(http)));
    }

    @PostMapping("/{roleId}/preview")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    VenueRoleImpactResponse preview(@PathVariable UUID roleId, @RequestBody PreviewVenueRoleRequest body,
            HttpServletRequest http) {
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        var impact = service.preview(new PreviewCommand(roleId, body.name(), body.permissions(), requestId(http)));
        return VenueRoleImpactResponse.from(impact);
    }

    @PutMapping("/{roleId}")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    VenueRoleResponse change(@PathVariable UUID roleId, @RequestBody ChangeVenueRoleRequest body,
            HttpServletRequest http) {
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        var saved = service.change(new ChangeCommand(roleId, body.mutationId(), body.expectedRevision(),
                body.confirmed(), body.name(), body.permissions(), body.impactToken(), requestId(http)));
        return VenueRoleResponse.from(saved);
    }

    @PostMapping("/{roleId}/delete")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ResponseEntity<Void> delete(@PathVariable UUID roleId, @RequestBody DeleteVenueRoleRequest body,
            HttpServletRequest http) {
        if (body == null) {
            throw StaffProblem.invalidRequest();
        }
        service.delete(new DeleteCommand(roleId, body.mutationId(), body.expectedRevision(),
                body.confirmed(), requestId(http)));
        return ResponseEntity.noContent().build();
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }
}
