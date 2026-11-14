package com.cruiseportal.dining;

import com.cruiseportal.dining.api.DiningPlans;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerAccess.Eligibility;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class DiningReservationQueries implements DiningPlans {
    static final String RESERVATIONS_PERMISSION = "dining.reservations.access";
    record Name(String givenName, String surname) {}
    record StaffAttendee(String givenName, String surname, boolean minor) {}
    record StaffReservation(UUID id, Name createdBy, Name manager, List<StaffAttendee> attendees, int seats) {}
    record SessionReservations(DiningSession.View session, int activePlaces, int seatsLeft, List<StaffReservation> items) {}
    private record Snapshot(DiningSession session, String restaurantName, UUID id, UUID creator, UUID manager,
            List<UUID> attendees, List<String> statuses, List<String> releasedAt, int allocated, boolean hadReservations) {}

    private final JdbcTemplate jdbc;
    private final PassengerAccess passengers;
    private final VoyageDirectory voyages;
    private final StaffAccess staff;

    DiningReservationQueries(JdbcTemplate jdbc, PassengerAccess passengers, VoyageDirectory voyages, StaffAccess staff) {
        this.jdbc = jdbc;
        this.passengers = passengers;
        this.voyages = voyages;
        this.staff = staff;
    }

    @Override
    public Itinerary itinerary(UUID passengerId) {
        var viewer = passengers.eligibility(List.of(passengerId)).getFirst();
        var voyage = voyages.find(viewer.voyageId()).orElseThrow();
        Instant now = now();
        String today = now.atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate().toString();
        var rows = snapshots("s.voyage_id=? AND EXISTS (SELECT 1 FROM dining_reservation_attendee a "
                + "WHERE a.reservation_id=r.id AND a.passenger_id=? AND a.status IN ('ACTIVE','RELEASED'))", viewer.voyageId(), passengerId);
        var people = people(rows);
        var items = rows.stream().map(row -> {
            var session = row.session();
            var settings = session.settings();
            return new ItineraryItem(row.id(), settings.date().toString(), settings.mealPeriod(), settings.start().toString(),
                    settings.end().toString(), session.startsAt().toString(), session.endsAt().toString(), row.restaurantName(),
                    !now.isBefore(session.endsAt()), attendees(row, people), person(people.get(row.manager())),
                    passengerId.equals(row.manager()));
        }).sorted(Comparator.comparing(ItineraryItem::ended)
                .thenComparing(item -> item.ended() ? -itemDate(item).toEpochDay() : itemDate(item).toEpochDay())
                .thenComparing(ItineraryItem::localStart).thenComparing(ItineraryItem::reservationId)).toList();
        return new Itinerary(today, items);
    }

    @Override
    public List<ManagedItem> managed(UUID passengerId) {
        var viewer = passengers.eligibility(List.of(passengerId)).getFirst();
        if (!viewer.adult()) {
            return List.of();
        }
        var rows = snapshots("s.voyage_id=? AND r.manager_id=? AND s.ends_at>?", viewer.voyageId(), passengerId, Timestamp.from(now()));
        var people = people(rows);
        return rows.stream().map(row -> {
            var settings = row.session().settings();
            return new ManagedItem(row.id(), settings.date().toString(), settings.mealPeriod(), settings.start().toString(),
                    settings.end().toString(), row.restaurantName(), attendees(row, people), row.attendees().contains(passengerId));
        }).toList();
    }

    SessionReservations sessionReservations(UUID sessionId) {
        var rows = snapshots("s.id=?", sessionId);
        if (rows.isEmpty()) {
            throw new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist.");
        }
        var session = rows.getFirst().session();
        staff.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, session.restaurantId()), RESERVATIONS_PERMISSION);
        var people = people(rows);
        var items = rows.stream().filter(row -> row.id() != null).map(row -> new StaffReservation(row.id(),
                name(people.get(row.creator())), name(people.get(row.manager())), row.attendees().stream().filter(id -> "ACTIVE".equals(row.statuses().get(row.attendees().indexOf(id)))).map(people::get)
                        .map(person -> new StaffAttendee(person.givenName(), person.surname(), !person.adult())).toList(),
                java.util.Collections.frequency(row.statuses(), "ACTIVE"))).toList();
        int activePlaces = rows.getFirst().allocated();
        var voyage = voyages.find(session.voyageId()).orElseThrow();
        return new SessionReservations(session.view(voyage, now(), activePlaces, rows.getFirst().hadReservations()), activePlaces,
                Math.max(0, session.settings().seats() - activePlaces), items);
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
                        + (SELECT count(*) FROM dining_entry e WHERE e.session_id=s.id AND e.attendee_id IS NULL) AS allocated,
                    EXISTS(SELECT 1 FROM dining_reservation h WHERE h.session_id=s.id) AS had_reservations
                FROM dining_session s JOIN restaurant t ON t.id=s.restaurant_id
                LEFT JOIN dining_reservation r ON r.session_id=s.id AND r.status='ACTIVE'
                WHERE
                """ + where + " ORDER BY s.starts_at,s.id,r.created_at,r.id", (rs, index) -> new Snapshot(
                        DiningSession.read(rs, index), rs.getString("restaurant_name"), rs.getObject("reservation_id", UUID.class),
                        rs.getObject("created_by", UUID.class), rs.getObject("manager_id", UUID.class),
                        List.of((UUID[]) rs.getArray("attendee_ids").getArray()), List.of((String[]) rs.getArray("attendee_statuses").getArray()),
                        java.util.Arrays.asList((String[]) rs.getArray("release_times").getArray()), rs.getInt("allocated"), rs.getBoolean("had_reservations")), parameters);
    }

    private Map<UUID, Eligibility> people(List<Snapshot> rows) {
        var ids = new ArrayList<UUID>();
        for (var row : rows) {
            if (row.id() != null) {
                ids.add(row.creator());
                ids.add(row.manager());
                ids.addAll(row.attendees());
            }
        }
        return passengers.eligibility(ids).stream().collect(Collectors.toMap(Eligibility::passengerId, person -> person));
    }

    private static List<Attendee> attendees(Snapshot row, Map<UUID, Eligibility> people) {
        return row.attendees().stream().map(id -> {
            var value = people.get(id);
            int index = row.attendees().indexOf(id);
            return new Attendee(id, value.givenName(), value.surname(), !value.adult(), row.statuses().get(index), row.releasedAt().get(index));
        }).toList();
    }

    private static Person person(Eligibility person) {
        return new Person(person.passengerId(), person.givenName(), person.surname(), !person.adult());
    }

    private static Name name(Eligibility person) {
        return new Name(person.givenName(), person.surname());
    }

    private static java.time.LocalDate itemDate(ItineraryItem item) {
        return java.time.LocalDate.parse(item.sessionDate());
    }

    private Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", Timestamp.class).toInstant();
    }
}
