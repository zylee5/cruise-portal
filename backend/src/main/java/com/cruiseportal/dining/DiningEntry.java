package com.cruiseportal.dining;

import static com.cruiseportal.dining.MenuContent.map;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditTrail;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerAccess.CardHolder;
import com.cruiseportal.passenger.api.PassengerAccess.Eligibility;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.staffaccess.api.StaffRouteHandler.Response;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
class DiningEntry {
    static final String PERMISSION = "dining.attendance.scan";
    record Person(String givenName, String surname, boolean minor) {}
    record Place(UUID id, UUID reservation, UUID passenger, String status, Instant releasedAt, UUID releasedBy) {}
    record Entry(UUID passenger, UUID attendee, String admission, Integer lateMinutes, String reason,
            Instant recordedAt, UUID recordedBy) {}
    record Decision(UUID id, UUID passenger, String kind, Instant createdAt, Instant usedAt) {}
    record Evaluation(Map<String, Object> result, String kind, String admission, Place place) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final DiningStore store;
    private final DiningLocks locks;
    private final PassengerAccess passengers;
    private final StaffAccess staff;
    private final AuditTrail audit;
    private final TransactionTemplate transactions;

    DiningEntry(JdbcTemplate jdbc, ObjectMapper mapper, DiningStore store, DiningLocks locks,
            PassengerAccess passengers, StaffAccess staff, AuditTrail audit, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.store = store;
        this.locks = locks;
        this.passengers = passengers;
        this.staff = staff;
        this.audit = audit;
        transactions = new TransactionTemplate(manager);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    Response handle(String method, String path, Map<String, String> input, UUID requestId) {
        return transactions.execute(status -> {
            UUID sid = UUID.fromString(path.split("/")[3]);
            var initial = session(sid, false);
            staff.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, initial.restaurantId()), PERMISSION);
            if ("GET".equals(method)) {
                // Decision Q8 (ARC-10): entry page reads take no dining_session FOR UPDATE lock; writes still lock below.
                return new Response(200, page(initial, now()));
            }
            var body = mapper.readTree(input.getOrDefault("_body", "{}"));
            DiningProblem.require(body != null && body.isObject(), "body");
            if (path.endsWith("/release")) {
                return release(initial, body, requestId);
            }
            if (path.endsWith("/admit")) {
                return admit(initial, body, requestId);
            }
            Instant scanTime = now();
            if (!"OPEN".equals(new DiningEntryTimes(initial.startsAt(), initial.endsAt()).state(scanTime))) {
                return new Response(200, evaluate(initial, null, scanTime).result());
            }
            var credential = body.path("credential");
            var holder = passengers.findByCard(credential.isString() ? credential.asString() : null, initial.voyageId()).orElse(null);
            if (holder != null) {
                locks.lockPassengers(List.of(holder.passengerId()));
            }
            var current = session(sid, true);
            Instant time = now();
            if (holder != null) {
                holder = passengers.cardHolder(holder.passengerId(), current.voyageId()).orElse(null);
            }
            var evaluated = evaluate(current, holder, time);
            return new Response(200, finish(current, holder, evaluated, time, null, requestId));
        });
    }

    private Response admit(DiningSession initial, JsonNode body, UUID requestId) {
        var request = new DiningRequest(body);
        UUID scanId = request.uuid("scanId");
        var decision = decision(scanId, initial.id());
        if (decision == null) {
            throw expired();
        }
        var reasonNode = body.path("reason");
        String reason = reasonNode.isMissingNode() || reasonNode.isNull() ? null : reasonNode.asString();
        DiningProblem.require(reasonNode.isMissingNode() || reasonNode.isNull() || reasonNode.isString(), "reason");
        DiningProblem.require(reason == null || reason.codePointCount(0, reason.length()) <= 200, "reason");
        DiningProblem.require("EXCEPTION".equals(decision.kind()) || reason == null || reason.isEmpty(), "reason");
        locks.lockPassengers(List.of(decision.passenger()));
        var current = session(initial.id(), true);
        decision = decision(scanId, current.id());
        Instant time = now();
        if (decision == null || decision.usedAt() != null || !time.isBefore(decision.createdAt().plusSeconds(120))) {
            throw expired();
        }
        var holder = passengers.cardHolder(decision.passenger(), current.voyageId()).orElse(null);
        var evaluated = evaluate(current, holder, time);
        jdbc.update("UPDATE dining_entry_scan SET used_at=? WHERE id=?", Timestamp.from(time), scanId);
        // A decision authorizes only the action that staff reviewed. Return changed decisions without recording entry.
        if (!decision.kind().equals(evaluated.kind())) {
            if (evaluated.admission() != null) {
                // A newly reserved place needs a fresh scan, rather than a stale walk-in confirmation.
                throw expired();
            }
            return new Response(200, offer(current, holder, evaluated, time));
        }
        return new Response(200, record(current, holder, evaluated, time, reason, requestId));
    }

    private Decision decision(UUID id, UUID sid) {
        return jdbc.query("""
                SELECT * FROM dining_entry_scan WHERE id=? AND session_id=? AND staff_account_id=?
                """, (rs, n) -> new Decision(rs.getObject("id", UUID.class), rs.getObject("passenger_id", UUID.class),
                        rs.getString("kind"), rs.getTimestamp("created_at").toInstant(), instant(rs.getTimestamp("used_at"))),
                id, sid, staff.currentActor().accountId()).stream().findFirst().orElse(null);
    }

    private Map<String, Object> finish(DiningSession session, CardHolder holder, Evaluation evaluation, Instant time, String reason, UUID requestId) {
        if (evaluation.admission() != null) {
            return record(session, holder, evaluation, time, reason, requestId);
        }
        return offer(session, holder, evaluation, time);
    }

    private Map<String, Object> offer(DiningSession session, CardHolder holder, Evaluation evaluated, Instant time) {
        var result = evaluated.result();
        if (evaluated.kind() != null) {
            UUID id = jdbc.queryForObject("""
                    INSERT INTO dining_entry_scan(session_id,passenger_id,kind,staff_account_id,created_at)
                    VALUES (?,?,?,?,?) RETURNING id
                    """, UUID.class, session.id(), holder.passengerId(), evaluated.kind(), staff.currentActor().accountId(), Timestamp.from(time));
            result.put("scanId", id);
        }
        return result;
    }

    private Evaluation evaluate(DiningSession session, CardHolder holder, Instant time) {
        var times = new DiningEntryTimes(session.startsAt(), session.endsAt());
        if ("CLOSED".equals(times.state(time))) {
            return result(map("result", "SCAN_CLOSED"));
        }
        if ("NOT_OPEN".equals(times.state(time))) {
            return result(map("result", "SCAN_NOT_OPEN", "opensAt", times.opensAt().toString()));
        }
        if (holder == null) {
            return result(map("result", "CARD_NOT_RECOGNISED"));
        }
        var response = map("person", new Person(holder.givenName(), holder.surname(), holder.minor()));
        if (!holder.participationActive()) {
            response.put("result", "CARD_NOT_VALID");
            return result(response);
        }
        var entry = entries(session.id()).stream().filter(value -> value.passenger().equals(holder.passengerId())).findFirst().orElse(null);
        if (entry != null) {
            response.putAll(map("result", "ALREADY_RECORDED", "recordedAt", entry.recordedAt().toString(),
                    "recordedByName", staff.displayName(entry.recordedBy())));
            return result(response);
        }
        int seats = seatsLeft(session);
        var place = places(session.id()).stream().filter(value -> value.passenger().equals(holder.passengerId())).findFirst().orElse(null);
        boolean cutoff = times.exception(time);
        if (place != null) {
            boolean held = "ACTIVE".equals(place.status());
            response.put("reservation", party(place.reservation()));
            if (held && !cutoff) {
                return new Evaluation(response, null, times.late(time) ? "LATE" : "ON_TIME", place);
            }
            response.put("releasedAt", place.releasedAt() == null ? null : place.releasedAt().toString());
            if (!held && seats == 0) {
                response.put("result", cutoff ? "CANNOT_ADMIT" : "CANNOT_ADMIT_LATE");
                if (cutoff) {
                    response.put("reason", "NO_SEATS");
                }
                return result(response);
            }
            response.putAll(map("result", cutoff ? "CAN_ADMIT_EXCEPTION" : "CAN_ADMIT_LATE", "seatsLeft", seats));
            if (cutoff) {
                response.put("placeHeld", held);
            }
            return new Evaluation(response, cutoff ? "EXCEPTION" : "LATE_RELEASED", null, place);
        }
        String refusal = null;
        Map<String, Object> conflict = null;
        boolean mealLimit = complimentary(session);
        if ("RESERVATION_ONLY".equals(session.settings().admission())) {
            refusal = "RESERVATION_ONLY";
        } else {
            if (mealLimit) {
                conflict = conflict(holder.passengerId(), session, true);
                if (conflict != null) {
                    refusal = "MEAL_LIMIT";
                }
            }
            if (refusal == null) {
                conflict = conflict(holder.passengerId(), session, false);
                if (conflict != null) {
                    refusal = "OVERLAP";
                }
            }
            if (refusal == null && seats == 0) {
                refusal = "NO_SEATS";
            }
        }
        if (refusal != null) {
            response.putAll(map("result", "CANNOT_ADMIT_WALK_IN", "reason", refusal, "conflict", conflict));
            return result(response);
        }
        response.putAll(map("result", "CAN_ADMIT_WALK_IN", "seatsLeft", seats, "mealLimitApplies", mealLimit));
        return new Evaluation(response, "WALK_IN", null, null);
    }

    private Map<String, Object> conflict(UUID passenger, DiningSession session, boolean meal) {
        return jdbc.query("""
                SELECT t.name,s.session_date,s.local_start,s.local_end,'RESERVATION' AS kind,s.starts_at FROM dining_reservation_attendee a
                JOIN dining_reservation r ON r.id=a.reservation_id JOIN dining_session s ON s.id=a.session_id
                JOIN restaurant t ON t.id=s.restaurant_id WHERE a.passenger_id=? AND a.status='ACTIVE' AND r.status='ACTIVE'
                AND s.voyage_id=? AND
                """ + (meal ? "t.price_type='COMPLIMENTARY' AND s.session_date=? AND s.meal_period=?" : "s.starts_at<? AND s.ends_at>?")
                + (meal ? """
                 UNION ALL SELECT t.name,s.session_date,s.local_start,s.local_end,'ENTRY',s.starts_at FROM dining_entry e
                 JOIN dining_session s ON s.id=e.session_id JOIN restaurant t ON t.id=s.restaurant_id
                 WHERE e.passenger_id=? AND e.counts_for_meal_limit AND s.voyage_id=? AND s.session_date=? AND s.meal_period=?
                """ : "") + " ORDER BY starts_at,name LIMIT 1", (rs, n) -> map("restaurantName", rs.getString(1), "sessionDate", rs.getString(2),
                        "localStart", rs.getTime(3).toLocalTime().toString(), "localEnd", rs.getTime(4).toLocalTime().toString(), "kind", rs.getString(5)),
                meal ? new Object[] {passenger, session.voyageId(), session.settings().date(), session.settings().mealPeriod(),
                    passenger, session.voyageId(), session.settings().date(), session.settings().mealPeriod()}
                    : new Object[] {passenger, session.voyageId(), Timestamp.from(session.endsAt()), Timestamp.from(session.startsAt())})
                .stream().findFirst().orElse(null);
    }

    private Map<String, Object> record(DiningSession session, CardHolder holder, Evaluation evaluated, Instant time, String reason, UUID requestId) {
        var place = evaluated.place();
        boolean released = place != null && "RELEASED".equals(place.status());
        String admission = evaluated.admission() != null ? evaluated.admission()
                : "EXCEPTION".equals(evaluated.kind()) ? "EXCEPTION" : place == null ? "WALK_IN" : "LATE";
        boolean mealLimit = place == null && complimentary(session);
        Integer minutes = place == null ? null : new DiningEntryTimes(session.startsAt(), session.endsAt()).lateMinutes(time);
        if (released) {
            jdbc.update("UPDATE dining_reservation_attendee SET status='ACTIVE',released_at=NULL,released_by=NULL WHERE id=?", place.id());
            history(place.reservation(), "RELEASED_PLACE_ADMIT");
        }
        jdbc.update("""
                INSERT INTO dining_entry(session_id,passenger_id,attendee_id,admission,late_minutes,place_was_released,
                    exception_reason,counts_for_meal_limit,recorded_by,recorded_at) VALUES (?,?,?,?,?,?,?,?,?,?)
                """, session.id(), holder.passengerId(), place == null ? null : place.id(), admission, minutes, released,
                "EXCEPTION".equals(admission) ? reason : null, mealLimit, staff.currentActor().accountId(), Timestamp.from(time));
        event(session.id(), "DINING_ENTRY", admission, time, requestId);
        if ("EXCEPTION".equals(admission)) {
            event(session.id(), "DINING_ENTRY_EXCEPTION", null, time, requestId);
        }
        return map("result", "ADMITTED", "person", new Person(holder.givenName(), holder.surname(), holder.minor()),
                "admission", admission, "lateMinutes", minutes, "placeWasReleased", released, "mealLimitApplies", mealLimit,
                "reservation", place == null ? null : party(place.reservation()), "seatsLeft", seatsLeft(session), "recordedAt", time.toString());
    }

    private Response release(DiningSession initial, JsonNode body, UUID requestId) {
        var request = new DiningRequest(body);
        UUID mutation = request.uuid("mutationId");
        UUID attendee = request.uuid("attendeeId");
        UUID actor = staff.currentActor().accountId();
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", actor + ":" + mutation);
        byte[] digest = jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))", byte[].class, mapper.writeValueAsString(body));
        String operation = "PLACE_RELEASE " + initial.id();
        var receipts = jdbc.queryForList("SELECT * FROM dining_mutation_receipt WHERE actor_account_id=? AND client_request_id=?", actor, mutation);
        if (!receipts.isEmpty()) {
            var receipt = receipts.getFirst();
            if (!operation.equals(receipt.get("operation")) || !MessageDigest.isEqual(digest, (byte[]) receipt.get("payload_digest"))) {
                throw new DiningProblem(409, "REQUEST_ID_REUSED", "Use a new mutation ID for a different request.");
            }
            return new Response(200, mapper.readTree(receipt.get("result_body").toString()));
        }
        // Release does not acquire a passenger lock: it only removes an allocation and never adds one.
        var session = session(initial.id(), true);
        Instant time = now();
        if (!time.isBefore(session.endsAt())) {
            throw new DiningProblem(409, "SCAN_CLOSED", "The session has ended.");
        }
        if (time.isBefore(new DiningEntryTimes(session.startsAt(), session.endsAt()).graceEndsAt())) {
            throw new DiningProblem(409, "RELEASE_NOT_OPEN", "Release opens after the grace period.");
        }
        var place = jdbc.query("SELECT * FROM dining_reservation_attendee WHERE id=? AND session_id=?", DiningEntry::place, attendee, session.id())
                .stream().findFirst().orElseThrow(() -> new DiningProblem(404, "ATTENDEE_NOT_FOUND", "The attendee does not exist."));
        if (!"ACTIVE".equals(place.status()) || entries(session.id()).stream().anyMatch(entry -> attendee.equals(entry.attendee()))
                || !places(session.id()).contains(place)) {
            throw new DiningProblem(409, "ATTENDEE_NOT_RELEASABLE", "This place cannot be released.");
        }
        store.activePlaces(session.id());
        jdbc.update("UPDATE dining_reservation_attendee SET status='RELEASED',released_at=?,released_by=? WHERE id=?",
                Timestamp.from(time), actor, attendee);
        history(place.reservation(), "PLACE_RELEASE");
        event(session.id(), "DINING_PLACE_RELEASE", null, time, requestId);
        var person = person(place.passenger());
        var result = map("name", person.givenName() + " " + person.surname(), "releasedAt", time.toString());
        jdbc.update("""
                INSERT INTO dining_mutation_receipt(actor_account_id,client_request_id,operation,payload_digest,restaurant_id,result_status,result_body)
                VALUES (?,?,?,?,?,200,?::jsonb)
                """, actor, mutation, operation, digest, session.restaurantId(), mapper.writeValueAsString(result));
        return new Response(200, result);
    }

    private void history(UUID reservation, String action) {
        jdbc.update("UPDATE dining_reservation SET revision=revision+1,updated_at=clock_timestamp() WHERE id=?", reservation);
        jdbc.update("""
                INSERT INTO dining_reservation_history(reservation_id,revision,action,actor_staff_account_id,snapshot)
                SELECT r.id,r.revision,?,?,jsonb_build_object('header',to_jsonb(r),'attendees',
                    (SELECT jsonb_agg(to_jsonb(a) ORDER BY a.added_order) FROM dining_reservation_attendee a WHERE a.reservation_id=r.id))
                FROM dining_reservation r WHERE r.id=?
                """, action, staff.currentActor().accountId(), reservation);
    }

    private Map<String, Object> page(DiningSession session, Instant time) {
        var restaurant = store.restaurant(session.restaurantId(), false).orElseThrow();
        var places = places(session.id());
        var entries = entries(session.id());
        var names = new HashMap<UUID, Person>();
        Function<UUID, Person> people = id -> names.computeIfAbsent(id, this::person);
        var parties = new HashMap<UUID, Map<String, Object>>();
        Function<UUID, Map<String, Object>> reservations = id -> parties.computeIfAbsent(id, value -> party(value, people));
        var arrivedIds = entries.stream().map(Entry::attendee).filter(java.util.Objects::nonNull).toList();
        var waiting = places.stream().filter(place -> "ACTIVE".equals(place.status()) && !arrivedIds.contains(place.id()))
                .map(place -> map("attendeeId", place.id(), "person", people.apply(place.passenger()), "reservation", reservations.apply(place.reservation())))
                .sorted(Comparator.comparing(this::sortName)).toList();
        var arrived = entries.stream().map(entry -> map("person", people.apply(entry.passenger()), "recordedAt", entry.recordedAt().toString(),
                "admission", entry.admission(), "lateMinutes", entry.lateMinutes(), "reason", entry.reason())).toList();
        var released = places.stream().filter(place -> "RELEASED".equals(place.status())).sorted(Comparator.comparing(Place::releasedAt).reversed())
                .map(place -> map("attendeeId", place.id(), "person", people.apply(place.passenger()), "reservation", reservations.apply(place.reservation()),
                        "releasedAt", place.releasedAt().toString(), "releasedByName", staff.displayName(place.releasedBy()))).toList();
        var times = new DiningEntryTimes(session.startsAt(), session.endsAt());
        return map("session", map("id", session.id(), "restaurantId", session.restaurantId(), "restaurantName", restaurant.name(),
                "priceType", restaurant.priceType(), "sessionDate", session.settings().date().toString(), "mealPeriod", session.settings().mealPeriod(),
                "localStart", session.settings().start().toString(), "localEnd", session.settings().end().toString(), "timezone", session.timezone(),
                "startsAt", session.startsAt().toString(), "endsAt", session.endsAt().toString(), "admissionType", session.settings().admission(), "seats", session.settings().seats()),
                "serverNow", time.toString(), "scanOpensAt", times.opensAt().toString(),
                "graceEndsAt", times.graceEndsAt().toString(), "lateCutoffAt", times.cutoffAt().toString(),
                "state", times.state(time),
                "counts", map("entries", entries.size(), "reservationEntries", arrivedIds.size(), "walkInEntries", entries.size() - arrivedIds.size(),
                        "expected", waiting.size(), "released", released.size(), "seatsLeft", seatsLeft(session)),
                "notArrived", waiting, "arrived", arrived, "released", released);
    }

    @SuppressWarnings("unchecked")
    private String sortName(Map<String, Object> row) {
        var party = (Map<String, Object>) row.get("reservation");
        var manager = (Map<String, Object>) party.get("manager");
        var person = (Person) row.get("person");
        return manager.get("givenName") + " " + manager.get("surname") + " " + person.givenName() + " " + person.surname() + row.get("attendeeId");
    }

    private Map<String, Object> party(UUID reservation) {
        return party(reservation, this::person);
    }

    private Map<String, Object> party(UUID reservation, Function<UUID, Person> names) {
        UUID manager = jdbc.queryForObject("SELECT manager_id FROM dining_reservation WHERE id=?", UUID.class, reservation);
        var people = jdbc.query("""
                SELECT a.passenger_id,a.status,EXISTS(SELECT 1 FROM dining_entry e WHERE e.attendee_id=a.id) AS arrived
                FROM dining_reservation_attendee a WHERE a.reservation_id=? AND a.status IN ('ACTIVE','RELEASED') ORDER BY a.added_order,a.id
                """, (rs, n) -> {
                    var person = names.apply(rs.getObject(1, UUID.class));
                    return map("givenName", person.givenName(), "surname", person.surname(), "minor", person.minor(),
                            "state", rs.getBoolean(3) ? "ARRIVED" : "RELEASED".equals(rs.getString(2)) ? "RELEASED" : "NOT_ARRIVED");
                }, reservation);
        var name = names.apply(manager);
        return map("manager", map("givenName", name.givenName(), "surname", name.surname()), "size", people.size(),
                "arrivedCount", people.stream().filter(person -> "ARRIVED".equals(person.get("state"))).count(), "people", people);
    }

    private List<Place> places(UUID session) {
        return jdbc.query("""
                SELECT a.* FROM dining_reservation_attendee a JOIN dining_reservation r ON r.id=a.reservation_id
                WHERE a.session_id=? AND a.status IN ('ACTIVE','RELEASED') AND r.status='ACTIVE' ORDER BY a.added_order,a.id
                """, DiningEntry::place, session);
    }

    private static Place place(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Place(rs.getObject("id", UUID.class), rs.getObject("reservation_id", UUID.class), rs.getObject("passenger_id", UUID.class),
                rs.getString("status"), instant(rs.getTimestamp("released_at")), rs.getObject("released_by", UUID.class));
    }

    private List<Entry> entries(UUID session) {
        return jdbc.query("SELECT * FROM dining_entry WHERE session_id=? ORDER BY recorded_at DESC,id DESC", (rs, n) -> new Entry(
                rs.getObject("passenger_id", UUID.class), rs.getObject("attendee_id", UUID.class), rs.getString("admission"),
                rs.getObject("late_minutes", Integer.class), rs.getString("exception_reason"), rs.getTimestamp("recorded_at").toInstant(),
                rs.getObject("recorded_by", UUID.class)), session);
    }

    private Person person(UUID id) {
        Eligibility person = passengers.eligibility(List.of(id)).getFirst();
        return new Person(person.givenName(), person.surname(), !person.adult());
    }

    private DiningSession session(UUID id, boolean lock) {
        return jdbc.query("SELECT * FROM dining_session WHERE id=?" + (lock ? " FOR UPDATE" : ""), DiningSession::read, id)
                .stream().findFirst().orElseThrow(() -> new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist."));
    }

    private int seatsLeft(DiningSession session) { return Math.max(0, session.settings().seats() - store.activePlaces(session.id())); }
    private boolean complimentary(DiningSession session) { return "COMPLIMENTARY".equals(store.restaurant(session.restaurantId(), false).orElseThrow().priceType()); }
    private static Evaluation result(Map<String, Object> result) { return new Evaluation(result, null, null, null); }
    private static Instant instant(Timestamp timestamp) { return timestamp == null ? null : timestamp.toInstant(); }
    private Instant now() { return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant(); }
    private static DiningProblem expired() { return new DiningProblem(409, "SCAN_EXPIRED", "Scan the card again."); }

    private void event(UUID session, String action, String reason, Instant time, UUID requestId) {
        var actor = staff.currentActor();
        audit.append(new AuditEventDetails(time, actor.accountId(), actor.staffId(), action, "DINING_SESSION", session.toString(), "SUCCESS", requestId, reason, null));
    }

    @Scheduled(fixedDelay = 60000)
    void cleanup() {
        jdbc.update("DELETE FROM dining_entry_scan WHERE created_at<clock_timestamp()-interval '1 day'");
    }
}
