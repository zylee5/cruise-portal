package com.cruiseportal;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Shared HTTP error body across all modules (TDD §2.2). */
public record ApiError(String code, String message, UUID requestId, @JsonIgnore Map<String, Object> details) {
    public static final String REQUEST_ID_ATTRIBUTE = ApiError.class.getName() + ".requestId";

    public ApiError {
        details = details == null || details.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }

    public static ApiError of(String code, String message, UUID requestId) {
        return new ApiError(code, message, requestId, Map.of());
    }

    public static ApiError withDetails(String code, String message, UUID requestId, Map<String, Object> details) {
        return new ApiError(code, message, requestId, details);
    }

    @JsonAnyGetter
    public Map<String, Object> extraFields() {
        return details;
    }
}
