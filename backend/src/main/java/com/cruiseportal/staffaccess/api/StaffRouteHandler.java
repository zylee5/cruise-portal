package com.cruiseportal.staffaccess.api;

import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Handles module routes after staff authentication and CSRF checks. */
public interface StaffRouteHandler {
    record FileBody(byte[] bytes, Map<String, String> headers) {}

    /** Deferred external file read so storage I/O runs outside the staff lock and transaction (F-06 §4, ARC-10). */
    record DeferredFileBody(Supplier<byte[]> fetch, Map<String, String> headers) {}

    record Response(int status, Object body) {}

    String prefix();

    Response authorizeUpload(String path, UUID requestId);

    /** Stages upload bytes in object storage outside the staff lock and transaction (F-06 §4, D-01-D-02). */
    default String stageUpload(String path, Map<String, String> input) {
        return null;
    }

    Response handle(String method, String path, Map<String, String> input, UUID requestId);
}
