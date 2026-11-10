package com.cruiseportal.dining;

import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerAccess.Eligibility;
import com.cruiseportal.passenger.api.PassengerRouteHandler.Response;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class DiningReservations {
    record Person(UUID passengerId, String givenName, String surname) {
        static Person from(Eligibility person) {
            return new Person(person.passengerId(), person.givenName(), person.surname());
        }
    }
    record Attendee(UUID passengerId, String givenName, String surname, boolean minor) {}
    record Viewer(UUID passengerId, boolean manager, boolean attendee) {}
    record Reservation(UUID id, String status, long revision, DiningSession.PassengerView session,
            Person createdBy, Person manager, List<Attendee> attendees, Viewer viewer,
            String addUntilLocal, String changeUntilLocal) {}
    record Mine(UUID reservationId, boolean manager, boolean attending, List<String> attendeeNames, String managerGivenName) {}
    record Conflict(String restaurantName, String mealPeriod, String localStart, String sessionDate) {}
    record OwnConflict(String reason, String restaurantName, String mealPeriod, String localStart, String sessionDate) {}
    record Limit(UUID passengerId, String reason, Conflict conflict) {}
    private record Place(DiningSession session, String restaurantName, String priceType) {}
    private record Header(UUID id, UUID session, UUID creator, UUID manager, String status, long revision) {}
    private record Receipt(String operation, byte[] digest, int status, String body) {}
    private static final String CREATE = "CREATE_RESERVATION";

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
        // Serialize receipts even when the manager does not attend or a retry changes the attendee list.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "dining-receipt:" + actorId + ":" + mutation);
        byte[] digest = jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))", byte[].class, json);
        var receipt = jdbc.query("""
                SELECT operation,payload_digest,result_status,result_body FROM dining_passenger_receipt
                WHERE passenger_id=? AND mutation_id=?
                """, (rs, n) -> new Receipt(rs.getString(1), rs.getBytes(2), rs.getInt(3), rs.getString(4)), actorId, mutation)
                .stream().findFirst().orElse(null);
        if (receipt != null) {
            if (!CREATE.equals(receipt.operation()) || !MessageDigest.isEqual(digest, receipt.digest())) {
                throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different request.");
            }
            return new Response(receipt.status(), mapper.readTree(receipt.body()));
        }
        UUID sessionId = request.uuid("sessionId");
        var ids = body.path("attendeeIds");
        DiningProblem.require(ids.isArray() && ids.size() >= 1 && ids.size() <= 20, "attendeeIds");
        var attendees = new ArrayList<UUID>();
        for (var id : ids) {
            DiningProblem.require(id.isString(), "attendeeIds");
            UUID attendee = DiningRequest.uuid(id.asString(), "attendeeIds");
            DiningProblem.require(!attendees.contains(attendee), "attendeeIds");
            attendees.add(attendee);
        }
        // All active-place writes must use this lock namespace and ascending order before the session lock.
        lockPassengers(attendees);
        if (!actor.adult()) {
            throw new DiningProblem(403, "ADULT_REQUIRED", "An adult must create the reservation.");
        }
        if (!actor.eligible()) {
            throw new DiningProblem(409, "ATTENDEE_NOT_ELIGIBLE", "The attendee is no longer eligible.")
                    .details(Map.of("attendees", List.of(Map.of("passengerId", actorId, "reason", "NOT_ELIGIBLE"))));
        }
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
        var conflicts = attendees.stream().map(attendee -> limit(attendee, session)).filter(java.util.Objects::nonNull).toList();
        if (!conflicts.isEmpty()) {
            throw diningLimit(conflicts);
        }
        if (view.seatsLeft() < attendees.size()) {
            throw new DiningProblem(409, "NOT_ENOUGH_SEATS", "There are not enough seats.")
                    .details(Map.of("seatsLeft", view.seatsLeft()));
        }
        UUID reservation = jdbc.queryForObject("""
                INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id
                """, UUID.class, sessionId, actorId, actorId);
        for (UUID attendee : attendees) {
            try {
                jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                        reservation, sessionId, attendee);
            } catch (DataIntegrityViolationException failure) {
                if (failure.getMostSpecificCause() instanceof SQLException sql && "23505".equals(sql.getSQLState())
                        && sql.getMessage().contains("dining_attendee_active_session_passenger")) {
                    throw diningLimit(List.of(new Limit(attendee, "ALREADY_IN_SESSION", new Conflict(view.restaurantName(),
                            view.mealPeriod(), view.localStart(), view.sessionDate()))));
                }
                throw failure;
            }
        }
        jdbc.update("""
                INSERT INTO dining_reservation_history(reservation_id,revision,action,actor_passenger_id,snapshot)
                SELECT r.id,r.revision,'CREATE',?,jsonb_build_object('header',to_jsonb(r),'attendees',
                    (SELECT jsonb_agg(to_jsonb(a) ORDER BY a.added_order) FROM dining_reservation_attendee a WHERE a.reservation_id=r.id))
                FROM dining_reservation r WHERE r.id=?
                """, actorId, reservation);
        var result = read(reservation, actorId, now);
        String savedBody = jdbc.queryForObject("""
                INSERT INTO dining_passenger_receipt(passenger_id,mutation_id,operation,payload_digest,result_status,result_body)
                VALUES (?,?,?,?,201,?::jsonb)
                RETURNING result_body
                """, String.class, actorId, mutation, CREATE, digest, mapper.writeValueAsString(result));
        return new Response(201, mapper.readTree(savedBody));
    }

    void lockPassengers(List<UUID> ids) {
        for (UUID id : ids.stream().distinct().sorted().toList()) {
            jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "dining-passenger:" + id);
        }
    }

    Reservation read(UUID id, UUID viewer, Instant now) {
        var header = jdbc.query("""
                SELECT r.* FROM dining_reservation r WHERE r.id=? AND (r.manager_id=? OR EXISTS (
                    SELECT 1 FROM dining_reservation_attendee a WHERE a.reservation_id=r.id AND a.passenger_id=?
                    AND (a.status='ACTIVE' OR (r.status='CANCELLED' AND a.status='CANCELLED'))))
                """, (rs, n) -> new Header(rs.getObject("id", UUID.class), rs.getObject("session_id", UUID.class),
                        rs.getObject("created_by", UUID.class), rs.getObject("manager_id", UUID.class),
                        rs.getString("status"), rs.getLong("revision")), id, viewer, viewer)
                .stream().findFirst().orElseThrow(() -> missing("RESERVATION_NOT_FOUND"));
        var active = attendeeIds(id);
        var ids = new ArrayList<>(active);
        ids.add(header.creator());
        ids.add(header.manager());
        var people = people(ids);
        var attendees = active.stream().map(people::get).map(person -> new Attendee(person.passengerId(),
                person.givenName(), person.surname(), !person.adult())).toList();
        var session = jdbc.queryForObject("SELECT * FROM dining_session WHERE id=?", DiningSession::read, header.session());
        var view = sessionView(session, now, viewer);
        return new Reservation(id, header.status(), header.revision(), view, Person.from(people.get(header.creator())),
                Person.from(people.get(header.manager())), attendees, new Viewer(viewer, viewer.equals(header.manager()), active.contains(viewer)),
                view.bookingClosesLocal(), session.settings().date().atTime(session.settings().start()).toString());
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
                    WHERE a.reservation_id=r.id AND a.passenger_id=? AND a.status='ACTIVE') AS attending
                FROM dining_reservation r WHERE r.session_id=? AND r.status='ACTIVE' AND (r.manager_id=? OR EXISTS (
                    SELECT 1 FROM dining_reservation_attendee a WHERE a.reservation_id=r.id AND a.passenger_id=? AND a.status='ACTIVE'))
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
                SELECT passenger_id FROM dining_reservation_attendee WHERE reservation_id=? AND status='ACTIVE' ORDER BY added_order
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
