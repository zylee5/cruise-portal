package com.cruiseportal.dining;

import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerAccess.Eligibility;
import com.cruiseportal.passenger.api.PassengerRouteHandler.Response;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class DiningReservations {
    record Person(UUID passengerId, String givenName, String surname) {
        static Person from(Eligibility person) {
            return new Person(person.passengerId(), person.givenName(), person.surname());
        }
    }
    record Attendee(UUID passengerId, String givenName, String surname, boolean minor, boolean canManage, String status, String releasedAt) {}
    record Viewer(UUID passengerId, boolean manager, boolean attendee) {}
    record LeavePreview(Person successor, boolean cancels, List<Person> losing) {}
    record Reservation(UUID id, String status, long revision, DiningSession.PassengerView session,
            Person createdBy, Person manager, List<Attendee> attendees, Viewer viewer,
            String addUntilLocal, String changeUntilLocal,
            @JsonInclude(JsonInclude.Include.NON_NULL) LeavePreview leavePreview) {}
    private record ChangeResult(Reservation reservation) {}
    private enum Change { ADD, REMOVE, CANCEL }
    record Mine(UUID reservationId, boolean manager, boolean attending, List<String> attendeeNames, String managerGivenName) {}
    record Conflict(String restaurantName, String mealPeriod, String localStart, String sessionDate) {}
    record OwnConflict(String reason, String restaurantName, String mealPeriod, String localStart, String sessionDate) {}
    record Limit(UUID passengerId, String reason, Conflict conflict) {}
    private record Place(DiningSession session, String restaurantName, String priceType) {}
    private record Header(UUID id, UUID session, UUID creator, UUID manager, String status, long revision) {}
    private record Receipt(String operation, byte[] digest, int status, String body) {}
    private static final String CREATE = "CREATE_RESERVATION";
    private static final String TRANSFER = "TRANSFER_RESERVATION";

    private final JdbcTemplate jdbc;
    private final DiningStore store;
    private final PassengerAccess passengers;
    private final ObjectMapper mapper;

    DiningReservations(JdbcTemplate jdbc, DiningStore store, PassengerAccess passengers, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.store = store;
        this.passengers = passengers;
        this.mapper = mapper;
    }

    Response create(String json) {
        var body = mapper.readTree(json);
        DiningProblem.require(body != null && body.isObject(), "attendeeIds");
        var request = new DiningRequest(body);
        UUID mutation = request.uuid("mutationId");
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        var actor = passengers.eligibility(List.of(actorId)).getFirst();
        byte[] digest = jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))", byte[].class, json);
        var replay = replay(actorId, mutation, CREATE, digest);
        if (replay != null) {
            return replay;
        }
        UUID sessionId = request.uuid("sessionId");
        var attendees = requestedAttendees(body);
        // All active-place writes must use this lock namespace and ascending order before the session lock.
        lockPassengers(attendees);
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
        Instant now = now();
        var view = sessionView(session, now, actorId);
        if (!List.of("OPEN", "FULL").contains(view.availability())) {
            var details = new LinkedHashMap<String, Object>();
            details.put("availability", view.availability());
            details.put("bookingOpensLocal", view.bookingOpensLocal());
            details.put("bookingClosesLocal", view.bookingClosesLocal());
            throw new DiningProblem(409, "BOOKING_NOT_OPEN", "Booking is not open for this session.").details(details);
        }
        validatePlaces(attendees, session, view);
        UUID reservation = jdbc.queryForObject("""
                INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id
                """, UUID.class, sessionId, actorId, actorId);
        insertAttendees(reservation, attendees, session, view);
        saveHistory(reservation, actorId, "CREATE");
        return saveReceipt(actorId, mutation, CREATE, digest, 201, read(reservation, actorId, now));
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
        var people = people(attendees);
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
        var conflicts = attendees.stream().map(attendee -> limit(attendee, session)).filter(java.util.Objects::nonNull).toList();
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
            try {
                jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                        reservation, session.id(), attendee);
            } catch (DataIntegrityViolationException failure) {
                if (failure.getMostSpecificCause() instanceof SQLException sql && "23505".equals(sql.getSQLState())
                        && sql.getMessage().contains("dining_attendee_active_session_passenger")) {
                    throw diningLimit(List.of(new Limit(attendee, "ALREADY_IN_SESSION", new Conflict(view.restaurantName(),
                            view.mealPeriod(), view.localStart(), view.sessionDate()))));
                }
                throw failure;
            }
        }
    }

    Response transfer(UUID id, String json) {
        var body = mapper.readTree(json);
        DiningProblem.require(body != null && body.isObject(), "newManagerId");
        var request = new DiningRequest(body);
        UUID mutation = request.uuid("mutationId");
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        // The path is part of the input. A mutation ID cannot transfer two different reservations.
        byte[] digest = jdbc.queryForObject("""
                SELECT sha256(convert_to(jsonb_build_object('reservationId',?::uuid,'body',?::jsonb)::text,'UTF8'))
                """, byte[].class, id, json);
        var replay = replay(actorId, mutation, TRANSFER, digest);
        if (replay != null) {
            return replay;
        }
        long expectedRevision = request.revision();
        UUID newManagerId = request.uuid("newManagerId");
        var header = lockChange(id, actorId, null);
        Instant now = now();
        var current = reservation(header, actorId, now);
        if (header.revision() != expectedRevision) {
            var details = new LinkedHashMap<String, Object>();
            details.put("reservation", readable(header, actorId) ? current : null);
            throw new DiningProblem(409, "REVISION_CONFLICT", "The reservation changed. Review the current reservation.")
                    .details(details);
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
        jdbc.update("UPDATE dining_reservation SET manager_id=?,revision=revision+1,updated_at=clock_timestamp() WHERE id=?",
                newManagerId, id);
        saveHistory(id, actorId, "TRANSFER");
        var updated = new Header(id, header.session(), header.creator(), newManagerId, header.status(), header.revision() + 1);
        // The authorized write returns its result even when the former manager no longer has read access.
        return saveReceipt(actorId, mutation, TRANSFER, digest, 200, reservation(updated, actorId, now));
    }

    Response add(UUID id, String json) {
        return change(id, null, json, Change.ADD);
    }

    Response remove(UUID id, UUID passenger, String json) {
        return change(id, passenger, json, Change.REMOVE);
    }

    Response cancel(UUID id, String json) {
        return change(id, null, json, Change.CANCEL);
    }

    private Response change(UUID id, UUID target, String json, Change change) {
        var body = mapper.readTree(json);
        DiningProblem.require(body != null && body.isObject(), "mutationId");
        var request = new DiningRequest(body);
        UUID mutation = request.uuid("mutationId");
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        String operation = change.name() + "_RESERVATION_ATTENDEES";
        byte[] digest = jdbc.queryForObject("""
                SELECT sha256(convert_to(jsonb_build_object('reservationId',?::uuid,'passengerId',?::uuid,'body',?::jsonb)::text,'UTF8'))
                """, byte[].class, id, target, json);
        var replay = replay(actorId, mutation, operation, digest);
        if (replay != null) {
            return replay;
        }
        long expectedRevision = request.revision();
        var added = change == Change.ADD ? requestedAttendees(body) : null;
        var header = lockChange(id, actorId, added);
        Instant now = now();
        var current = reservation(header, actorId, now);
        if (header.revision() != expectedRevision) {
            var details = new LinkedHashMap<String, Object>();
            details.put("reservation", readable(header, actorId) ? current : null);
            throw new DiningProblem(409, "REVISION_CONFLICT", "The reservation changed. Review the current reservation.").details(details);
        }
        if (!readable(header, actorId)) {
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
            var session = jdbc.queryForObject("SELECT * FROM dining_session WHERE id=?", DiningSession::read, header.session());
            validatePlaces(added, session, current.session());
            insertAttendees(id, added, session, current.session());
            recordChange(id, actorId, "ADD");
        } else if (change == Change.CANCEL) {
            cancelPlaces(id, actorId, "CANCEL");
        } else {
            DiningProblem.require(current.attendees().stream().anyMatch(person -> person.passengerId().equals(target)), "passengerId");
            var preview = leave ? current.leavePreview() : null;
            jdbc.update("""
                    UPDATE dining_reservation_attendee SET status='REMOVED',removed_at=clock_timestamp()
                    WHERE reservation_id=? AND passenger_id=? AND status='ACTIVE'
                    """, id, target);
            recordChange(id, actorId, leave ? "LEAVE" : "REMOVE");
            if (leave && actorId.equals(header.manager()) && preview.successor() != null) {
                jdbc.update("UPDATE dining_reservation SET manager_id=? WHERE id=?", preview.successor().passengerId(), id);
                recordChange(id, actorId, "SUCCESSION");
            } else if ((leave && preview.cancels()) || attendeeIds(id).isEmpty()) {
                cancelPlaces(id, actorId, "AUTO_CANCEL");
            }
        }
        var updated = rawHeader(id, false);
        var result = readable(updated, actorId) ? reservation(updated, actorId, now) : null;
        return saveReceipt(actorId, mutation, operation, digest, 200, new ChangeResult(result));
    }

    private Header lockChange(UUID id, UUID actor, List<UUID> added) {
        var before = header(id, actor, false);
        var affected = added == null ? attendeeIds(id) : added;
        lockPassengers(affected);
        store.lockSession(before.session()).orElseThrow(() -> missing("SESSION_NOT_FOUND"));
        var locked = rawHeader(id, true);
        // Do not acquire extra passenger locks after the session lock if another write added people meanwhile.
        if (added == null && !affected.containsAll(attendeeIds(id))) {
            var details = new LinkedHashMap<String, Object>();
            details.put("reservation", readable(locked, actor) ? reservation(locked, actor, now()) : null);
            throw new DiningProblem(409, "REVISION_CONFLICT", "The reservation changed. Review the current reservation.").details(details);
        }
        return locked;
    }

    private void recordChange(UUID id, UUID actor, String action) {
        jdbc.update("UPDATE dining_reservation SET revision=revision+1,updated_at=clock_timestamp() WHERE id=?", id);
        saveHistory(id, actor, action);
    }

    private void cancelPlaces(UUID id, UUID actor, String action) {
        jdbc.update("UPDATE dining_reservation SET status='CANCELLED',cancelled_at=clock_timestamp() WHERE id=?", id);
        jdbc.update("UPDATE dining_reservation_attendee SET status='CANCELLED' WHERE reservation_id=? AND status='ACTIVE'", id);
        recordChange(id, actor, action);
    }

    private Response replay(UUID actor, UUID mutation, String operation, byte[] digest) {
        // Use the same lock for every operation, including managers who do not attend.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "dining-receipt:" + actor + ":" + mutation);
        var receipt = jdbc.query("""
                SELECT operation,payload_digest,result_status,result_body FROM dining_passenger_receipt
                WHERE passenger_id=? AND mutation_id=?
                """, (rs, n) -> new Receipt(rs.getString(1), rs.getBytes(2), rs.getInt(3), rs.getString(4)), actor, mutation)
                .stream().findFirst().orElse(null);
        if (receipt == null) {
            return null;
        }
        if (!operation.equals(receipt.operation()) || !MessageDigest.isEqual(digest, receipt.digest())) {
            throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different request.");
        }
        return new Response(receipt.status(), mapper.readTree(receipt.body()));
    }

    private Response saveReceipt(UUID actor, UUID mutation, String operation, byte[] digest, int status, Object result) {
        String savedBody = jdbc.queryForObject("""
                INSERT INTO dining_passenger_receipt(passenger_id,mutation_id,operation,payload_digest,result_status,result_body)
                VALUES (?,?,?,?,?,?::jsonb) RETURNING result_body
                """, String.class, actor, mutation, operation, digest, status, mapper.writeValueAsString(result));
        return new Response(status, mapper.readTree(savedBody));
    }

    private void saveHistory(UUID reservation, UUID actor, String action) {
        jdbc.update("""
                INSERT INTO dining_reservation_history(reservation_id,revision,action,actor_passenger_id,snapshot)
                SELECT r.id,r.revision,?,?,jsonb_build_object('header',to_jsonb(r),'attendees',
                    (SELECT jsonb_agg(to_jsonb(a) ORDER BY a.added_order) FROM dining_reservation_attendee a WHERE a.reservation_id=r.id))
                FROM dining_reservation r WHERE r.id=?
                """, action, actor, reservation);
    }

    void lockPassengers(List<UUID> ids) {
        for (UUID id : ids.stream().distinct().sorted().toList()) {
            jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "dining-passenger:" + id);
        }
    }

    Reservation read(UUID id, UUID viewer, Instant now) {
        return reservation(header(id, viewer, false), viewer, now);
    }

    private Header header(UUID id, UUID viewer, boolean lock) {
        return jdbc.query("""
                SELECT r.* FROM dining_reservation r WHERE r.id=? AND (r.manager_id=? OR EXISTS (
                    SELECT 1 FROM dining_reservation_attendee a WHERE a.reservation_id=r.id AND a.passenger_id=?
                    AND (a.status IN ('ACTIVE','RELEASED') OR (r.status='CANCELLED' AND a.status='CANCELLED'))))
                """ + (lock ? " FOR UPDATE" : ""), (rs, n) -> new Header(rs.getObject("id", UUID.class), rs.getObject("session_id", UUID.class),
                        rs.getObject("created_by", UUID.class), rs.getObject("manager_id", UUID.class),
                        rs.getString("status"), rs.getLong("revision")), id, viewer, viewer)
                .stream().findFirst().orElseThrow(() -> missing("RESERVATION_NOT_FOUND"));
    }

    private Header rawHeader(UUID id, boolean lock) {
        return jdbc.query("SELECT * FROM dining_reservation WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> new Header(rs.getObject("id", UUID.class), rs.getObject("session_id", UUID.class),
                        rs.getObject("created_by", UUID.class), rs.getObject("manager_id", UUID.class),
                        rs.getString("status"), rs.getLong("revision")), id)
                .stream().findFirst().orElseThrow(() -> missing("RESERVATION_NOT_FOUND"));
    }

    private boolean readable(Header header, UUID viewer) {
        return viewer.equals(header.manager()) || jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM dining_reservation_attendee WHERE reservation_id=? AND passenger_id=?
                    AND (status IN ('ACTIVE','RELEASED') OR (?='CANCELLED' AND status='CANCELLED')))
                """, Boolean.class, header.id(), viewer, header.status());
    }

    private Reservation reservation(Header header, UUID viewer, Instant now) {
        UUID id = header.id();
        var active = attendeeIds(id);
        var ids = new ArrayList<>(active);
        ids.add(header.creator());
        ids.add(header.manager());
        var people = people(ids);
        var attendees = active.stream().map(people::get).map(person -> new Attendee(person.passengerId(),
                person.givenName(), person.surname(), !person.adult(), person.adult() && person.eligible(),
                attendeeState(id, person.passengerId(), "status"), attendeeState(id, person.passengerId(), "released_at"))).toList();
        var session = jdbc.queryForObject("SELECT * FROM dining_session WHERE id=?", DiningSession::read, header.session());
        var view = sessionView(session, now, viewer);
        return new Reservation(id, header.status(), header.revision(), view, Person.from(people.get(header.creator())),
                Person.from(people.get(header.manager())), attendees, new Viewer(viewer, viewer.equals(header.manager()), active.contains(viewer)),
                view.bookingClosesLocal(), session.settings().date().atTime(session.settings().start()).toString(),
                active.contains(viewer) ? leavePreview(header, viewer, active, people) : null);
    }

    private String attendeeState(UUID reservation, UUID passenger, String field) {
        return jdbc.queryForObject("""
                SELECT CASE WHEN ?='status' THEN a.status ELSE to_char(a.released_at AT TIME ZONE s.timezone,'HH24:MI') END
                FROM dining_reservation_attendee a JOIN dining_session s ON s.id=a.session_id
                WHERE a.reservation_id=? AND a.passenger_id=? AND a.status IN ('ACTIVE','RELEASED')
                """, String.class, field, reservation, passenger);
    }

    private LeavePreview leavePreview(Header header, UUID viewer, List<UUID> active, Map<UUID, Eligibility> people) {
        var others = active.stream().filter(id -> !id.equals(viewer)).toList();
        UUID successor = null;
        boolean manager = viewer.equals(header.manager());
        if (manager) {
            var candidates = others.stream().filter(id -> people.get(id).adult() && people.get(id).eligible()).toList();
            successor = candidates.contains(header.creator()) ? header.creator() : candidates.stream().findFirst().orElse(null);
        }
        boolean cancels = manager ? successor == null : others.isEmpty();
        return new LeavePreview(successor == null ? null : Person.from(people.get(successor)), cancels,
                cancels ? others.stream().map(id -> Person.from(people.get(id))).toList() : List.of());
    }

    DiningSession.PassengerView sessionView(DiningSession session, Instant now, UUID viewer) {
        var restaurant = store.restaurant(session.restaurantId(), false).orElseThrow();
        return forViewer(session.passengerView(restaurant.name(), restaurant.priceType(),
                session.settings().seats() - store.activePlaces(session.id()), now), viewer);
    }

    DiningSession.PassengerView forViewer(DiningSession.PassengerView view, UUID viewer) {
        var session = jdbc.queryForObject("SELECT * FROM dining_session WHERE id=?", DiningSession::read, view.id());
        var conflict = limit(viewer, session);
        var own = conflict == null || "ALREADY_IN_SESSION".equals(conflict.reason()) ? null
                : new OwnConflict(conflict.reason(), conflict.conflict().restaurantName(), conflict.conflict().mealPeriod(),
                        conflict.conflict().localStart(), conflict.conflict().sessionDate());
        return view.forViewer(mine(viewer, view.id()), own);
    }

    private Mine mine(UUID viewer, UUID session) {
        var headers = jdbc.query("""
                SELECT r.id,r.manager_id,EXISTS(SELECT 1 FROM dining_reservation_attendee a
                    WHERE a.reservation_id=r.id AND a.passenger_id=? AND a.status IN ('ACTIVE','RELEASED')) AS attending
                FROM dining_reservation r WHERE r.session_id=? AND r.status='ACTIVE' AND (r.manager_id=? OR EXISTS (
                    SELECT 1 FROM dining_reservation_attendee a WHERE a.reservation_id=r.id AND a.passenger_id=? AND a.status IN ('ACTIVE','RELEASED')))
                ORDER BY attending DESC,r.created_at,r.id LIMIT 1
                """, (rs, n) -> Map.entry(rs.getObject("id", UUID.class), rs.getObject("manager_id", UUID.class)),
                viewer, session, viewer, viewer);
        if (headers.isEmpty()) {
            return null;
        }
        var header = headers.getFirst();
        var attendees = attendeeIds(header.getKey());
        var ids = new ArrayList<>(attendees);
        ids.add(header.getValue());
        var people = people(ids);
        return new Mine(header.getKey(), viewer.equals(header.getValue()), attendees.contains(viewer),
                attendees.stream().filter(id -> !id.equals(viewer)).map(id -> people.get(id).givenName()).toList(),
                people.get(header.getValue()).givenName());
    }

    private List<UUID> attendeeIds(UUID reservation) {
        return jdbc.queryForList("""
                SELECT passenger_id FROM dining_reservation_attendee WHERE reservation_id=? AND status IN ('ACTIVE','RELEASED') ORDER BY added_order
                """, UUID.class, reservation);
    }

    private Map<UUID, Eligibility> people(List<UUID> ids) {
        var result = new LinkedHashMap<UUID, Eligibility>();
        for (var person : passengers.eligibility(ids)) {
            result.put(person.passengerId(), person);
        }
        return result;
    }

    private Limit limit(UUID passenger, DiningSession target) {
        var places = jdbc.query("""
                SELECT s.*,r.name AS restaurant_name,r.price_type FROM dining_reservation_attendee a
                JOIN dining_reservation h ON h.id=a.reservation_id JOIN dining_session s ON s.id=a.session_id
                JOIN restaurant r ON r.id=s.restaurant_id
                WHERE a.passenger_id=? AND a.status='ACTIVE' AND h.status='ACTIVE' ORDER BY s.starts_at,s.id,a.added_order
                """, (rs, n) -> new Place(DiningSession.read(rs, n), rs.getString("restaurant_name"), rs.getString("price_type")), passenger);
        boolean complimentary = "COMPLIMENTARY".equals(store.restaurant(target.restaurantId(), false).orElseThrow().priceType());
        for (String reason : List.of("ALREADY_IN_SESSION", "OVERLAP", "MEAL_LIMIT")) {
            for (var place : places) {
                var other = place.session();
                boolean matches = switch (reason) {
                    case "ALREADY_IN_SESSION" -> target.id().equals(other.id());
                    case "OVERLAP" -> target.startsAt().isBefore(other.endsAt()) && other.startsAt().isBefore(target.endsAt());
                    default -> complimentary && "COMPLIMENTARY".equals(place.priceType())
                            && target.settings().date().equals(other.settings().date())
                            && target.settings().mealPeriod().equals(other.settings().mealPeriod());
                };
                if (matches) {
                    return new Limit(passenger, reason, new Conflict(place.restaurantName(), other.settings().mealPeriod(),
                            other.settings().start().toString(), other.settings().date().toString()));
                }
            }
        }
        if (complimentary) {
            var entries = jdbc.query("""
                    SELECT s.*,r.name AS restaurant_name,r.price_type FROM dining_entry e
                    JOIN dining_session s ON s.id=e.session_id JOIN restaurant r ON r.id=s.restaurant_id
                    WHERE e.passenger_id=? AND e.counts_for_meal_limit AND s.voyage_id=? AND s.session_date=? AND s.meal_period=?
                    ORDER BY s.starts_at,s.id LIMIT 1
                    """, (rs, n) -> new Place(DiningSession.read(rs, n), rs.getString("restaurant_name"), rs.getString("price_type")),
                    passenger, target.voyageId(), target.settings().date(), target.settings().mealPeriod());
            if (!entries.isEmpty()) {
                var entry = entries.getFirst();
                return new Limit(passenger, "MEAL_LIMIT", new Conflict(entry.restaurantName(), entry.session().settings().mealPeriod(),
                        entry.session().settings().start().toString(), entry.session().settings().date().toString()));
            }
        }
        return null;
    }

    private static DiningProblem diningLimit(List<Limit> limits) {
        return new DiningProblem(409, "DINING_LIMIT", "Some attendees already hold conflicting dining places.")
                .details(Map.of("attendees", limits));
    }

    private static DiningProblem missing(String code) {
        return new DiningProblem(404, code, "The requested reservation or session is not available.");
    }

    Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }
}
