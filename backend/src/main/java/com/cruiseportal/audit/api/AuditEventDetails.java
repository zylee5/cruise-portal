package com.cruiseportal.audit.api;

import java.time.Instant;
import java.util.UUID;
public record AuditEventDetails(Instant occurredAt, UUID actorAccountId, String actorStaffId, String action,
        String targetType, String targetId, String outcome, UUID requestId, String reasonCode, Long targetRevision) {
    public AuditEventDetails(Instant occurredAt, UUID actorAccountId, String actorStaffId, String action,
            String targetType, String targetId, String outcome, UUID requestId, String reasonCode) {
        this(occurredAt, actorAccountId, actorStaffId, action, targetType, targetId, outcome, requestId, reasonCode, null);
    }
}
