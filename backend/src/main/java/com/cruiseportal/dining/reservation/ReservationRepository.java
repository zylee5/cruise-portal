package com.cruiseportal.dining.reservation;

import com.cruiseportal.dining.session.DiningSession;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** SQL for dining reservations, attendees, history and passenger receipts. The services choose the lock order. */
@Repository
class ReservationRepository {
    record Header(UUID id, UUID session, UUID creator, UUID manager, String status, long revision) {}
    record Receipt(String operation, byte[] digest, int status, String body) {}
    record AttendeeRow(UUID passengerId, String status, String releasedAt, boolean entered) {}
    record Place(DiningSession session, String restaurantName, String priceType) {}
    record EntryPlace(DiningSession session, String restaurantName, String priceType, boolean countsForMealLimit) {}
    record Mine(UUID reservation, UUID manager) {}
    record Snapshot(DiningSession session, String restaurantName, UUID id, UUID creator, UUID manager,
            List<UUID> attendees, List<String> statuses, List<String> releasedAt, int allocated, boolean hadReservations) {}

    private static final RowMapper<Header> HEADER = (rs, n) -> new Header(rs.getObject("id", UUID.class),
            rs.getObject("session_id", UUID.class), rs.getObject("created_by", UUID.class), rs.getObject("manager_id", UUID.class),
            rs.getString("status"), rs.getLong("revision"));

    private final JdbcTemplate jdbc;

    ReservationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    byte[] createDigest(UUID mutationId, UUID sessionId, List<UUID> attendeeIds) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'mutationId', ?::text,
                        'sessionId', ?::text,
                        'attendeeIds', to_jsonb(?::text[])
                    )::text,
                    'UTF8'))
                """, byte[].class, mutationId.toString(), sessionId.toString(), orderedIds(attendeeIds));
    }

    byte[] transferDigest(UUID reservation, UUID mutationId, long expectedRevision, UUID newManagerId) {
        // The path is part of the input. A mutation ID cannot transfer two different reservations.
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'reservationId', ?::uuid,
                        'body', jsonb_build_object(
                            'mutationId', ?::text,
                            'expectedRevision', ?::bigint,
                            'newManagerId', ?::text
                        )
                    )::text,
                    'UTF8'))
                """, byte[].class, reservation, mutationId.toString(), expectedRevision, newManagerId.toString());
    }

    byte[] addDigest(UUID reservation, UUID mutationId, long expectedRevision, List<UUID> attendeeIds) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'reservationId', ?::uuid,
                        'passengerId', NULL::uuid,
                        'body', jsonb_build_object(
                            'mutationId', ?::text,
                            'expectedRevision', ?::bigint,
                            'attendeeIds', to_jsonb(?::text[])
                        )
                    )::text,
                    'UTF8'))
                """, byte[].class, reservation, mutationId.toString(), expectedRevision, orderedIds(attendeeIds));
    }

    byte[] removeDigest(UUID reservation, UUID passenger, UUID mutationId, long expectedRevision) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'reservationId', ?::uuid,
                        'passengerId', ?::uuid,
                        'body', jsonb_build_object(
                            'mutationId', ?::text,
                            'expectedRevision', ?::bigint
                        )
                    )::text,
                    'UTF8'))
                """, byte[].class, reservation, passenger, mutationId.toString(), expectedRevision);
    }

    byte[] cancelDigest(UUID reservation, UUID mutationId, long expectedRevision) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'reservationId', ?::uuid,
                        'passengerId', NULL::uuid,
                        'body', jsonb_build_object(
                            'mutationId', ?::text,
                            'expectedRevision', ?::bigint
                        )
                    )::text,
                    'UTF8'))
                """, byte[].class, reservation, mutationId.toString(), expectedRevision);
    }

    void lockReceipt(UUID actor, UUID mutation) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "dining-receipt:" + actor + ":" + mutation);
    }

    Optional<Receipt> receipt(UUID actor, UUID mutation) {
        return jdbc.query("""
                SELECT operation,payload_digest,result_status,result_body FROM dining_passenger_receipt
                WHERE passenger_id=? AND mutation_id=?
                """, (rs, n) -> new Receipt(rs.getString(1), rs.getBytes(2), rs.getInt(3), rs.getString(4)), actor, mutation)
                .stream().findFirst();
    }

    /** Returns the saved JSON body, as PostgreSQL normalizes it. */
    String saveReceipt(UUID actor, UUID mutation, String operation, byte[] digest, int status, String body) {
        return jdbc.queryForObject("""
                INSERT INTO dining_passenger_receipt(passenger_id,mutation_id,operation,payload_digest,result_status,result_body)
                VALUES (?,?,?,?,?,?::jsonb) RETURNING result_body
                """, String.class, actor, mutation, operation, digest, status, body);
    }

    UUID insertHeader(UUID session, UUID actor) {
        return jdbc.queryForObject("""
                INSERT INTO dining_reservation(session_id,created_by,manager_id) VALUES (?,?,?) RETURNING id
                """, UUID.class, session, actor, actor);
    }

    /** Returns false when the passenger already holds an active place in the session. */
    boolean insertAttendee(UUID reservation, UUID session, UUID passenger) {
        try {
            jdbc.update("INSERT INTO dining_reservation_attendee(reservation_id,session_id,passenger_id) VALUES (?,?,?)",
                    reservation, session, passenger);
            return true;
        } catch (DataIntegrityViolationException failure) {
            if (failure.getMostSpecificCause() instanceof SQLException sql && "23505".equals(sql.getSQLState())
                    && sql.getMessage().contains("dining_attendee_active_session_passenger")) {
                return false;
            }
            throw failure;
        }
    }

    void transferManager(UUID reservation, UUID manager) {
        jdbc.update("UPDATE dining_reservation SET manager_id=?,revision=revision+1,updated_at=clock_timestamp() WHERE id=?",
                manager, reservation);
    }

    void setManager(UUID reservation, UUID manager) {
        jdbc.update("UPDATE dining_reservation SET manager_id=? WHERE id=?", manager, reservation);
    }

    void incrementRevision(UUID reservation) {
        jdbc.update("UPDATE dining_reservation SET revision=revision+1,updated_at=clock_timestamp() WHERE id=?", reservation);
    }

    void cancel(UUID reservation) {
        jdbc.update("UPDATE dining_reservation SET status='CANCELLED',cancelled_at=clock_timestamp() WHERE id=?", reservation);
        jdbc.update("UPDATE dining_reservation_attendee SET status='CANCELLED' WHERE reservation_id=? AND status='ACTIVE'", reservation);
    }

    void removeAttendee(UUID reservation, UUID passenger) {
        jdbc.update("""
                UPDATE dining_reservation_attendee SET status='REMOVED',removed_at=clock_timestamp()
                WHERE reservation_id=? AND passenger_id=? AND status='ACTIVE'
                """, reservation, passenger);
    }

    void saveHistory(UUID reservation, UUID actor, String action) {
        jdbc.update("""
                INSERT INTO dining_reservation_history(reservation_id,revision,action,actor_passenger_id,snapshot)
                SELECT r.id,r.revision,?,?,jsonb_build_object('header',to_jsonb(r),'attendees',
                    (SELECT jsonb_agg(to_jsonb(a) ORDER BY a.added_order) FROM dining_reservation_attendee a WHERE a.reservation_id=r.id))
                FROM dining_reservation r WHERE r.id=?
                """, action, actor, reservation);
    }

    /** Finds a reservation that the viewer manages or attends. */
    Optional<Header> visibleHeader(UUID reservation, UUID viewer) {
        return jdbc.query("""
                SELECT r.* FROM dining_reservation r WHERE r.id=? AND (r.manager_id=? OR EXISTS (
                    SELECT 1 FROM dining_reservation_attendee a WHERE a.reservation_id=r.id AND a.passenger_id=?
                    AND (a.status IN ('ACTIVE','RELEASED') OR (r.status='CANCELLED' AND a.status='CANCELLED'))))
                """, HEADER, reservation, viewer, viewer).stream().findFirst();
    }

    Optional<Header> header(UUID reservation, boolean lock) {
        return jdbc.query("SELECT * FROM dining_reservation WHERE id=?" + (lock ? " FOR UPDATE" : ""), HEADER, reservation)
                .stream().findFirst();
    }

    boolean attends(Header header, UUID viewer) {
        return jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM dining_reservation_attendee WHERE reservation_id=? AND passenger_id=?
                    AND (status IN ('ACTIVE','RELEASED') OR (?='CANCELLED' AND status='CANCELLED')))
                """, Boolean.class, header.id(), viewer, header.status());
    }

    List<UUID> attendeeIds(UUID reservation) {
        return jdbc.queryForList("""
                SELECT passenger_id FROM dining_reservation_attendee WHERE reservation_id=? AND status IN ('ACTIVE','RELEASED') ORDER BY added_order
                """, UUID.class, reservation);
    }

    /** Active and released attendees of each reservation, in the order they were added. */
    Map<UUID, List<UUID>> attendeeIds(Collection<UUID> reservations) {
        var result = new LinkedHashMap<UUID, List<UUID>>();
        jdbc.query("""
                SELECT reservation_id,passenger_id FROM dining_reservation_attendee
                WHERE reservation_id=ANY(?::uuid[]) AND status IN ('ACTIVE','RELEASED') ORDER BY reservation_id,added_order
                """, (ResultSet rs) -> {
                    add(result, rs.getObject("reservation_id", UUID.class), rs.getObject("passenger_id", UUID.class));
                }, (Object) ids(reservations));
        return result;
    }

    boolean hasEntry(UUID session, UUID passenger) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM dining_entry WHERE session_id=? AND passenger_id=?)",
                Boolean.class, session, passenger));
    }

    boolean hasAnyEntry(UUID reservation, UUID session) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM dining_reservation_attendee a
                    JOIN dining_entry e ON e.session_id=a.session_id AND e.passenger_id=a.passenger_id
                    WHERE a.reservation_id=? AND a.session_id=? AND a.status='ACTIVE')
                """, Boolean.class, reservation, session));
    }

    /** Active and released attendees with their state and check-in flag, in the order they were added. */
    List<AttendeeRow> attendees(UUID reservation) {
        return jdbc.query("""
                SELECT a.passenger_id,a.status,to_char(a.released_at AT TIME ZONE s.timezone,'HH24:MI') AS released_at,
                    EXISTS(SELECT 1 FROM dining_entry e WHERE e.session_id=a.session_id AND e.passenger_id=a.passenger_id) AS entered
                FROM dining_reservation_attendee a JOIN dining_session s ON s.id=a.session_id
                WHERE a.reservation_id=? AND a.status IN ('ACTIVE','RELEASED') ORDER BY a.added_order
                """, (rs, n) -> new AttendeeRow(rs.getObject("passenger_id", UUID.class), rs.getString("status"),
                        rs.getString("released_at"), rs.getBoolean("entered")), reservation);
    }

    /** Active places in active reservations for each passenger, ordered by session start. */
    Map<UUID, List<Place>> activePlaces(Collection<UUID> passengers) {
        var result = new LinkedHashMap<UUID, List<Place>>();
        jdbc.query("""
                SELECT a.passenger_id,s.*,r.name AS restaurant_name,r.price_type FROM dining_reservation_attendee a
                JOIN dining_reservation h ON h.id=a.reservation_id JOIN dining_session s ON s.id=a.session_id
                JOIN restaurant r ON r.id=s.restaurant_id
                WHERE a.passenger_id=ANY(?::uuid[]) AND a.status='ACTIVE' AND h.status='ACTIVE'
                ORDER BY a.passenger_id,s.starts_at,s.id,a.added_order
                """, (ResultSet rs) -> {
                    add(result, rs.getObject("passenger_id", UUID.class), place(rs));
                }, (Object) ids(passengers));
        return result;
    }

    /** All voyage dining entries for each passenger, ordered by session start (SEC-07 / SEC-20). */
    Map<UUID, List<EntryPlace>> voyageEntries(Collection<UUID> passengers, UUID voyage) {
        var result = new LinkedHashMap<UUID, List<EntryPlace>>();
        jdbc.query("""
                SELECT e.passenger_id,e.counts_for_meal_limit,s.*,r.name AS restaurant_name,r.price_type
                FROM dining_entry e
                JOIN dining_session s ON s.id=e.session_id JOIN restaurant r ON r.id=s.restaurant_id
                WHERE e.passenger_id=ANY(?::uuid[]) AND s.voyage_id=?
                ORDER BY e.passenger_id,s.starts_at,s.id
                """, (ResultSet rs) -> {
                    add(result, rs.getObject("passenger_id", UUID.class), new EntryPlace(
                            DiningSession.read(rs, 0), rs.getString("restaurant_name"),
                            rs.getString("price_type"), rs.getBoolean("counts_for_meal_limit")));
                }, ids(passengers), voyage);
        return result;
    }

    /**
     * For each session, the active reservation that the viewer attends or manages.
     * An attended reservation comes first, then the oldest.
     */
    Map<UUID, Mine> mine(UUID viewer, Collection<UUID> sessions) {
        var result = new LinkedHashMap<UUID, Mine>();
        jdbc.query("""
                SELECT DISTINCT ON (r.session_id) r.session_id,r.id,r.manager_id FROM dining_reservation r
                WHERE r.session_id=ANY(?::uuid[]) AND r.status='ACTIVE' AND (r.manager_id=? OR EXISTS (
                    SELECT 1 FROM dining_reservation_attendee a WHERE a.reservation_id=r.id AND a.passenger_id=? AND a.status IN ('ACTIVE','RELEASED')))
                ORDER BY r.session_id,EXISTS(SELECT 1 FROM dining_reservation_attendee a
                    WHERE a.reservation_id=r.id AND a.passenger_id=? AND a.status IN ('ACTIVE','RELEASED')) DESC,r.created_at,r.id
                """, (ResultSet rs) -> {
                    result.put(rs.getObject("session_id", UUID.class),
                            new Mine(rs.getObject("id", UUID.class), rs.getObject("manager_id", UUID.class)));
                }, ids(sessions), viewer, viewer, viewer);
        return result;
    }

    List<Snapshot> itinerary(UUID voyage, UUID passenger) {
        return snapshots("s.voyage_id=? AND EXISTS (SELECT 1 FROM dining_reservation_attendee a "
                + "WHERE a.reservation_id=r.id AND a.passenger_id=? AND a.status IN ('ACTIVE','RELEASED'))", voyage, passenger);
    }

    List<Snapshot> managed(UUID voyage, UUID manager, Instant endsAfter) {
        return snapshots("s.voyage_id=? AND r.manager_id=? AND s.ends_at>?", voyage, manager, Timestamp.from(endsAfter));
    }

    List<Snapshot> session(UUID session) {
        return snapshots("s.id=?", session);
    }

    private List<Snapshot> snapshots(String where, Object... parameters) {
        // Read reservation headers, active places, capacity, and session times from one database snapshot.
        return jdbc.query("""
                SELECT s.*,t.name AS restaurant_name,r.id AS reservation_id,r.created_by,r.manager_id,
                    ARRAY(SELECT a.passenger_id FROM dining_reservation_attendee a
                        WHERE a.reservation_id=r.id AND a.status IN ('ACTIVE','RELEASED') ORDER BY a.added_order,a.id) AS attendee_ids,
                    ARRAY(SELECT a.status FROM dining_reservation_attendee a WHERE a.reservation_id=r.id
                        AND a.status IN ('ACTIVE','RELEASED') ORDER BY a.added_order,a.id) AS attendee_statuses,
                    ARRAY(SELECT to_char(a.released_at AT TIME ZONE s.timezone,'HH24:MI') FROM dining_reservation_attendee a
                        WHERE a.reservation_id=r.id AND a.status IN ('ACTIVE','RELEASED') ORDER BY a.added_order,a.id) AS release_times,
                    (SELECT count(*) FROM dining_reservation_attendee a JOIN dining_reservation h ON h.id=a.reservation_id
                        WHERE a.session_id=s.id AND a.status='ACTIVE' AND h.status='ACTIVE')
                        + (SELECT count(*) FROM dining_entry e WHERE e.session_id=s.id AND NOT EXISTS (
                            SELECT 1 FROM dining_reservation_attendee a JOIN dining_reservation h ON h.id=a.reservation_id
                            WHERE a.id=e.attendee_id AND a.status='ACTIVE' AND h.status='ACTIVE')) AS allocated,
                    EXISTS(SELECT 1 FROM dining_reservation h WHERE h.session_id=s.id) AS had_reservations
                FROM dining_session s JOIN restaurant t ON t.id=s.restaurant_id
                LEFT JOIN dining_reservation r ON r.session_id=s.id AND r.status='ACTIVE'
                WHERE
                """ + where + " ORDER BY s.starts_at,s.id,r.created_at,r.id", (rs, index) -> new Snapshot(
                        DiningSession.read(rs, index), rs.getString("restaurant_name"), rs.getObject("reservation_id", UUID.class),
                        rs.getObject("created_by", UUID.class), rs.getObject("manager_id", UUID.class),
                        List.of((UUID[]) rs.getArray("attendee_ids").getArray()), List.of((String[]) rs.getArray("attendee_statuses").getArray()),
                        Arrays.asList((String[]) rs.getArray("release_times").getArray()), rs.getInt("allocated"),
                        rs.getBoolean("had_reservations")), parameters);
    }

    private static Place place(ResultSet rs) throws SQLException {
        return new Place(DiningSession.read(rs, 0), rs.getString("restaurant_name"), rs.getString("price_type"));
    }

    private static <T> void add(Map<UUID, List<T>> groups, UUID key, T value) {
        groups.computeIfAbsent(key, ignored -> new java.util.ArrayList<>()).add(value);
    }

    private static String[] ids(Collection<UUID> values) {
        return values.stream().distinct().map(UUID::toString).toArray(String[]::new);
    }

    private static String[] orderedIds(List<UUID> values) {
        return values.stream().map(UUID::toString).toArray(String[]::new);
    }
}
