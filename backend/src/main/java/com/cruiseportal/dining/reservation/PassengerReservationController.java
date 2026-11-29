package com.cruiseportal.dining.reservation;

import com.cruiseportal.SessionActivity;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.reservation.ReservationCommandService.AddAttendees;
import com.cruiseportal.dining.reservation.ReservationCommandService.CancelReservation;
import com.cruiseportal.dining.reservation.ReservationCommandService.CreateReservation;
import com.cruiseportal.dining.reservation.ReservationCommandService.RemoveAttendee;
import com.cruiseportal.dining.reservation.ReservationCommandService.ReservationChange;
import com.cruiseportal.dining.reservation.ReservationCommandService.TransferReservation;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping("/api/v1/passenger/dining/reservations")
class PassengerReservationController {
    private static final String UUID_PATTERN = "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";

    record CreateReservationRequest(
            @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @JsonDeserialize(using = StrictUuidDeserializer.class) UUID sessionId,
            @JsonDeserialize(using = StrictUuidListDeserializer.class) List<UUID> attendeeIds) {}

    record TransferReservationRequest(
            @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @JsonDeserialize(using = StrictLongDeserializer.class) Long expectedRevision,
            @JsonDeserialize(using = StrictUuidDeserializer.class) UUID newManagerId) {}

    record AddReservationAttendeesRequest(
            @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @JsonDeserialize(using = StrictLongDeserializer.class) Long expectedRevision,
            @JsonDeserialize(using = StrictUuidListDeserializer.class) List<UUID> attendeeIds) {}

    record RemoveReservationAttendeeRequest(
            @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @JsonDeserialize(using = StrictLongDeserializer.class) Long expectedRevision) {}

    record CancelReservationRequest(
            @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @JsonDeserialize(using = StrictLongDeserializer.class) Long expectedRevision) {}

    record ReservationChangeResponse(ReservationResponse reservation) {
        static ReservationChangeResponse from(ReservationChange source) {
            return new ReservationChangeResponse(ReservationResponse.from(source.reservation()));
        }
    }

    private final ReservationCommandService commands;
    private final ReservationQueryService queries;

    PassengerReservationController(ReservationCommandService commands, ReservationQueryService queries) {
        this.commands = commands;
        this.queries = queries;
    }

    @PostMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ResponseEntity<ReservationResponse> create(@RequestBody CreateReservationRequest request) {
        DiningProblem.require(request != null && request.mutationId() != null, "mutationId");
        DiningProblem.require(request.sessionId() != null, "sessionId");
        DiningProblem.require(request.attendeeIds() != null, "attendeeIds");
        var reservation = commands.create(new CreateReservation(
                request.mutationId(), request.sessionId(), request.attendeeIds()));
        return ResponseEntity.status(201).body(ReservationResponse.from(reservation));
    }

    @GetMapping("/{reservationId}")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ReservationResponse read(@PathVariable UUID reservationId) {
        return ReservationResponse.from(queries.read(reservationId));
    }

    @PostMapping("/{reservationId}/transfer")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ReservationResponse transfer(@PathVariable UUID reservationId, @RequestBody TransferReservationRequest request) {
        DiningProblem.require(request != null && request.mutationId() != null, "mutationId");
        DiningProblem.require(request.expectedRevision() != null && request.expectedRevision() >= 0, "expectedRevision");
        DiningProblem.require(request.newManagerId() != null, "newManagerId");
        var reservation = commands.transfer(new TransferReservation(
                reservationId, request.mutationId(), request.expectedRevision(), request.newManagerId()));
        return ReservationResponse.from(reservation);
    }

    @PostMapping("/{reservationId}/attendees")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ReservationChangeResponse addAttendees(@PathVariable UUID reservationId, @RequestBody AddReservationAttendeesRequest request) {
        DiningProblem.require(request != null && request.mutationId() != null, "mutationId");
        DiningProblem.require(request.expectedRevision() != null && request.expectedRevision() >= 0, "expectedRevision");
        DiningProblem.require(request.attendeeIds() != null, "attendeeIds");
        var result = commands.add(new AddAttendees(
                reservationId, request.mutationId(), request.expectedRevision(), request.attendeeIds()));
        return ReservationChangeResponse.from(result);
    }

    @PostMapping("/{reservationId}/attendees/{passengerId}/remove")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ReservationChangeResponse removeAttendee(@PathVariable UUID reservationId, @PathVariable UUID passengerId,
            @RequestBody RemoveReservationAttendeeRequest request) {
        DiningProblem.require(request != null && request.mutationId() != null, "mutationId");
        DiningProblem.require(request.expectedRevision() != null && request.expectedRevision() >= 0, "expectedRevision");
        var result = commands.remove(new RemoveAttendee(
                reservationId, passengerId, request.mutationId(), request.expectedRevision()));
        return ReservationChangeResponse.from(result);
    }

    @PostMapping("/{reservationId}/cancel")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ReservationChangeResponse cancel(@PathVariable UUID reservationId, @RequestBody CancelReservationRequest request) {
        DiningProblem.require(request != null && request.mutationId() != null, "mutationId");
        DiningProblem.require(request.expectedRevision() != null && request.expectedRevision() >= 0, "expectedRevision");
        var result = commands.cancel(new CancelReservation(
                reservationId, request.mutationId(), request.expectedRevision()));
        return ReservationChangeResponse.from(result);
    }

    static final class StrictUuidDeserializer extends ValueDeserializer<UUID> {
        @Override
        public UUID deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_STRING) {
                return (UUID) context.handleUnexpectedToken(UUID.class, parser);
            }
            String value = parser.getString();
            if (!value.matches(UUID_PATTERN)) {
                return (UUID) context.handleWeirdStringValue(UUID.class, value, "Invalid UUID");
            }
            return UUID.fromString(value);
        }
    }

    static final class StrictUuidListDeserializer extends ValueDeserializer<List<UUID>> {
        @Override
        public List<UUID> deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.START_ARRAY) {
                return (List<UUID>) context.handleUnexpectedToken(List.class, parser);
            }
            var values = new ArrayList<UUID>();
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.VALUE_STRING) {
                    context.handleUnexpectedToken(UUID.class, parser);
                }
                String value = parser.getString();
                if (!value.matches(UUID_PATTERN)) {
                    context.handleWeirdStringValue(UUID.class, value, "Invalid UUID");
                }
                values.add(UUID.fromString(value));
            }
            return List.copyOf(values);
        }
    }

    static final class StrictLongDeserializer extends ValueDeserializer<Long> {
        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                return (Long) context.handleUnexpectedToken(Long.class, parser);
            }
            return parser.getLongValue();
        }
    }
}
