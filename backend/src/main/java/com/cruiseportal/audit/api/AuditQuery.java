package com.cruiseportal.audit.api;

import java.util.UUID;
public record AuditQuery(UUID before, int limit) {}
