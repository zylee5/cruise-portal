package com.cruiseportal.staffaccess.api;

import java.util.Map;
import java.util.UUID;

/** Handles module routes after staff authentication and CSRF checks. */
public interface StaffRouteHandler {
    record FileBody(byte[] bytes, Map<String, String> headers) {}

    record Response(int status, Object body) {}

    String prefix();

    Response authorizeUpload(String path, UUID requestId);

    Response handle(String method, String path, Map<String, String> input, UUID requestId);
}
