package com.cruiseportal.audit.api;

import java.util.Optional;
import java.util.UUID;
public interface AuditTrail {
    UUID append(AuditEventDetails entry);
    AuditPage read(AuditQuery query);
    /** Newest event with this action, target ID, and outcome. */
    Optional<AuditEvent> latest(String action, String targetId, String outcome);
}
