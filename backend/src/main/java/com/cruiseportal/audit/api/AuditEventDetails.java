package com.cruiseportal.audit.api;

import java.time.Instant;
import java.util.UUID;
public record AuditEventDetails(Instant occurredAt, UUID actorAccountId, String actorStaffId, String action,
        String targetType, String targetId, String outcome, UUID requestId, String reasonCode) {}
