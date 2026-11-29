package com.cruiseportal.dining;

import com.cruiseportal.ApiError;
import com.cruiseportal.RequestValidation;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Maps Bean Validation failures of Dining request records to the Dining field error (ARC-12.1).
 * The response is the same as DiningProblem.field: 400 INVALID_REQUEST, "Enter a valid value." and one field.
 */
@RestControllerAdvice(basePackages = "com.cruiseportal.dining")
@Order(Ordered.HIGHEST_PRECEDENCE)
class DiningValidationHandler {
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> invalidBody(MethodArgumentNotValidException exception, HttpServletRequest request) {
        String field = RequestValidation.firstInvalidField(exception);
        DiningProblem problem = field == null
                ? new DiningProblem(400, "INVALID_REQUEST", "Enter a valid value.")
                : DiningProblem.field(field);
        return DiningExceptionHandler.response(problem, request);
    }
}
