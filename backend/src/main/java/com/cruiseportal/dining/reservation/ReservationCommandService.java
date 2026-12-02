package com.cruiseportal.dining.reservation;

import static com.cruiseportal.dining.reservation.ReservationQueryService.missing;

import com.cruiseportal.dining.DiningLocks;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.reservation.ReservationQueryService.Conflict;
import com.cruiseportal.dining.reservation.ReservationQueryService.Limit;
import com.cruiseportal.dining.reservation.ReservationQueryService.Reservation;
import com.cruiseportal.dining.reservation.ReservationQueryService.Target;
import com.cruiseportal.dining.reservation.ReservationRepository.Header;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerAccess.Eligibility;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Passenger reservation writes: create, transfer, add, remove and cancel.
 * Each write joins the request transaction and rolls back to its own savepoint when it is rejected.
 */
@Service
class ReservationCommandService {
    record CreateReservation(UUID mutationId, UUID sessionId, List<UUID> attendeeIds) {}
    record TransferReservation(UUID reservationId, UUID mutationId, long expectedRevision, UUID newManagerId) {}
    record AddAttendees(UUID reservationId, UUID mutationId, long expectedRevision, List<UUID> attendeeIds) {}
    record RemoveAttendee(UUID reservationId, UUID passengerId, UUID mutationId, long expectedRevision) {}
    record CancelReservation(UUID reservationId, UUID mutationId, long expectedRevision) {}
    record ReservationChange(Reservation reservation) {}

    private enum Change { ADD, REMOVE, CANCEL }
    private static final String CREATE = "CREATE_RESERVATION";
    private static final String TRANSFER = "TRANSFER_RESERVATION";

    private final ReservationRepository repository;
    private final ReservationQueryService queries;
    private final DiningSessionRepository sessions;
    private final DiningLocks locks;
    private final DiningSavepoint savepoint;
    private final PassengerAccess passengers;
    private final ObjectMapper mapper;

    ReservationCommandService(ReservationRepository repository, ReservationQueryService queries,
            DiningSessionRepository sessions, DiningLocks locks, DiningSavepoint savepoint,
            PassengerAccess passengers, ObjectMapper mapper) {
        this.repository = repository;
        this.queries = queries;
        this.sessions = sessions;
        this.locks = locks;
        this.savepoint = savepoint;
        this.passengers = passengers;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    Reservation create(CreateReservation command) {
        return write(() -> createReservation(command));
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    Reservation transfer(TransferReservation command) {
        return write(() -> transferReservation(command));
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    ReservationChange add(AddAttendees command) {
        return write(() -> change(command.reservationId(), null, command.mutationId(), command.expectedRevision(),
                command.attendeeIds(), Change.ADD));
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    ReservationChange remove(RemoveAttendee command) {
        return write(() -> change(command.reservationId(), command.passengerId(), command.mutationId(),
                command.expectedRevision(), null, Change.REMOVE));
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    ReservationChange cancel(CancelReservation command) {
        return write(() -> change(command.reservationId(), null, command.mutationId(), command.expectedRevision(),
                null, Change.CANCEL));
    }

    private <T> T write(Supplier<T> command) {
        return savepoint.run(command);
    }

    private Reservation createReservation(CreateReservation command) {
        DiningProblem.require(command != null && command.mutationId() != null, "mutationId");
        DiningProblem.require(command.sessionId() != null, "sessionId");
        DiningProblem.require(command.attendeeIds() != null, "attendeeIds");
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        var actor = passengers.eligibility(List.of(actorId)).getFirst();
        byte[] digest = repository.createDigest(command.mutationId(), command.sessionId(), command.attendeeIds());
        var replay = replay(actorId, command.mutationId(), CREATE, digest, Reservation.class);
        if (replay != null) {
            return replay;
        }
        var attendees = validateAttendees(command.attendeeIds());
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
        var session = sessions.lockSession(command.sessionId()).filter(value -> value.voyageId().equals(actor.voyageId()))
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
        UUID reservation = repository.insertHeader(command.sessionId(), actorId);
        insertAttendees(reservation, attendees, session, view);
        repository.saveHistory(reservation, actorId, "CREATE");
        return saveReceipt(actorId, command.mutationId(), CREATE, digest, 201,
                queries.read(reservation, actorId, now), Reservation.class);
    }

    private Reservation transferReservation(TransferReservation command) {
        DiningProblem.require(command != null && command.mutationId() != null, "mutationId");
        DiningProblem.require(command.expectedRevision() >= 0, "expectedRevision");
        DiningProblem.require(command.newManagerId() != null, "newManagerId");
        UUID id = command.reservationId();
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        byte[] digest = repository.transferDigest(id, command.mutationId(), command.expectedRevision(), command.newManagerId());
        var replay = replay(actorId, command.mutationId(), TRANSFER, digest, Reservation.class);
        if (replay != null) {
            return replay;
        }
        var header = lockChange(id, actorId, null);
        Instant now = queries.now();
        var current = queries.reservation(header, actorId, now);
        if (header.revision() != command.expectedRevision()) {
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
        UUID newManagerId = command.newManagerId();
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
        return saveReceipt(actorId, command.mutationId(), TRANSFER, digest, 200,
                queries.reservation(updated, actorId, now), Reservation.class);
    }

    private ReservationChange change(UUID id, UUID target, UUID mutationId, long expectedRevision,
            List<UUID> requestedAttendees, Change change) {
        DiningProblem.require(mutationId != null, "mutationId");
        DiningProblem.require(expectedRevision >= 0, "expectedRevision");
        if (change == Change.ADD) {
            DiningProblem.require(requestedAttendees != null, "attendeeIds");
        }
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        String operation = change.name() + "_RESERVATION_ATTENDEES";
        byte[] digest = switch (change) {
            case ADD -> repository.addDigest(id, mutationId, expectedRevision, requestedAttendees);
            case REMOVE -> repository.removeDigest(id, target, mutationId, expectedRevision);
            case CANCEL -> repository.cancelDigest(id, mutationId, expectedRevision);
        };
        var replay = replay(actorId, mutationId, operation, digest, ReservationChange.class);
        if (replay != null) {
            return replay;
        }
        var added = change == Change.ADD ? validateAttendees(requestedAttendees) : null;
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
            var session = sessions.session(header.session());
            validatePlaces(added, session, current.session());
            insertAttendees(id, added, session, current.session());
            recordChange(id, actorId, "ADD");
        } else if (change == Change.CANCEL) {
            if (repository.hasAnyEntry(id, header.session())) {
                throw entryAlreadyRecorded();
            }
            cancelPlaces(id, actorId, "CANCEL");
        } else {
            DiningProblem.require(current.attendees().stream().anyMatch(person -> person.passengerId().equals(target)), "passengerId");
            if (repository.hasEntry(header.session(), target)) {
                throw entryAlreadyRecorded();
            }
            var preview = leave ? current.leavePreview() : null;
            if (leave && preview != null && preview.cancels() && repository.hasAnyEntry(id, header.session())) {
                throw entryAlreadyRecorded();
            }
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
        return saveReceipt(actorId, mutationId, operation, digest, 200, new ReservationChange(result), ReservationChange.class);
    }

    private static List<UUID> validateAttendees(List<UUID> ids) {
        DiningProblem.require(ids != null && !ids.isEmpty() && ids.size() <= 20, "attendeeIds");
        var seen = new HashSet<UUID>(ids.size());
        var attendees = new ArrayList<UUID>(ids.size());
        for (UUID attendee : ids) {
            DiningProblem.require(attendee != null && seen.add(attendee), "attendeeIds");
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
        sessions.lockSession(before.session()).orElseThrow(() -> missing("SESSION_NOT_FOUND"));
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

    private <T> T replay(UUID actor, UUID mutation, String operation, byte[] digest, Class<T> type) {
        // Use the same lock for every operation, including managers who do not attend.
        repository.lockReceipt(actor, mutation);
        var receipt = repository.receipt(actor, mutation).orElse(null);
        if (receipt == null) {
            return null;
        }
        if (!operation.equals(receipt.operation()) || !MessageDigest.isEqual(digest, receipt.digest())) {
            throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different request.");
        }
        return mapper.readValue(receipt.body(), type);
    }

    private <T> T saveReceipt(UUID actor, UUID mutation, String operation, byte[] digest, int status, T result, Class<T> type) {
        String saved = repository.saveReceipt(actor, mutation, operation, digest, status, receiptJson(result));
        return mapper.readValue(saved, type);
    }

    private String receiptJson(Object result) {
        var tree = mapper.valueToTree(result);
        stripNullLeavePreview(tree);
        return mapper.writeValueAsString(tree);
    }

    private static void stripNullLeavePreview(tools.jackson.databind.JsonNode node) {
        if (node instanceof ObjectNode object) {
            if (object.has("leavePreview") && object.get("leavePreview").isNull()) {
                object.remove("leavePreview");
            }
            if (object.has("reservation")) {
                stripNullLeavePreview(object.get("reservation"));
            }
        }
    }

    private static DiningProblem revisionConflict(Reservation current) {
        var details = new LinkedHashMap<String, Object>();
        details.put("reservation", current);
        return new DiningProblem(409, "REVISION_CONFLICT", "The reservation changed. Review the current reservation.").details(details);
    }

    private static DiningProblem entryAlreadyRecorded() {
        return new DiningProblem(409, "ENTRY_ALREADY_RECORDED",
                "Cannot cancel or remove a guest who has already checked in.");
    }

    private static DiningProblem diningLimit(List<Limit> limits) {
        return new DiningProblem(409, "DINING_LIMIT", "Some attendees already hold conflicting dining places.")
                .details(Map.of("attendees", limits));
    }
}
