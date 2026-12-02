package com.cruiseportal.staffaccess.password;

import com.cruiseportal.ApiError;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.staffaccess.StaffJson;
import com.cruiseportal.staffaccess.StaffProblem;
import com.cruiseportal.staffaccess.portal.StaffSessions;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping(value = "/api/v1/staff/auth/password", produces = MediaType.APPLICATION_JSON_VALUE)
class PasswordController {
    record ChangePasswordRequest(
            @JsonDeserialize(using = StaffJson.StrictString.class) String temporaryPassword,
            @JsonDeserialize(using = StaffJson.StrictString.class) String newPassword,
            @JsonDeserialize(using = StaffJson.StrictString.class) String confirmPassword) {}

    private final PasswordService service;

    PasswordController(PasswordService service) {
        this.service = service;
    }

    @PostMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ResponseEntity<Void> changePassword(@RequestBody(required = false) ChangePasswordRequest body,
            HttpServletRequest request) {
        var command = body == null
                ? new PasswordService.Command(null, null, null, requestId(request))
                : new PasswordService.Command(body.temporaryPassword(), body.newPassword(),
                        body.confirmPassword(), requestId(request));
        var prepared = service.prepareChangePassword(
                command, StaffSessions.sessionCookie(request), request.getHeader("X-CSRF-TOKEN"));
        if (prepared.reuseRejected()) {
            request.setAttribute(StaffSessions.SKIP_ACTIVITY_RENEWAL_ATTRIBUTE, Boolean.TRUE);
            throw StaffProblem.invalidField("newPassword");
        }
        request.setAttribute(StaffSessions.PENDING_WORK_ATTRIBUTE, prepared.pendingWork());
        return ResponseEntity.noContent().build();
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }
}
