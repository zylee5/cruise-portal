package com.cruiseportal.dining;

import com.cruiseportal.dining.DiningSession.Settings;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Restaurant and session SQL. Public for the dining capability packages. */
@Repository
public class DiningStore {
    public record Restaurant(UUID id, String name, String priceType, String defaultAdmissionType, int defaultSeats, long revision) {}
    record RestaurantSettings(String name, String price, String admission, int seats) {}

    /** Places held in the session {@code s}: active attendees of active reservations, plus walk-in entries. */
    private static final String ACTIVE_PLACES = """
            ((SELECT count(*) FROM dining_reservation_attendee a JOIN dining_reservation r ON r.id=a.reservation_id
                WHERE a.session_id=s.id AND a.status='ACTIVE' AND r.status='ACTIVE')
              + (SELECT count(*) FROM dining_entry e WHERE e.session_id=s.id AND e.attendee_id IS NULL))""";

    private final JdbcTemplate jdbc;

    DiningStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<Restaurant> restaurants() {
        return jdbc.query("SELECT * FROM restaurant ORDER BY name,id", DiningStore::restaurant);
    }

    public Optional<Restaurant> restaurant(UUID id, boolean lock) {
        return jdbc.query("SELECT * FROM restaurant WHERE id=?" + (lock ? " FOR UPDATE" : ""), DiningStore::restaurant, id)
                .stream().findFirst();
    }

    Restaurant saveRestaurant(UUID id, RestaurantSettings settings) {
        return translate("23505", "RESTAURANT_NAME_TAKEN", "Choose a unique restaurant name.", () -> id == null
                ? jdbc.queryForObject("""
                        INSERT INTO restaurant(name,price_type,default_admission_type,default_seats)
                        VALUES (?,?,?,?) RETURNING *
                        """, DiningStore::restaurant, settings.name(), settings.price(), settings.admission(), settings.seats())
                : jdbc.queryForObject("""
                        UPDATE restaurant SET name=?,price_type=?,default_admission_type=?,default_seats=?,revision=revision+1
                        WHERE id=? RETURNING *
                        """, DiningStore::restaurant, settings.name(), settings.price(), settings.admission(), settings.seats(), id));
    }

    void versionRestaurant(UUID id, UUID actor) {
        jdbc.update("""
                INSERT INTO dining_restaurant_version(restaurant_id,revision,snapshot,changed_by)
                SELECT id,revision,to_jsonb(r),? FROM restaurant r WHERE id=?
                """, actor, id);
    }

    List<DiningSession> sessions(UUID restaurant, UUID voyage) {
        return jdbc.query("SELECT * FROM dining_session WHERE restaurant_id=? AND voyage_id=? ORDER BY starts_at",
                DiningSession::read, restaurant, voyage);
    }

    public Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }

    public List<DiningSession> windowSessions(UUID voyage, LocalDate first, LocalDate last, Instant now) {
        return jdbc.query("SELECT * FROM dining_session WHERE voyage_id=? AND session_date BETWEEN ? AND ? AND ends_at>?",
                DiningSession::read, voyage, first, last, Timestamp.from(now));
    }

    public List<DiningSession.PassengerView> passengerSessions(UUID voyage, LocalDate first, LocalDate last, Instant now) {
        return jdbc.query("""
                SELECT s.*, r.name AS restaurant_name, r.price_type, %s AS active_places
                FROM dining_session s JOIN restaurant r ON r.id=s.restaurant_id
                WHERE s.voyage_id=? AND s.session_date BETWEEN ? AND ? AND s.ends_at>?
                ORDER BY lower(r.name),r.id,s.starts_at
                """.formatted(ACTIVE_PLACES), (rs, row) -> {
                    var session = DiningSession.read(rs, row);
                    return session.passengerView(rs.getString("restaurant_name"), rs.getString("price_type"),
                            session.settings().seats() - rs.getInt("active_places"), now);
                }, voyage, first, last, now.atOffset(ZoneOffset.UTC));
    }

    public int activePlaces(UUID session) {
        return jdbc.queryForObject("SELECT " + ACTIVE_PLACES + " FROM (SELECT ?::uuid AS id) s", Integer.class, session);
    }

    public DiningSession session(UUID id) {
        return jdbc.queryForObject("SELECT * FROM dining_session WHERE id=?", DiningSession::read, id);
    }

    boolean hadReservations(UUID session) {
        return jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM dining_reservation WHERE session_id=?)", Boolean.class, session);
    }

    DiningSession.View view(DiningSession session, Schedule voyage, Instant now) {
        return session.view(voyage, now, activePlaces(session.id()), hadReservations(session.id()));
    }

    public Optional<DiningSession> lockSession(UUID id) {
        return jdbc.query("SELECT * FROM dining_session WHERE id=? FOR UPDATE", DiningSession::read, id).stream().findFirst();
    }

    Optional<Settings> overlappingSession(UUID restaurant, Instant start, Instant end) {
        return jdbc.query("""
                SELECT * FROM dining_session WHERE restaurant_id=?
                  AND tstzrange(starts_at, ends_at, '[)') && tstzrange(?, ?, '[)')
                ORDER BY starts_at LIMIT 1
                """, DiningSession::read, restaurant, start.atOffset(ZoneOffset.UTC), end.atOffset(ZoneOffset.UTC))
                .stream().findFirst().map(DiningSession::settings);
    }

    DiningSession createSession(UUID restaurant, UUID voyage, String timezone, Settings settings, long revision) {
        return translate("23P01", "SESSION_OVERLAP", "Choose a time that does not overlap another session.", () ->
                jdbc.queryForObject("""
                        INSERT INTO dining_session(restaurant_id,voyage_id,timezone,session_date,meal_period,local_start,local_end,
                            seats,admission_type,booking_opens_local,booking_closes_local,revision)
                        VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING *
                        """, DiningSession::read, restaurant, voyage, timezone, settings.date(), settings.mealPeriod(),
                        settings.start(), settings.end(), settings.seats(), settings.admission(), settings.opens(), settings.closes(), revision));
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

    void versionSession(UUID id, long revision, UUID actor, boolean deleted) {
        jdbc.update("""
                INSERT INTO dining_session_version(session_id,revision,snapshot,deleted,changed_by)
                SELECT id,?::bigint,to_jsonb(s) || jsonb_build_object('revision',?::bigint),?,?
                FROM dining_session s WHERE id=?
                """, revision, revision, deleted, actor, id);
    }

    void deleteSession(UUID id) {
        jdbc.update("DELETE FROM dining_session WHERE id=?", id);
    }

    private static Restaurant restaurant(ResultSet rs, int row) throws SQLException {
        return new Restaurant(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("price_type"),
                rs.getString("default_admission_type"), rs.getInt("default_seats"), rs.getLong("revision"));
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
