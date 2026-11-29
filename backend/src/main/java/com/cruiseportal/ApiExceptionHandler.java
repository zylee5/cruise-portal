package com.cruiseportal;

import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Shared MVC exception mapping for routing, input-binding, and authorization failures (Q1, TDD §2.2).
 * Unexpected exceptions are not caught here so the portal adapter rolls back, logs, and returns 503.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
class ApiExceptionHandler {
    private static final String INVALID_REQUEST_MESSAGE = "Some details aren't valid. Check the highlighted fields.";
    private static final String ACCESS_DENIED_MESSAGE = "You do not have access to this operation.";

    @ExceptionHandler({
            NoHandlerFoundException.class,
            NoResourceFoundException.class,
            HttpRequestMethodNotSupportedException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            IllegalArgumentException.class
    })
    ResponseEntity<ApiError> invalidRequest(HttpServletRequest request) {
        return ResponseEntity.badRequest()
                .body(ApiError.of("INVALID_REQUEST", INVALID_REQUEST_MESSAGE, requestId(request)));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> accessDenied(HttpServletRequest request) {
        return ResponseEntity.status(403)
                .body(ApiError.of("ACCESS_DENIED", ACCESS_DENIED_MESSAGE, requestId(request)));
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }
}
