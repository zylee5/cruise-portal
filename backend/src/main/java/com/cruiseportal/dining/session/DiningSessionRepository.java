package com.cruiseportal.dining.session;

import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.session.DiningSession.Settings;
import com.cruiseportal.dining.session.DiningSessionService.SessionInput;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.ObjectMapper;

/** Dining session SQL, lock primitives, and session mutation receipts. Public within the dining module only. */
@Repository
public class DiningSessionRepository {
    record Receipt(String operation, byte[] digest, UUID restaurantId, int status, String body) {}

    /** Places held in the session {@code s}: active attendees of active reservations, plus entries not counted there. */
    private static final String ACTIVE_PLACES = """
            ((SELECT count(*) FROM dining_reservation_attendee a JOIN dining_reservation r ON r.id=a.reservation_id
                WHERE a.session_id=s.id AND a.status='ACTIVE' AND r.status='ACTIVE')
              + (SELECT count(*) FROM dining_entry e WHERE e.session_id=s.id AND NOT EXISTS (
                SELECT 1 FROM dining_reservation_attendee a JOIN dining_reservation r ON r.id=a.reservation_id
                WHERE a.id=e.attendee_id AND a.status='ACTIVE' AND r.status='ACTIVE')))""";

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    @Autowired
    public DiningSessionRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public DiningSessionRepository(JdbcTemplate jdbc) {
        this(jdbc, new ObjectMapper());
    }

    public Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    List<DiningSession> findByRestaurantAndVoyage(UUID restaurantId, UUID voyageId) {
        return jdbc.query("SELECT * FROM dining_session WHERE restaurant_id=? AND voyage_id=? ORDER BY starts_at",
                DiningSession::read, restaurantId, voyageId);
    }

    public List<DiningSession> windowSessions(UUID voyageId, LocalDate first, LocalDate last, Instant now) {
        return jdbc.query("SELECT * FROM dining_session WHERE voyage_id=? AND session_date BETWEEN ? AND ? AND ends_at>?",
                DiningSession::read, voyageId, first, last, Timestamp.from(now));
    }

    public List<DiningSession.PassengerView> passengerSessions(UUID voyageId, LocalDate first, LocalDate last, Instant now) {
        return jdbc.query("""
                SELECT s.*, r.name AS restaurant_name, r.price_type, %s AS active_places
                FROM dining_session s JOIN restaurant r ON r.id=s.restaurant_id
                WHERE s.voyage_id=? AND s.session_date BETWEEN ? AND ? AND s.ends_at>?
                ORDER BY lower(r.name),r.id,s.starts_at
                """.formatted(ACTIVE_PLACES), (rs, row) -> {
            var session = DiningSession.read(rs, row);
            return session.passengerView(rs.getString("restaurant_name"), rs.getString("price_type"),
                    session.settings().seats() - rs.getInt("active_places"), now);
        }, voyageId, first, last, now.atOffset(ZoneOffset.UTC));
    }

    public int activePlaces(UUID sessionId) {
        return jdbc.queryForObject("SELECT " + ACTIVE_PLACES + " FROM (SELECT ?::uuid AS id) s", Integer.class, sessionId);
    }

    public DiningSession session(UUID id) {
        return jdbc.queryForObject("SELECT * FROM dining_session WHERE id=?", DiningSession::read, id);
    }

    public Optional<DiningSession> findById(UUID id, boolean lock) {
        return jdbc.query("SELECT * FROM dining_session WHERE id=?" + (lock ? " FOR UPDATE" : ""),
                DiningSession::read, id).stream().findFirst();
    }

    public Optional<DiningSession> lockSession(UUID id) {
        return findById(id, true);
    }

    public boolean hadReservations(UUID sessionId) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM dining_reservation WHERE session_id=?)", Boolean.class, sessionId);
    }

    DiningSession.View view(DiningSession session, Schedule voyage, Instant now) {
        return session.view(voyage, now, activePlaces(session.id()), hadReservations(session.id()));
    }

    Optional<Settings> overlappingSession(UUID restaurantId, Instant start, Instant end) {
        return jdbc.query("""
                SELECT * FROM dining_session WHERE restaurant_id=?
                  AND tstzrange(starts_at, ends_at, '[)') && tstzrange(?, ?, '[)')
                ORDER BY starts_at LIMIT 1
                """, DiningSession::read, restaurantId, start.atOffset(ZoneOffset.UTC), end.atOffset(ZoneOffset.UTC))
                .stream().findFirst().map(DiningSession::settings);
    }

    DiningSession createSession(UUID restaurantId, UUID voyageId, String timezone, Settings settings, long revision) {
        return translate("23P01", "SESSION_OVERLAP", "Choose a time that does not overlap another session.", () ->
                jdbc.queryForObject("""
                        INSERT INTO dining_session(restaurant_id,voyage_id,timezone,session_date,meal_period,local_start,local_end,
                            seats,admission_type,booking_opens_local,booking_closes_local,revision)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING *
                        """, DiningSession::read, restaurantId, voyageId, timezone, settings.date(), settings.mealPeriod(),
                        settings.start(), settings.end(), settings.seats(), settings.admission(),
                        settings.opens(), settings.closes(), revision));
    }

    DiningSession changeSession(UUID id, Settings settings) {
        return translate("23P01", "SESSION_OVERLAP", "Choose a time that does not overlap another session.", () ->
                jdbc.queryForObject("""
                        UPDATE dining_session SET session_date=?,meal_period=?,local_start=?,local_end=?,seats=?,admission_type=?,
                            booking_opens_local=?,booking_closes_local=?,revision=revision+1,updated_at=clock_timestamp()
                        WHERE id=? RETURNING *
                        """, DiningSession::read, settings.date(), settings.mealPeriod(), settings.start(), settings.end(),
                        settings.seats(), settings.admission(), settings.opens(), settings.closes(), id));
    }

    void versionSession(UUID id, long revision, UUID actorAccountId, boolean deleted) {
        jdbc.update("""
                INSERT INTO dining_session_version(session_id,revision,snapshot,deleted,changed_by)
                SELECT id,?::bigint,to_jsonb(s) || jsonb_build_object('revision',?::bigint),?,?
                FROM dining_session s WHERE id=?
                """, revision, revision, deleted, actorAccountId, id);
    }

    void deleteSession(UUID id) {
        jdbc.update("DELETE FROM dining_session WHERE id=?", id);
    }

    byte[] createSessionDigest(UUID mutationId, UUID voyageId, SessionInput input) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("mutationId", mutationId.toString());
        if (voyageId != null) {
            payload.put("voyageId", voyageId.toString());
        }
        putSessionFields(payload, input);
        return jsonbDigest(payload);
    }

    byte[] batchCreateDigest(UUID mutationId, UUID voyageId, List<SessionInput> items) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("mutationId", mutationId.toString());
        if (voyageId != null) {
            payload.put("voyageId", voyageId.toString());
        }
        if (items != null) {
            payload.put("items", items.stream().map(item -> {
                if (item == null || item.nonObject()) {
                    return null;
                }
                var map = new LinkedHashMap<String, Object>();
                putSessionFields(map, item);
                return map;
            }).toList());
        }
        return jsonbDigest(payload);
    }

    byte[] changeSessionDigest(UUID mutationId, Long expectedRevision, SessionInput input) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("mutationId", mutationId.toString());
        if (expectedRevision != null) {
            payload.put("expectedRevision", expectedRevision);
        }
        putSessionFields(payload, input);
        return jsonbDigest(payload);
    }

    byte[] deleteSessionDigest(UUID mutationId, Long expectedRevision, Boolean confirmed) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'mutationId', ?::text,
                        'expectedRevision', ?::bigint,
                        'confirmed', ?::boolean
                    )::text,
                    'UTF8'))
                """, byte[].class, mutationId.toString(), expectedRevision, confirmed);
    }

    Optional<Receipt> findReceipt(UUID actorAccountId, UUID mutationId) {
        return jdbc.query("""
                SELECT operation,payload_digest,restaurant_id,result_status,result_body FROM dining_mutation_receipt
                WHERE actor_account_id=? AND client_request_id=?
                """, (rs, n) -> new Receipt(rs.getString(1), rs.getBytes(2), rs.getObject(3, UUID.class),
                rs.getInt(4), rs.getString(5)), actorAccountId, mutationId).stream().findFirst();
    }

    void saveReceipt(UUID actorAccountId, UUID mutationId, String operation, byte[] digest, UUID restaurantId,
            int status, String body) {
        jdbc.update("""
                INSERT INTO dining_mutation_receipt(actor_account_id,client_request_id,operation,payload_digest,
                    restaurant_id,result_status,result_body)
                VALUES (?,?,?,?,?,?,?::jsonb)
                """, actorAccountId, mutationId, operation, digest, restaurantId, status, body);
    }

    private byte[] jsonbDigest(Map<String, Object> payload) {
        return jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))",
                byte[].class, mapper.writeValueAsString(payload));
    }

    private static void putSessionFields(Map<String, Object> target, SessionInput input) {
        if (input == null) {
            return;
        }
        if (input.sessionDate() != null) {
            target.put("sessionDate", input.sessionDate());
        }
        if (input.mealPeriod() != null) {
            target.put("mealPeriod", input.mealPeriod());
        }
        if (input.localStart() != null) {
            target.put("localStart", input.localStart());
        }
        if (input.localEnd() != null) {
            target.put("localEnd", input.localEnd());
        }
        if (input.seats() != null) {
            target.put("seats", input.seats());
        }
        if (input.admissionType() != null) {
            target.put("admissionType", input.admissionType());
        }
        if (input.bookingOpensLocal() != null) {
            target.put("bookingOpensLocal", input.bookingOpensLocal().orElse(null));
        }
        if (input.bookingClosesLocal() != null) {
            target.put("bookingClosesLocal", input.bookingClosesLocal().orElse(null));
        }
    }

    private static <T> T translate(String sqlState, String code, String message, Supplier<T> write) {
        try {
            return write.get();
        } catch (DataAccessException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql && sqlState.equals(sql.getSQLState())) {
                throw new DiningProblem(409, code, message);
            }
            throw failure;
        }
    }
}
