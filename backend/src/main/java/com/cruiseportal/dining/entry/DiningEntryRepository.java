package com.cruiseportal.dining.entry;

import com.cruiseportal.dining.session.DiningSession;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** SQL for dining entries, pending scan decisions, attendee place release, and release receipts. */
@Repository
class DiningEntryRepository {
    record Place(UUID id, UUID reservationId, UUID passengerId, String status, Instant releasedAt, UUID releasedBy) {}

    record EntryRow(UUID passengerId, UUID attendeeId, String admission, Integer lateMinutes, String reason,
            Instant recordedAt, UUID recordedBy) {}

    record ScanDecision(UUID id, UUID passengerId, String kind, Instant createdAt, Instant usedAt) {}

    record PartyMemberRow(UUID passengerId, String status, boolean arrived) {}

    record ConflictRow(String restaurantName, String sessionDate, String localStart, String localEnd, String kind) {}

    record ReleaseReceipt(String operation, byte[] digest, String body) {}

    private final JdbcTemplate jdbc;

    DiningEntryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    Optional<ScanDecision> findDecision(UUID scanId, UUID sessionId, UUID staffAccountId) {
        return jdbc.query("""
                SELECT * FROM dining_entry_scan WHERE id=? AND session_id=? AND staff_account_id=?
                """, (rs, n) -> new ScanDecision(
                rs.getObject("id", UUID.class),
                rs.getObject("passenger_id", UUID.class),
                rs.getString("kind"),
                rs.getTimestamp("created_at").toInstant(),
                instant(rs.getTimestamp("used_at"))), scanId, sessionId, staffAccountId).stream().findFirst();
    }

    UUID insertDecision(UUID sessionId, UUID passengerId, String kind, UUID staffAccountId, Instant createdAt) {
        return jdbc.queryForObject("""
                INSERT INTO dining_entry_scan(session_id,passenger_id,kind,staff_account_id,created_at)
                VALUES (?,?,?,?,?) RETURNING id
                """, UUID.class, sessionId, passengerId, kind, staffAccountId, Timestamp.from(createdAt));
    }

    void markDecisionUsed(UUID scanId, Instant usedAt) {
        jdbc.update("UPDATE dining_entry_scan SET used_at=? WHERE id=?", Timestamp.from(usedAt), scanId);
    }

    void deleteExpiredDecisions() {
        jdbc.update("DELETE FROM dining_entry_scan WHERE created_at<clock_timestamp()-interval '1 day'");
    }

    List<Place> findPlaces(UUID sessionId) {
        return jdbc.query("""
                SELECT a.* FROM dining_reservation_attendee a JOIN dining_reservation r ON r.id=a.reservation_id
                WHERE a.session_id=? AND a.status IN ('ACTIVE','RELEASED') AND r.status='ACTIVE' ORDER BY a.added_order,a.id
                """, DiningEntryRepository::place, sessionId);
    }

    Optional<Place> findAttendeePlace(UUID attendeeId, UUID sessionId) {
        return jdbc.query("SELECT * FROM dining_reservation_attendee WHERE id=? AND session_id=?",
                DiningEntryRepository::place, attendeeId, sessionId).stream().findFirst();
    }

    List<EntryRow> findEntries(UUID sessionId) {
        return jdbc.query("SELECT * FROM dining_entry WHERE session_id=? ORDER BY recorded_at DESC,id DESC",
                (rs, n) -> new EntryRow(
                        rs.getObject("passenger_id", UUID.class),
                        rs.getObject("attendee_id", UUID.class),
                        rs.getString("admission"),
                        rs.getObject("late_minutes", Integer.class),
                        rs.getString("exception_reason"),
                        rs.getTimestamp("recorded_at").toInstant(),
                        rs.getObject("recorded_by", UUID.class)), sessionId);
    }

    Optional<ConflictRow> findConflict(UUID passengerId, DiningSession session, boolean mealLimit) {
        return jdbc.query("""
                SELECT t.name,s.session_date,s.local_start,s.local_end,'RESERVATION' AS kind,s.starts_at FROM dining_reservation_attendee a
                JOIN dining_reservation r ON r.id=a.reservation_id JOIN dining_session s ON s.id=a.session_id
                JOIN restaurant t ON t.id=s.restaurant_id WHERE a.passenger_id=? AND a.status='ACTIVE' AND r.status='ACTIVE'
                AND s.voyage_id=? AND
                """ + (mealLimit ? "t.price_type='COMPLIMENTARY' AND s.session_date=? AND s.meal_period=?" : "s.starts_at<? AND s.ends_at>?")
                + (mealLimit ? """
                 UNION ALL SELECT t.name,s.session_date,s.local_start,s.local_end,'ENTRY',s.starts_at FROM dining_entry e
                 JOIN dining_session s ON s.id=e.session_id JOIN restaurant t ON t.id=s.restaurant_id
                 WHERE e.passenger_id=? AND (e.counts_for_meal_limit OR t.price_type='COMPLIMENTARY')
                 AND s.voyage_id=? AND s.session_date=? AND s.meal_period=?
                """ : """
                 UNION ALL SELECT t.name,s.session_date,s.local_start,s.local_end,'ENTRY',s.starts_at FROM dining_entry e
                 JOIN dining_session s ON s.id=e.session_id JOIN restaurant t ON t.id=s.restaurant_id
                 WHERE e.passenger_id=? AND s.voyage_id=? AND s.starts_at<? AND s.ends_at>?
                """) + " ORDER BY starts_at,name LIMIT 1",
                (rs, n) -> new ConflictRow(rs.getString(1), rs.getString(2),
                        rs.getTime(3).toLocalTime().toString(), rs.getTime(4).toLocalTime().toString(), rs.getString(5)),
                mealLimit ? new Object[] {passengerId, session.voyageId(), session.settings().date(), session.settings().mealPeriod(),
                        passengerId, session.voyageId(), session.settings().date(), session.settings().mealPeriod()}
                        : new Object[] {passengerId, session.voyageId(), Timestamp.from(session.endsAt()), Timestamp.from(session.startsAt()),
                        passengerId, session.voyageId(), Timestamp.from(session.endsAt()), Timestamp.from(session.startsAt())})
                .stream().findFirst();
    }

    void restoreAttendee(UUID attendeeId) {
        jdbc.update("UPDATE dining_reservation_attendee SET status='ACTIVE',released_at=NULL,released_by=NULL WHERE id=?",
                attendeeId);
    }

    void releaseAttendee(UUID attendeeId, Instant releasedAt, UUID actorAccountId) {
        jdbc.update("UPDATE dining_reservation_attendee SET status='RELEASED',released_at=?,released_by=? WHERE id=?",
                Timestamp.from(releasedAt), actorAccountId, attendeeId);
    }

    void insertEntry(UUID sessionId, UUID passengerId, UUID attendeeId, String admission, Integer lateMinutes,
            boolean placeWasReleased, String exceptionReason, boolean countsForMealLimit,
            UUID recordedBy, Instant recordedAt) {
        jdbc.update("""
                INSERT INTO dining_entry(session_id,passenger_id,attendee_id,admission,late_minutes,place_was_released,
                    exception_reason,counts_for_meal_limit,recorded_by,recorded_at) VALUES (?,?,?,?,?,?,?,?,?,?)
                """, sessionId, passengerId, attendeeId, admission, lateMinutes, placeWasReleased,
                exceptionReason, countsForMealLimit, recordedBy, Timestamp.from(recordedAt));
    }

    void appendReservationHistory(UUID reservationId, String action, UUID staffAccountId) {
        jdbc.update("UPDATE dining_reservation SET revision=revision+1,updated_at=clock_timestamp() WHERE id=?", reservationId);
        jdbc.update("""
                INSERT INTO dining_reservation_history(reservation_id,revision,action,actor_staff_account_id,snapshot)
                SELECT r.id,r.revision,?,?,jsonb_build_object('header',to_jsonb(r),'attendees',
                    (SELECT jsonb_agg(to_jsonb(a) ORDER BY a.added_order) FROM dining_reservation_attendee a WHERE a.reservation_id=r.id))
                FROM dining_reservation r WHERE r.id=?
                """, action, staffAccountId, reservationId);
    }

    UUID findReservationManager(UUID reservationId) {
        return jdbc.queryForObject("SELECT manager_id FROM dining_reservation WHERE id=?", UUID.class, reservationId);
    }

    List<PartyMemberRow> findPartyMembers(UUID reservationId) {
        return jdbc.query("""
                SELECT a.passenger_id,a.status,EXISTS(SELECT 1 FROM dining_entry e WHERE e.attendee_id=a.id) AS arrived
                FROM dining_reservation_attendee a WHERE a.reservation_id=? AND a.status IN ('ACTIVE','RELEASED') ORDER BY a.added_order,a.id
                """, (rs, n) -> new PartyMemberRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getBoolean(3)), reservationId);
    }

    byte[] releaseDigest(UUID mutationId, UUID attendeeId) {
        return jdbc.queryForObject("""
                SELECT sha256(convert_to(
                    jsonb_build_object(
                        'mutationId', ?::text,
                        'attendeeId', ?::text
                    )::text,
                    'UTF8'))
                """, byte[].class, mutationId.toString(), attendeeId.toString());
    }

    Optional<ReleaseReceipt> findReleaseReceipt(UUID actorAccountId, UUID mutationId) {
        return jdbc.query("""
                SELECT operation,payload_digest,result_body FROM dining_mutation_receipt
                WHERE actor_account_id=? AND client_request_id=?
                """, (rs, n) -> new ReleaseReceipt(rs.getString(1), rs.getBytes(2), rs.getString(3)),
                actorAccountId, mutationId).stream().findFirst();
    }

    void saveReleaseReceipt(UUID actorAccountId, UUID mutationId, String operation, byte[] digest,
            UUID restaurantId, String body) {
        jdbc.update("""
                INSERT INTO dining_mutation_receipt(actor_account_id,client_request_id,operation,payload_digest,
                    restaurant_id,result_status,result_body)
                VALUES (?,?,?,?,?,200,?::jsonb)
                """, actorAccountId, mutationId, operation, digest, restaurantId, body);
    }

    private static Place place(ResultSet rs, int row) throws SQLException {
        return new Place(rs.getObject("id", UUID.class), rs.getObject("reservation_id", UUID.class),
                rs.getObject("passenger_id", UUID.class), rs.getString("status"),
                instant(rs.getTimestamp("released_at")), rs.getObject("released_by", UUID.class));
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
