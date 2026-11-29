package com.cruiseportal.dining.reservation;

import com.cruiseportal.SessionActivity;
import com.cruiseportal.dining.reservation.ReservationCommandService.AddAttendees;
import com.cruiseportal.dining.reservation.ReservationCommandService.CancelReservation;
import com.cruiseportal.dining.reservation.ReservationCommandService.CreateReservation;
import com.cruiseportal.dining.reservation.ReservationCommandService.RemoveAttendee;
import com.cruiseportal.dining.reservation.ReservationCommandService.ReservationChange;
import com.cruiseportal.dining.reservation.ReservationCommandService.TransferReservation;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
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

/**
 * Passenger reservation routes. Bean Validation checks the request records before the service runs (ARC-12.1).
 * The service then applies the attendee, eligibility, and manager rules.
 */
@RestController
@RequestMapping(value = "/api/v1/passenger/dining/reservations", produces = MediaType.APPLICATION_JSON_VALUE)
class PassengerReservationController {
    private static final String UUID_PATTERN = "[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";

    record CreateReservationRequest(
            @NotNull @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @NotNull @JsonDeserialize(using = StrictUuidDeserializer.class) UUID sessionId,
            @NotNull @ArraySchema(minItems = 1, maxItems = 20, uniqueItems = true)
            @JsonDeserialize(using = StrictUuidListDeserializer.class) List<UUID> attendeeIds) {}

    record TransferReservationRequest(
            @NotNull @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @NotNull @PositiveOrZero @JsonDeserialize(using = StrictLongDeserializer.class) Long expectedRevision,
            @NotNull @JsonDeserialize(using = StrictUuidDeserializer.class) UUID newManagerId) {}

    record AddReservationAttendeesRequest(
            @NotNull @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @NotNull @PositiveOrZero @JsonDeserialize(using = StrictLongDeserializer.class) Long expectedRevision,
            @NotNull @ArraySchema(minItems = 1, maxItems = 20, uniqueItems = true)
            @JsonDeserialize(using = StrictUuidListDeserializer.class) List<UUID> attendeeIds) {}

    record RemoveReservationAttendeeRequest(
            @NotNull @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @NotNull @PositiveOrZero @JsonDeserialize(using = StrictLongDeserializer.class) Long expectedRevision) {}

    record CancelReservationRequest(
            @NotNull @JsonDeserialize(using = StrictUuidDeserializer.class) UUID mutationId,
            @NotNull @PositiveOrZero @JsonDeserialize(using = StrictLongDeserializer.class) Long expectedRevision) {}

    record ReservationConflictResponse(String code, String message, UUID requestId, ReservationResponse reservation) {}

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
    @Operation(summary = "Create a dining reservation for booking group members",
            responses = @ApiResponse(responseCode = "201", description = "Created",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ReservationResponse.class))))
    ResponseEntity<ReservationResponse> create(@Valid @RequestBody CreateReservationRequest request) {
        var reservation = commands.create(new CreateReservation(
                request.mutationId(), request.sessionId(), request.attendeeIds()));
        return ResponseEntity.status(201).body(ReservationResponse.from(reservation));
    }

    @GetMapping("/{reservationId}")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Read a dining reservation")
    ReservationResponse read(@PathVariable UUID reservationId) {
        return ReservationResponse.from(queries.read(reservationId));
    }

    @PostMapping("/{reservationId}/transfer")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Transfer dining reservation management",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Success",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ReservationResponse.class))),
                    @ApiResponse(responseCode = "409", description = "Conflict with current reservation when readable",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ReservationConflictResponse.class)))
            })
    ReservationResponse transfer(@PathVariable UUID reservationId, @Valid @RequestBody TransferReservationRequest request) {
        var reservation = commands.transfer(new TransferReservation(
                reservationId, request.mutationId(), request.expectedRevision(), request.newManagerId()));
        return ReservationResponse.from(reservation);
    }

    @PostMapping("/{reservationId}/attendees")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Add dining reservation attendees",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Success",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ReservationChangeResponse.class))),
                    @ApiResponse(responseCode = "409", description = "Conflict with current reservation when readable",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ReservationConflictResponse.class)))
            })
    ReservationChangeResponse addAttendees(@PathVariable UUID reservationId, @Valid @RequestBody AddReservationAttendeesRequest request) {
        var result = commands.add(new AddAttendees(
                reservationId, request.mutationId(), request.expectedRevision(), request.attendeeIds()));
        return ReservationChangeResponse.from(result);
    }

    @PostMapping("/{reservationId}/attendees/{passengerId}/remove")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Remove an attendee or leave",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Success",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ReservationChangeResponse.class))),
                    @ApiResponse(responseCode = "409", description = "Conflict with current reservation when readable",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ReservationConflictResponse.class)))
            })
    ReservationChangeResponse removeAttendee(@PathVariable UUID reservationId, @PathVariable UUID passengerId,
            @Valid @RequestBody RemoveReservationAttendeeRequest request) {
        var result = commands.remove(new RemoveAttendee(
                reservationId, passengerId, request.mutationId(), request.expectedRevision()));
        return ReservationChangeResponse.from(result);
    }

    @PostMapping("/{reservationId}/cancel")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Cancel a dining reservation",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Success",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ReservationChangeResponse.class))),
                    @ApiResponse(responseCode = "409", description = "Conflict with current reservation when readable",
                            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                                    schema = @Schema(implementation = ReservationConflictResponse.class)))
            })
    ReservationChangeResponse cancel(@PathVariable UUID reservationId, @Valid @RequestBody CancelReservationRequest request) {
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
