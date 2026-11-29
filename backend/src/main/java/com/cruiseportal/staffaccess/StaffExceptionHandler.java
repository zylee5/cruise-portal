package com.cruiseportal.staffaccess;

import com.cruiseportal.ApiError;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps StaffProblem domain rejections to the shared HTTP error body (TDD §2.2). */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class StaffExceptionHandler {
    @ExceptionHandler(StaffProblem.class)
    ResponseEntity<ApiError> problem(StaffProblem problem, HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        UUID requestId = value instanceof UUID id ? id : UUID.randomUUID();
        ApiError body = problem.fieldName() == null
                ? ApiError.of(problem.code(), problem.getMessage(), requestId)
                : ApiError.withDetails(problem.code(), problem.getMessage(), requestId,
                        Map.of("fields", List.of(problem.fieldName())));
        // A preset JSON content type skips Accept negotiation for the error body (ARC-12.1).
        return ResponseEntity.status(problem.status()).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
