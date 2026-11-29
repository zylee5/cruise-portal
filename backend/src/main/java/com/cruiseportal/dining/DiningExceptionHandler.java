package com.cruiseportal.dining;

import com.cruiseportal.ApiError;
import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.dining.reservation.ReservationResponse;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps DiningProblem domain rejections to the shared HTTP error body (TDD §2.2). */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class DiningExceptionHandler {
    @ExceptionHandler(DiningProblem.class)
    ResponseEntity<ApiError> problem(DiningProblem problem, HttpServletRequest request) {
        return response(problem, request);
    }

    static ResponseEntity<ApiError> response(DiningProblem problem, HttpServletRequest request) {
        var extra = new LinkedHashMap<String, Object>();
        if (problem.fieldName() != null) {
            extra.put("fields", List.of(problem.fieldName()));
        }
        problem.details().forEach((key, value) -> extra.put(
                key, value instanceof ReservationQueryService.Reservation reservation
                        ? ReservationResponse.from(reservation) : value));
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        UUID requestId = value instanceof UUID id ? id : UUID.randomUUID();
        // A preset JSON content type skips Accept negotiation for the error body (ARC-12.1).
        return ResponseEntity.status(problem.status()).contentType(MediaType.APPLICATION_JSON)
                .body(ApiError.withDetails(problem.code(), problem.getMessage(), requestId, extra));
    }
}
