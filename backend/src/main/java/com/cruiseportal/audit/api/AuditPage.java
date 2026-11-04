package com.cruiseportal.audit.api;

import java.util.List;
import java.util.UUID;
public record AuditPage(List<AuditEvent> items, UUID nextCursor) {
    public AuditPage { items = List.copyOf(items); }
}
