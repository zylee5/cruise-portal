package com.cruiseportal.staffaccess.portal;

import com.cruiseportal.ApiError;
import com.cruiseportal.staffaccess.StaffProblem;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Legacy staff portal HTTP result envelope shared by portal request handling and unmigrated staff handlers
 * until ARC-13–ARC-16. Uses the shared {@link ApiError} body (TDD §2.2). Public within the staffaccess module only.
 */
public record StaffResult(int status, Object body, String cookie, Long retry) {
    public static StaffResult error(int status, String code, UUID request) {
        return new StaffResult(status, ApiError.of(code, StaffProblem.message(code), request), null, null);
    }

    public static StaffResult invalidRequest(UUID request, String... fields) {
        return new StaffResult(400, ApiError.withDetails("INVALID_REQUEST",
                StaffProblem.message("INVALID_REQUEST"), request,
                Map.of("fields", List.of(fields))), null, null);
    }
}
