package com.cruiseportal;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.util.InvalidMimeTypeException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.databind.DatabindException;

/**
 * Shared MVC exception mapping for routing, input-binding, and authorization failures (Q1, TDD §2.2, ARC-12.1).
 * Only the client-input exceptions named here give 400. Other exceptions, including IllegalArgumentException,
 * reach the portal adapter, which rolls back, logs one sanitized line, and returns 503.
 * Each error body sets its JSON content type, so the Accept header of the request cannot stop the error body.
 */
@RestControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
class ApiExceptionHandler {
    private static final String INVALID_REQUEST_MESSAGE = "Some details aren't valid. Check the highlighted fields.";
    private static final String ACCESS_DENIED_MESSAGE = "You do not have access to this operation.";
    private static final String NOT_ACCEPTABLE_MESSAGE = "This resource is available as JSON only.";

    @ExceptionHandler({
            NoHandlerFoundException.class,
            NoResourceFoundException.class,
            HttpRequestMethodNotSupportedException.class,
            HttpMediaTypeNotSupportedException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            InvalidMediaTypeException.class,
            InvalidMimeTypeException.class
    })
    ResponseEntity<ApiError> invalidRequest(HttpServletRequest request) {
        return json(400, ApiError.of("INVALID_REQUEST", INVALID_REQUEST_MESSAGE, requestId(request)));
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ApiError> notAcceptable(HttpServletRequest request) {
        return json(406, ApiError.of("NOT_ACCEPTABLE", NOT_ACCEPTABLE_MESSAGE, requestId(request)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> unreadableBody(HttpMessageNotReadableException exception, HttpServletRequest request) {
        String field = firstField(exception);
        if (field != null) {
            return json(400, ApiError.withDetails(
                    "INVALID_REQUEST", INVALID_REQUEST_MESSAGE, requestId(request), Map.of("fields", List.of(field))));
        }
        return json(400, ApiError.of("INVALID_REQUEST", INVALID_REQUEST_MESSAGE, requestId(request)));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> invalidBody(MethodArgumentNotValidException exception, HttpServletRequest request) {
        String field = RequestValidation.firstInvalidField(exception);
        if (field != null) {
            return json(400, ApiError.withDetails(
                    "INVALID_REQUEST", INVALID_REQUEST_MESSAGE, requestId(request), Map.of("fields", List.of(field))));
        }
        return json(400, ApiError.of("INVALID_REQUEST", INVALID_REQUEST_MESSAGE, requestId(request)));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> accessDenied(HttpServletRequest request) {
        return json(403, ApiError.of("ACCESS_DENIED", ACCESS_DENIED_MESSAGE, requestId(request)));
    }

    /** Builds an error response with a preset JSON content type, which skips Accept negotiation for the body. */
    private static ResponseEntity<ApiError> json(int status, ApiError body) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    private static String firstField(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof DatabindException databind && !databind.getPath().isEmpty()) {
                var parts = new java.util.ArrayList<String>();
                for (var reference : databind.getPath()) {
                    if (reference.getIndex() >= 0) {
                        break;
                    }
                    if (reference.getPropertyName() != null && !reference.getPropertyName().isEmpty()) {
                        parts.add(reference.getPropertyName());
                    }
                }
                if (!parts.isEmpty()) {
                    return String.join(".", parts);
                }
            }
        }
        return null;
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }
}
