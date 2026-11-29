package com.cruiseportal.dining.session;

import com.cruiseportal.ApiError;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.dining.DiningJson;
import com.cruiseportal.dining.session.DiningSession.View;
import com.cruiseportal.dining.session.DiningSessionService.BatchCreate;
import com.cruiseportal.dining.session.DiningSessionService.BatchItemResult;
import com.cruiseportal.dining.session.DiningSessionService.BatchPreview;
import com.cruiseportal.dining.session.DiningSessionService.ChangeSession;
import com.cruiseportal.dining.session.DiningSessionService.Conflict;
import com.cruiseportal.dining.session.DiningSessionService.CreateSession;
import com.cruiseportal.dining.session.DiningSessionService.DeleteSession;
import com.cruiseportal.dining.session.DiningSessionService.SessionInput;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping(value = "/api/v1/staff/dining", produces = MediaType.APPLICATION_JSON_VALUE)
class DiningSessionController {
    record CreateDiningSessionRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID voyageId,
            @JsonDeserialize(using = DiningJson.StrictString.class) String sessionDate,
            @JsonDeserialize(using = DiningJson.StrictString.class) String mealPeriod,
            @JsonDeserialize(using = DiningJson.StrictString.class) String localStart,
            @JsonDeserialize(using = DiningJson.StrictString.class) String localEnd,
            @JsonDeserialize(using = DiningJson.StrictInt.class) Integer seats,
            @JsonDeserialize(using = DiningJson.StrictString.class) String admissionType,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> bookingOpensLocal,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> bookingClosesLocal) {}

    record ChangeDiningSessionRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictLong.class) Long expectedRevision,
            @JsonDeserialize(using = DiningJson.StrictString.class) String sessionDate,
            @JsonDeserialize(using = DiningJson.StrictString.class) String mealPeriod,
            @JsonDeserialize(using = DiningJson.StrictString.class) String localStart,
            @JsonDeserialize(using = DiningJson.StrictString.class) String localEnd,
            @JsonDeserialize(using = DiningJson.StrictInt.class) Integer seats,
            @JsonDeserialize(using = DiningJson.StrictString.class) String admissionType,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> bookingOpensLocal,
            @JsonDeserialize(using = DiningJson.PresentString.class) Optional<String> bookingClosesLocal) {}

    record DeleteDiningSessionRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictLong.class) Long expectedRevision,
            @JsonDeserialize(using = DiningJson.StrictBoolean.class) Boolean confirmed) {}

    record BatchItemRequest(String sessionDate, String mealPeriod, String localStart, String localEnd,
            Integer seats, String admissionType, Optional<String> bookingOpensLocal,
            Optional<String> bookingClosesLocal, boolean nonObject, Set<String> invalidTypeFields) {}

    record PreviewDiningSessionBatchRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID voyageId,
            @JsonDeserialize(using = BatchItemsDeserializer.class) List<BatchItemRequest> items) {}

    record CreateDiningSessionBatchRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID voyageId,
            @JsonDeserialize(using = BatchItemsDeserializer.class) List<BatchItemRequest> items) {}

    record VoyageItemResponse(UUID id, String name, LocalDate startDate, LocalDate endDate, String status,
            String shipTimezone) {}

    record DiningVoyageListResponse(List<VoyageItemResponse> items) {}

    record DiningSessionResponse(UUID id, UUID restaurantId, UUID voyageId, String sessionDate, String mealPeriod,
            String localStart, String localEnd, String timezone, String startsAt, String endsAt, int seats,
            String admissionType, String bookingOpensLocal, String bookingClosesLocal,
            String effectiveBookingOpensLocal, String effectiveBookingClosesLocal, boolean editable, long revision,
            int activePlaces, boolean hadReservations) {}

    record DiningSessionListResponse(List<DiningSessionResponse> items) {}

    record BatchConflictResponse(String mealPeriod, String localStart, String localEnd) {}

    record BatchItemResponse(int index, String outcome, String reason, BatchConflictResponse conflict,
            DiningSessionResponse session) {}

    record DiningSessionBatchResponse(List<BatchItemResponse> items) {}

    private final DiningSessionService service;

    DiningSessionController(DiningSessionService service) {
        this.service = service;
    }

    @GetMapping("/voyages")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    DiningVoyageListResponse voyages() {
        return new DiningVoyageListResponse(service.listVoyages().stream().map(DiningSessionController::voyage).toList());
    }

    @GetMapping("/restaurants/{restaurantId}/sessions")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    DiningSessionListResponse sessions(@PathVariable UUID restaurantId,
            @RequestParam(required = false) String voyageId) {
        return new DiningSessionListResponse(service.listSessions(restaurantId, voyageId).stream()
                .map(DiningSessionController::session).toList());
    }

    @PostMapping("/restaurants/{restaurantId}/sessions")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ResponseEntity<DiningSessionResponse> createSession(@PathVariable UUID restaurantId,
            @RequestBody CreateDiningSessionRequest request, HttpServletRequest http) {
        var result = service.createSession(new CreateSession(
                restaurantId, request.mutationId(), request.voyageId(),
                SessionInput.of(request.sessionDate(), request.mealPeriod(), request.localStart(), request.localEnd(),
                        request.seats(), request.admissionType(), request.bookingOpensLocal(),
                        request.bookingClosesLocal()),
                requestId(http)));
        return ResponseEntity.status(result.status()).body(session(result.session()));
    }

    @PostMapping("/restaurants/{restaurantId}/sessions/batch-preview")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    DiningSessionBatchResponse previewBatch(@PathVariable UUID restaurantId,
            @RequestBody PreviewDiningSessionBatchRequest request) {
        var items = request.items() == null ? null
                : request.items().stream().map(DiningSessionController::toSessionInput).toList();
        return new DiningSessionBatchResponse(service.previewBatch(new BatchPreview(
                restaurantId, request.voyageId(), items)).stream()
                .map(DiningSessionController::batchItem).toList());
    }

    @PostMapping("/restaurants/{restaurantId}/sessions/batch")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    DiningSessionBatchResponse createBatch(@PathVariable UUID restaurantId,
            @RequestBody CreateDiningSessionBatchRequest request, HttpServletRequest http) {
        var items = request.items() == null ? null
                : request.items().stream().map(DiningSessionController::toSessionInput).toList();
        return new DiningSessionBatchResponse(service.createBatch(new BatchCreate(
                restaurantId, request.mutationId(), request.voyageId(), items, requestId(http))).stream()
                .map(DiningSessionController::batchItem).toList());
    }

    @PutMapping("/sessions/{sessionId}")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    DiningSessionResponse changeSession(@PathVariable UUID sessionId,
            @RequestBody ChangeDiningSessionRequest request, HttpServletRequest http) {
        var result = service.changeSession(new ChangeSession(
                sessionId, request.mutationId(), request.expectedRevision(),
                SessionInput.of(request.sessionDate(), request.mealPeriod(), request.localStart(), request.localEnd(),
                        request.seats(), request.admissionType(), request.bookingOpensLocal(),
                        request.bookingClosesLocal()),
                requestId(http)));
        return session(result);
    }

    @PostMapping("/sessions/{sessionId}/delete")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ResponseEntity<Void> deleteSession(@PathVariable UUID sessionId,
            @RequestBody DeleteDiningSessionRequest request, HttpServletRequest http) {
        service.deleteSession(new DeleteSession(
                sessionId, request.mutationId(), request.expectedRevision(), request.confirmed(), requestId(http)));
        return ResponseEntity.noContent().build();
    }

    private static SessionInput toSessionInput(BatchItemRequest item) {
        if (item == null || item.nonObject()) {
            return SessionInput.nonObjectInput();
        }
        return new SessionInput(item.sessionDate(), item.mealPeriod(), item.localStart(), item.localEnd(),
                item.seats(), item.admissionType(), item.bookingOpensLocal(), item.bookingClosesLocal(),
                false, item.invalidTypeFields());
    }

    private static VoyageItemResponse voyage(Schedule source) {
        return new VoyageItemResponse(source.id(), source.name(), source.startDate(), source.endDate(),
                source.status(), source.shipTimezone());
    }

    private static DiningSessionResponse session(View source) {
        return new DiningSessionResponse(
                source.id(), source.restaurantId(), source.voyageId(), source.sessionDate(), source.mealPeriod(),
                source.localStart(), source.localEnd(), source.timezone(), source.startsAt(), source.endsAt(),
                source.seats(), source.admissionType(), source.bookingOpensLocal(), source.bookingClosesLocal(),
                source.effectiveBookingOpensLocal(), source.effectiveBookingClosesLocal(), source.editable(),
                source.revision(), source.activePlaces(), source.hadReservations());
    }

    private static BatchItemResponse batchItem(BatchItemResult source) {
        return new BatchItemResponse(
                source.index(), source.outcome(), source.reason(),
                conflict(source.conflict()),
                source.session() == null ? null : session(source.session()));
    }

    private static BatchConflictResponse conflict(Conflict source) {
        return source == null ? null : new BatchConflictResponse(source.mealPeriod(), source.localStart(), source.localEnd());
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }

    /**
     * Parses a JSON array of batch session items while preserving per-item object/type errors so
     * DiningSessionService can report exact indexed field paths (items[i] and items[i].<field>) in fixed order
     * after authorization.
     */
    static final class BatchItemsDeserializer extends ValueDeserializer<List<BatchItemRequest>> {
        @Override
        @SuppressWarnings("unchecked")
        public List<BatchItemRequest> deserialize(JsonParser parser, DeserializationContext context) {
            if (parser.currentToken() != JsonToken.START_ARRAY) {
                return (List<BatchItemRequest>) context.handleUnexpectedToken(List.class, parser);
            }
            var items = new ArrayList<BatchItemRequest>();
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                items.add(readItem(parser));
            }
            return List.copyOf(items);
        }

        @Override
        @SuppressWarnings("unchecked")
        public List<BatchItemRequest> getNullValue(DeserializationContext context) {
            return (List<BatchItemRequest>) context.handleUnexpectedToken(List.class, context.getParser());
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return null;
        }

        private static BatchItemRequest readItem(JsonParser parser) {
            if (parser.currentToken() != JsonToken.START_OBJECT) {
                parser.skipChildren();
                return new BatchItemRequest(null, null, null, null, null, null, null, null, true, Set.of());
            }
            String sessionDate = null;
            String mealPeriod = null;
            String localStart = null;
            String localEnd = null;
            Integer seats = null;
            String admissionType = null;
            Optional<String> bookingOpensLocal = null;
            Optional<String> bookingClosesLocal = null;
            var invalidTypes = new HashSet<String>();
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String name = parser.currentName();
                JsonToken token = parser.nextToken();
                switch (name) {
                    case "sessionDate" -> {
                        if (token == JsonToken.VALUE_STRING) {
                            sessionDate = parser.getString();
                        } else {
                            invalidTypes.add(name);
                            parser.skipChildren();
                        }
                    }
                    case "mealPeriod" -> {
                        if (token == JsonToken.VALUE_STRING) {
                            mealPeriod = parser.getString();
                        } else {
                            invalidTypes.add(name);
                            parser.skipChildren();
                        }
                    }
                    case "localStart" -> {
                        if (token == JsonToken.VALUE_STRING) {
                            localStart = parser.getString();
                        } else {
                            invalidTypes.add(name);
                            parser.skipChildren();
                        }
                    }
                    case "localEnd" -> {
                        if (token == JsonToken.VALUE_STRING) {
                            localEnd = parser.getString();
                        } else {
                            invalidTypes.add(name);
                            parser.skipChildren();
                        }
                    }
                    case "seats" -> {
                        if (token == JsonToken.VALUE_NUMBER_INT) {
                            long value = parser.getLongValue();
                            if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) {
                                seats = (int) value;
                            } else {
                                invalidTypes.add(name);
                            }
                        } else {
                            invalidTypes.add(name);
                            parser.skipChildren();
                        }
                    }
                    case "admissionType" -> {
                        if (token == JsonToken.VALUE_STRING) {
                            admissionType = parser.getString();
                        } else {
                            invalidTypes.add(name);
                            parser.skipChildren();
                        }
                    }
                    case "bookingOpensLocal" -> {
                        if (token == JsonToken.VALUE_NULL) {
                            bookingOpensLocal = Optional.empty();
                        } else if (token == JsonToken.VALUE_STRING) {
                            bookingOpensLocal = Optional.of(parser.getString());
                        } else {
                            invalidTypes.add(name);
                            parser.skipChildren();
                        }
                    }
                    case "bookingClosesLocal" -> {
                        if (token == JsonToken.VALUE_NULL) {
                            bookingClosesLocal = Optional.empty();
                        } else if (token == JsonToken.VALUE_STRING) {
                            bookingClosesLocal = Optional.of(parser.getString());
                        } else {
                            invalidTypes.add(name);
                            parser.skipChildren();
                        }
                    }
                    default -> parser.skipChildren();
                }
            }
            return new BatchItemRequest(sessionDate, mealPeriod, localStart, localEnd, seats, admissionType,
                    bookingOpensLocal, bookingClosesLocal, false, Set.copyOf(invalidTypes));
        }
    }
}
