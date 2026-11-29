package com.cruiseportal.dining;

import com.cruiseportal.staffaccess.api.StaffRouteHandler.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A rejected dining request. Public for the dining capability packages. */
public final class DiningProblem extends RuntimeException {
    private final int status;
    private final String code;
    private final String field;
    private Map<String, Object> details = Map.of();

    public DiningProblem(int status, String code, String message) {
        this(status, code, message, null);
    }

    private DiningProblem(int status, String code, String message, String field) {
        super(message);
        this.status = status;
        this.code = code;
        this.field = field;
    }

    public DiningProblem details(Map<String, Object> value) {
        details = value;
        return this;
    }

    public static DiningProblem field(String field) {
        return new DiningProblem(400, "INVALID_REQUEST", "Enter a valid value.", field);
    }

    public static void require(boolean valid, String field) {
        if (!valid) {
            throw field(field);
        }
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public String fieldName() {
        return field;
    }

    Map<String, Object> details() {
        return details;
    }

    public Response response(UUID requestId) {
        var body = new LinkedHashMap<String, Object>();
        body.put("code", code);
        body.put("message", getMessage());
        body.put("requestId", requestId);
        if (field != null) {
            body.put("fields", List.of(field));
        }
        body.putAll(details);
        return new Response(status, body);
    }
}
