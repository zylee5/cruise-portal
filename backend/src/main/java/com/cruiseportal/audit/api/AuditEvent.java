package com.cruiseportal.audit.api;

import java.util.UUID;
public record AuditEvent(UUID id, AuditEventDetails entry) {}
