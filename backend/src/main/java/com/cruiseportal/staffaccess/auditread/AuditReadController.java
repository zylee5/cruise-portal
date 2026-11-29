package com.cruiseportal.staffaccess.auditread;

import com.cruiseportal.ApiError;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.audit.api.AuditPage;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/staff/audit/events", produces = MediaType.APPLICATION_JSON_VALUE)
class AuditReadController {
    record AuditEventItemResponse(UUID id, Instant occurredAt, UUID actorAccountId, String actorStaffId, String action,
            String targetType, String targetId, @JsonInclude(JsonInclude.Include.NON_NULL) Long targetRevision,
            String outcome, UUID requestId, String reasonCode) {}

    record AuditReadResponse(List<AuditEventItemResponse> items, UUID nextCursor) {
        static AuditReadResponse from(AuditPage page) {
            var items = page.items().stream().map(e -> new AuditEventItemResponse(
                    e.id(), e.entry().occurredAt(), e.entry().actorAccountId(), e.entry().actorStaffId(),
                    e.entry().action(), e.entry().targetType(), e.entry().targetId(), e.entry().targetRevision(),
                    e.entry().outcome(), e.entry().requestId(), e.entry().reasonCode())).toList();
            return new AuditReadResponse(items, page.nextCursor());
        }
    }

    private final AuditReadService service;

    AuditReadController(AuditReadService service) {
        this.service = service;
    }

    @GetMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    AuditReadResponse read(@RequestParam(required = false) String before,
            @RequestParam(required = false) String limit, HttpServletRequest http) {
        return AuditReadResponse.from(service.read(before, limit, requestId(http)));
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }
}
