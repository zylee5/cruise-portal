package com.cruiseportal.audit.api;

import java.util.UUID;
public interface AuditTrail {
    UUID append(AuditEventDetails entry);
    AuditPage read(AuditQuery query);
}
