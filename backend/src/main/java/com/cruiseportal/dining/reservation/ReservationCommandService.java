package com.cruiseportal.dining.reservation;

import static com.cruiseportal.dining.reservation.ReservationQueryService.missing;

import com.cruiseportal.dining.DiningLocks;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningRequest;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.DiningSession;
import com.cruiseportal.dining.DiningStore;
import com.cruiseportal.dining.reservation.ReservationRepository.Header;
import com.cruiseportal.dining.reservation.ReservationQueryService.Conflict;
import com.cruiseportal.dining.reservation.ReservationQueryService.Limit;
import com.cruiseportal.dining.reservation.ReservationQueryService.Reservation;
import com.cruiseportal.dining.reservation.ReservationQueryService.Target;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerAccess.Eligibility;
import com.cruiseportal.passenger.api.PassengerRouteHandler.Response;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Passenger reservation writes: create, transfer, add, remove and cancel.
 * Each write joins the request transaction and rolls back to its own savepoint when it is rejected.
 */
@Service
public class ReservationCommandService {
    private record ChangeResult(Reservation reservation) {}
    private enum Change { ADD, REMOVE, CANCEL }
    private static final String CREATE = "CREATE_RESERVATION";
    private static final String TRANSFER = "TRANSFER_RESERVATION";

    private final ReservationRepository repository;
    private final ReservationQueryService queries;
    private final DiningStore store;
    private final DiningLocks locks;
    private final DiningSavepoint savepoint;
    private final PassengerAccess passengers;
    private final ObjectMapper mapper;

    ReservationCommandService(ReservationRepository repository, ReservationQueryService queries, DiningStore store, DiningLocks locks,
            DiningSavepoint savepoint, PassengerAccess passengers, ObjectMapper mapper) {
        this.repository = repository;
        this.queries = queries;
        this.store = store;
        this.locks = locks;
        this.savepoint = savepoint;
        this.passengers = passengers;
        this.mapper = mapper;
    }

    public Response create(String json) {
        return write(() -> createReservation(json));
    }

    public Response transfer(UUID id, String json) {
        return write(() -> transferReservation(id, json));
    }

    public Response add(UUID id, String json) {
        return write(() -> change(id, null, json, Change.ADD));
    }

    public Response remove(UUID id, UUID passenger, String json) {
        return write(() -> change(id, passenger, json, Change.REMOVE));
    }

    public Response cancel(UUID id, String json) {
        return write(() -> change(id, null, json, Change.CANCEL));
    }

    private Response write(Supplier<Response> command) {
        return savepoint.run(command);
    }

    private Response createReservation(String json) {
        var body = mapper.readTree(json);
        DiningProblem.require(body != null && body.isObject(), "attendeeIds");
        var request = new DiningRequest(body);
        UUID mutation = request.uuid("mutationId");
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        var actor = passengers.eligibility(List.of(actorId)).getFirst();
        byte[] digest = repository.createDigest(json);
        var replay = replay(actorId, mutation, CREATE, digest);
        if (replay != null) {
            return replay;
        }
        UUID sessionId = request.uuid("sessionId");
        var attendees = requestedAttendees(body);
        // All active-place writes must use this lock namespace and ascending order before the session lock.
        locks.lockPassengers(attendees);
        if (!actor.adult()) {
            throw new DiningProblem(403, "ADULT_REQUIRED", "An adult must create the reservation.");
        }
        if (!actor.eligible()) {
            throw new DiningProblem(409, "ATTENDEE_NOT_ELIGIBLE", "The attendee is no longer eligible.")
                    .details(Map.of("attendees", List.of(Map.of("passengerId", actorId, "reason", "NOT_ELIGIBLE"))));
        }
        validatePeople(actor, attendees);
        var session = store.lockSession(sessionId).filter(value -> value.voyageId().equals(actor.voyageId()))
                .orElseThrow(() -> missing("SESSION_NOT_FOUND"));
        Instant now = queries.now();
        var view = queries.sessionView(session, now, actorId);
        if (!List.of("OPEN", "FULL").contains(view.availability())) {
            var details = new LinkedHashMap<String, Object>();
            details.put("availability", view.availability());
            details.put("bookingOpensLocal", view.bookingOpensLocal());
            details.put("bookingClosesLocal", view.bookingClosesLocal());
            throw new DiningProblem(409, "BOOKING_NOT_OPEN", "Booking is not open for this session.").details(details);
        }
        validatePlaces(attendees, session, view);
        UUID reservation = repository.insertHeader(sessionId, actorId);
        insertAttendees(reservation, attendees, session, view);
        repository.saveHistory(reservation, actorId, "CREATE");
        return saveReceipt(actorId, mutation, CREATE, digest, 201, queries.read(reservation, actorId, now));
    }

    private Response transferReservation(UUID id, String json) {
        var body = mapper.readTree(json);
        DiningProblem.require(body != null && body.isObject(), "newManagerId");
        var request = new DiningRequest(body);
        UUID mutation = request.uuid("mutationId");
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        byte[] digest = repository.transferDigest(id, json);
        var replay = replay(actorId, mutation, TRANSFER, digest);
        if (replay != null) {
            return replay;
        }
        long expectedRevision = request.revision();
        UUID newManagerId = request.uuid("newManagerId");
        var header = lockChange(id, actorId, null);
        Instant now = queries.now();
        var current = queries.reservation(header, actorId, now);
        if (header.revision() != expectedRevision) {
            throw revisionConflict(queries.readable(header, actorId) ? current : null);
        }
        var actor = passengers.eligibility(List.of(actorId)).getFirst();
        if (!actorId.equals(header.manager()) || !actor.adult() || !actor.eligible()) {
            throw new DiningProblem(403, "NOT_MANAGER", "Only the eligible adult manager can transfer management.");
        }
        if (!"ACTIVE".equals(header.status())) {
            throw new DiningProblem(409, "RESERVATION_CANCELLED", "The reservation is cancelled.");
        }
        if (!now.isBefore(Instant.parse(current.session().startsAt()))) {
            throw new DiningProblem(409, "CHANGE_CLOSED", "The session started. Management cannot be transferred.");
        }
        boolean eligible = !actorId.equals(newManagerId) && current.attendees().stream()
                .anyMatch(attendee -> newManagerId.equals(attendee.passengerId()) && attendee.canManage());
        if (!eligible) {
            throw new DiningProblem(409, "MANAGER_NOT_ELIGIBLE", "Select an eligible adult attendee as the new manager.")
                    .details(Map.of("reservation", current));
        }
        repository.transferManager(id, newManagerId);
        repository.saveHistory(id, actorId, "TRANSFER");
        var updated = new Header(id, header.session(), header.creator(), newManagerId, header.status(), header.revision() + 1);
        // The authorized write returns its result even when the former manager no longer has read access.
        return saveReceipt(actorId, mutation, TRANSFER, digest, 200, queries.reservation(updated, actorId, now));
    }

    private Response change(UUID id, UUID target, String json, Change change) {
        var body = mapper.readTree(json);
        DiningProblem.require(body != null && body.isObject(), "mutationId");
        var request = new DiningRequest(body);
        UUID mutation = request.uuid("mutationId");
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        String operation = change.name() + "_RESERVATION_ATTENDEES";
        byte[] digest = repository.changeDigest(id, target, json);
        var replay = replay(actorId, mutation, operation, digest);
        if (replay != null) {
            return replay;
        }
        long expectedRevision = request.revision();
        var added = change == Change.ADD ? requestedAttendees(body) : null;
        var header = lockChange(id, actorId, added);
        Instant now = queries.now();
        var current = queries.reservation(header, actorId, now);
        if (header.revision() != expectedRevision) {
            throw revisionConflict(queries.readable(header, actorId) ? current : null);
        }
        if (!queries.readable(header, actorId)) {
            throw missing("RESERVATION_NOT_FOUND");
        }
        var actor = passengers.eligibility(List.of(actorId)).getFirst();
        if (!actor.adult()) {
            throw new DiningProblem(403, "ADULT_REQUIRED", "An adult must change the reservation.");
        }
        boolean leave = change == Change.REMOVE && actorId.equals(target);
        if (!actor.eligible() || (!leave && !actorId.equals(header.manager()))) {
            throw new DiningProblem(403, "NOT_MANAGER", "Only the eligible manager can change other passengers' places.");
        }
        if (!"ACTIVE".equals(header.status())) {
            throw new DiningProblem(409, "RESERVATION_CANCELLED", "The reservation is cancelled.");
        }
        if (!now.isBefore(Instant.parse(current.session().startsAt()))) {
            throw new DiningProblem(409, "CHANGE_CLOSED", "The session started. The reservation cannot change.");
        }
        if (change == Change.ADD) {
            if (current.addUntilLocal() == null || !now.isBefore(LocalDateTime.parse(current.addUntilLocal())
                    .atZone(ZoneId.of(current.session().timezone())).toInstant())) {
                throw new DiningProblem(409, "ADD_CLOSED", "Booking closed. Attendees cannot be added.");
            }
            validatePeople(actor, added);
            var session = store.session(header.session());
            validatePlaces(added, session, current.session());
            insertAttendees(id, added, session, current.session());
            recordChange(id, actorId, "ADD");
        } else if (change == Change.CANCEL) {
            cancelPlaces(id, actorId, "CANCEL");
        } else {
            DiningProblem.require(current.attendees().stream().anyMatch(person -> person.passengerId().equals(target)), "passengerId");
            var preview = leave ? current.leavePreview() : null;
            repository.removeAttendee(id, target);
            recordChange(id, actorId, leave ? "LEAVE" : "REMOVE");
            if (leave && actorId.equals(header.manager()) && preview.successor() != null) {
                repository.setManager(id, preview.successor().passengerId());
                recordChange(id, actorId, "SUCCESSION");
            } else if ((leave && preview.cancels()) || repository.attendeeIds(id).isEmpty()) {
                cancelPlaces(id, actorId, "AUTO_CANCEL");
            }
        }
        var updated = repository.header(id, false).orElseThrow(() -> missing("RESERVATION_NOT_FOUND"));
        var result = queries.readable(updated, actorId) ? queries.reservation(updated, actorId, now) : null;
        return saveReceipt(actorId, mutation, operation, digest, 200, new ChangeResult(result));
    }

    private List<UUID> requestedAttendees(JsonNode body) {
        var ids = body.path("attendeeIds");
        DiningProblem.require(ids.isArray() && ids.size() >= 1 && ids.size() <= 20, "attendeeIds");
        var attendees = new ArrayList<UUID>();
        for (var id : ids) {
            DiningProblem.require(id.isString(), "attendeeIds");
            UUID attendee = DiningRequest.uuid(id.asString(), "attendeeIds");
            DiningProblem.require(!attendees.contains(attendee), "attendeeIds");
            attendees.add(attendee);
        }
        return attendees;
    }

    private void validatePeople(Eligibility actor, List<UUID> attendees) {
        var people = queries.people(attendees);
        var ineligible = new ArrayList<Map<String, Object>>();
        for (UUID attendee : attendees) {
            var person = people.get(attendee);
            if (person == null || !actor.bookingGroupId().equals(person.bookingGroupId())) {
                ineligible.add(Map.of("passengerId", attendee, "reason", "NOT_IN_GROUP"));
            } else if (!person.eligible()) {
                ineligible.add(Map.of("passengerId", attendee, "reason", "NOT_ELIGIBLE"));
            }
        }
        if (!ineligible.isEmpty()) {
            throw new DiningProblem(409, "ATTENDEE_NOT_ELIGIBLE", "Some attendees are not eligible.")
                    .details(Map.of("attendees", ineligible));
        }
    }

    private void validatePlaces(List<UUID> attendees, DiningSession session, DiningSession.PassengerView view) {
        var conflicts = queries.limits(attendees, Target.of(session, view.priceType()));
        if (!conflicts.isEmpty()) {
            throw diningLimit(conflicts);
        }
        if (view.seatsLeft() < attendees.size()) {
            throw new DiningProblem(409, "NOT_ENOUGH_SEATS", "There are not enough seats.")
                    .details(Map.of("seatsLeft", view.seatsLeft()));
        }
    }

    private void insertAttendees(UUID reservation, List<UUID> attendees, DiningSession session, DiningSession.PassengerView view) {
        for (UUID attendee : attendees) {
            if (!repository.insertAttendee(reservation, session.id(), attendee)) {
                throw diningLimit(List.of(new Limit(attendee, "ALREADY_IN_SESSION", new Conflict(view.restaurantName(),
                        view.mealPeriod(), view.localStart(), view.sessionDate()))));
            }
        }
    }

    private Header lockChange(UUID id, UUID actor, List<UUID> added) {
        var before = repository.visibleHeader(id, actor).orElseThrow(() -> missing("RESERVATION_NOT_FOUND"));
        var affected = added == null ? repository.attendeeIds(id) : added;
        locks.lockPassengers(affected);
        store.lockSession(before.session()).orElseThrow(() -> missing("SESSION_NOT_FOUND"));
        var locked = repository.header(id, true).orElseThrow(() -> missing("RESERVATION_NOT_FOUND"));
        // Do not acquire extra passenger locks after the session lock if another write added people meanwhile.
        if (added == null && !affected.containsAll(repository.attendeeIds(id))) {
            throw revisionConflict(queries.readable(locked, actor) ? queries.reservation(locked, actor, queries.now()) : null);
        }
        return locked;
    }

    private void recordChange(UUID id, UUID actor, String action) {
        repository.incrementRevision(id);
        repository.saveHistory(id, actor, action);
    }

    private void cancelPlaces(UUID id, UUID actor, String action) {
        repository.cancel(id);
        recordChange(id, actor, action);
    }

    private Response replay(UUID actor, UUID mutation, String operation, byte[] digest) {
        // Use the same lock for every operation, including managers who do not attend.
        repository.lockReceipt(actor, mutation);
        var receipt = repository.receipt(actor, mutation).orElse(null);
        if (receipt == null) {
            return null;
        }
        if (!operation.equals(receipt.operation()) || !MessageDigest.isEqual(digest, receipt.digest())) {
            throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different request.");
        }
        return new Response(receipt.status(), mapper.readTree(receipt.body()));
    }

    private Response saveReceipt(UUID actor, UUID mutation, String operation, byte[] digest, int status, Object result) {
        String saved = repository.saveReceipt(actor, mutation, operation, digest, status, mapper.writeValueAsString(result));
        return new Response(status, mapper.readTree(saved));
    }

    private static DiningProblem revisionConflict(Reservation current) {
        var details = new LinkedHashMap<String, Object>();
        details.put("reservation", current);
        return new DiningProblem(409, "REVISION_CONFLICT", "The reservation changed. Review the current reservation.").details(details);
    }

    private static DiningProblem diningLimit(List<Limit> limits) {
        return new DiningProblem(409, "DINING_LIMIT", "Some attendees already hold conflicting dining places.")
                .details(Map.of("attendees", limits));
    }
}
