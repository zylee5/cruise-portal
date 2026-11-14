package com.cruiseportal.passenger.api;

import java.util.UUID;

/** Handles module routes after passenger authentication, eligibility, and CSRF checks. */
public interface PassengerRouteHandler {
    record FileBody(byte[] bytes, java.util.Map<String, String> headers) {}

    record Response(int status, Object body) {}

    String prefix();

    default boolean supports(String path) {
        return path.startsWith(prefix() + "/");
    }

    Response handle(String method, String path, String body, UUID requestId);
}
