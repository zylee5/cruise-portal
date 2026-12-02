package com.cruiseportal.dining.reservation;

import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.api.DiningPlans;
import com.cruiseportal.dining.reservation.ReservationRepository.AttendeeRow;
import com.cruiseportal.dining.reservation.ReservationRepository.EntryPlace;
import com.cruiseportal.dining.reservation.ReservationRepository.Header;
import com.cruiseportal.dining.reservation.ReservationRepository.Place;
import com.cruiseportal.dining.reservation.ReservationRepository.Snapshot;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerAccess.Eligibility;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueRef;
import com.cruiseportal.staffaccess.api.StaffAccess.VenueType;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Passenger and staff reservation reads, and the dining limit rules that writes share.
 * Each read uses a fixed number of queries, independently of the window or reservation size (ARC-04).
 */
@Service
public class ReservationQueryService implements DiningPlans {
    public static final String RESERVATIONS_PERMISSION = "dining.reservations.access";

    public record Person(UUID passengerId, String givenName, String surname) {
        static Person from(Eligibility person) {
            return new Person(person.passengerId(), person.givenName(), person.surname());
        }
    }
    public record Attendee(UUID passengerId, String givenName, String surname, boolean minor, boolean canManage,
            String status, String releasedAt, boolean entered) {}
    public record Viewer(UUID passengerId, boolean manager, boolean attendee) {}
    public record LeavePreview(Person successor, boolean cancels, List<Person> losing) {}
    public record Reservation(UUID id, String status, long revision, DiningSession.PassengerView session,
            Person createdBy, Person manager, List<Attendee> attendees, Viewer viewer,
            String addUntilLocal, String changeUntilLocal, LeavePreview leavePreview) {}
    public record Mine(UUID reservationId, boolean manager, boolean attending, List<String> attendeeNames, String managerGivenName) {}
    public record OwnConflict(String reason, String restaurantName, String mealPeriod, String localStart, String sessionDate) {}
    record Conflict(String restaurantName, String mealPeriod, String localStart, String sessionDate) {}
    record Limit(UUID passengerId, String reason, Conflict conflict) {}
    public record Name(String givenName, String surname) {}
    public record StaffAttendee(String givenName, String surname, boolean minor) {}
    public record StaffReservation(UUID id, Name createdBy, Name manager, List<StaffAttendee> attendees, int seats) {}
    public record SessionReservations(DiningSession.View session, int activePlaces, int seatsLeft, List<StaffReservation> items) {}

    /** The session that a dining limit check compares with the passenger's other places. */
    record Target(UUID id, UUID voyageId, Instant startsAt, Instant endsAt, LocalDate date, String mealPeriod, boolean complimentary) {
        static Target of(DiningSession session, String priceType) {
            return new Target(session.id(), session.voyageId(), session.startsAt(), session.endsAt(), session.settings().date(),
                    session.settings().mealPeriod(), "COMPLIMENTARY".equals(priceType));
        }

        static Target of(DiningSession.PassengerView view, UUID voyage) {
            return new Target(view.id(), voyage, Instant.parse(view.startsAt()), Instant.parse(view.endsAt()),
                    LocalDate.parse(view.sessionDate()), view.mealPeriod(), "COMPLIMENTARY".equals(view.priceType()));
        }
    }

    private final ReservationRepository repository;
    private final DiningSessionRepository sessions;
    private final RestaurantRepository restaurants;
    private final PassengerAccess passengers;
    private final VoyageDirectory voyages;
    private final StaffAccess staff;

    ReservationQueryService(ReservationRepository repository, DiningSessionRepository sessions,
            RestaurantRepository restaurants, PassengerAccess passengers, VoyageDirectory voyages,
            StaffAccess staff) {
        this.repository = repository;
        this.sessions = sessions;
        this.restaurants = restaurants;
        this.passengers = passengers;
        this.voyages = voyages;
        this.staff = staff;
    }

    public Instant now() {
        return repository.now();
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    public Reservation read(UUID id) {
        return read(id, passengers.currentPassengerId().orElseThrow(), now());
    }

    public Reservation read(UUID id, UUID viewer, Instant now) {
        return reservation(repository.visibleHeader(id, viewer).orElseThrow(() -> missing("RESERVATION_NOT_FOUND")), viewer, now);
    }

    /** Adds the viewer's reservation and own dining conflict to each session of the passenger window. */
    public List<DiningSession.PassengerView> forViewer(List<DiningSession.PassengerView> views, UUID voyage, UUID viewer) {
        if (views.isEmpty()) {
            return List.of();
        }
        var targets = views.stream().map(view -> Target.of(view, voyage)).toList();
        var places = repository.activePlaces(List.of(viewer)).getOrDefault(viewer, List.of());
        var entries = repository.voyageEntries(List.of(viewer), voyage).getOrDefault(viewer, List.of());
        var mine = mine(viewer, views.stream().map(DiningSession.PassengerView::id).toList());
        var result = new ArrayList<DiningSession.PassengerView>();
        for (int index = 0; index < views.size(); index++) {
            var view = views.get(index);
            var conflict = limit(viewer, targets.get(index), places, entries);
            var own = conflict == null || "ALREADY_IN_SESSION".equals(conflict.reason()) ? null
                    : new OwnConflict(conflict.reason(), conflict.conflict().restaurantName(), conflict.conflict().mealPeriod(),
                            conflict.conflict().localStart(), conflict.conflict().sessionDate());
            result.add(view.forViewer(mine.get(view.id()), own));
        }
        return result;
    }

    DiningSession.PassengerView sessionView(DiningSession session, Instant now, UUID viewer) {
        var restaurant = restaurants.findById(session.restaurantId(), false).orElseThrow();
        var view = session.passengerView(restaurant.name(), restaurant.priceType(),
                session.settings().seats() - sessions.activePlaces(session.id()), now);
        return forViewer(List.of(view), session.voyageId(), viewer).getFirst();
    }

    boolean readable(Header header, UUID viewer) {
        return viewer.equals(header.manager()) || repository.attends(header, viewer);
    }

    Reservation reservation(Header header, UUID viewer, Instant now) {
        UUID id = header.id();
        var rows = repository.attendees(id);
        var active = rows.stream().map(AttendeeRow::passengerId).toList();
        var ids = new ArrayList<>(active);
        ids.add(header.creator());
        ids.add(header.manager());
        var people = people(ids);
        var attendees = rows.stream().map(row -> {
            var person = people.get(row.passengerId());
            return new Attendee(person.passengerId(), person.givenName(), person.surname(), !person.adult(),
                    person.adult() && person.eligible(), row.status(), row.releasedAt(), row.entered());
        }).toList();
        var session = sessions.session(header.session());
        var view = sessionView(session, now, viewer);
        return new Reservation(id, header.status(), header.revision(), view, Person.from(people.get(header.creator())),
                Person.from(people.get(header.manager())), attendees, new Viewer(viewer, viewer.equals(header.manager()), active.contains(viewer)),
                view.bookingClosesLocal(), session.settings().date().atTime(session.settings().start()).toString(),
                active.contains(viewer) ? leavePreview(header, viewer, active, people) : null);
    }

    /** Returns the dining limit of each passenger that conflicts with the target, in the order of the passengers. */
    List<Limit> limits(List<UUID> passengers, Target target) {
        var places = repository.activePlaces(passengers);
        var entries = repository.voyageEntries(passengers, target.voyageId());
        return passengers.stream().map(passenger -> limit(passenger, target, places.getOrDefault(passenger, List.of()),
                entries.getOrDefault(passenger, List.of()))).filter(Objects::nonNull).toList();
    }

    Map<UUID, Eligibility> people(List<UUID> ids) {
        var result = new LinkedHashMap<UUID, Eligibility>();
        for (var person : passengers.eligibility(ids)) {
            result.put(person.passengerId(), person);
        }
        return result;
    }

    @Override
    public Itinerary itinerary(UUID passengerId) {
        var viewer = passengers.eligibility(List.of(passengerId)).getFirst();
        var voyage = voyages.find(viewer.voyageId()).orElseThrow();
        Instant now = now();
        String today = now.atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate().toString();
        var rows = repository.itinerary(viewer.voyageId(), passengerId);
        var people = snapshotPeople(rows);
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
        var rows = repository.managed(viewer.voyageId(), passengerId, now());
        var people = snapshotPeople(rows);
        return rows.stream().map(row -> {
            var settings = row.session().settings();
            return new ManagedItem(row.id(), settings.date().toString(), settings.mealPeriod(), settings.start().toString(),
                    settings.end().toString(), row.restaurantName(), attendees(row, people), row.attendees().contains(passengerId));
        }).toList();
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    public SessionReservations sessionReservations(UUID sessionId) {
        var rows = repository.session(sessionId);
        if (rows.isEmpty()) {
            throw new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist.");
        }
        var session = rows.getFirst().session();
        staff.requireVenuePermission(new VenueRef(VenueType.RESTAURANT, session.restaurantId()), RESERVATIONS_PERMISSION);
        var people = snapshotPeople(rows);
        var items = rows.stream().filter(row -> row.id() != null).map(row -> new StaffReservation(row.id(),
                name(people.get(row.creator())), name(people.get(row.manager())), row.attendees().stream()
                        .filter(id -> "ACTIVE".equals(row.statuses().get(row.attendees().indexOf(id)))).map(people::get)
                        .map(person -> new StaffAttendee(person.givenName(), person.surname(), !person.adult())).toList(),
                Collections.frequency(row.statuses(), "ACTIVE"))).toList();
        int activePlaces = rows.getFirst().allocated();
        var voyage = voyages.find(session.voyageId()).orElseThrow();
        return new SessionReservations(session.view(voyage, now(), activePlaces, rows.getFirst().hadReservations()), activePlaces,
                Math.max(0, session.settings().seats() - activePlaces), items);
    }

    private Map<UUID, Mine> mine(UUID viewer, Collection<UUID> sessions) {
        var headers = repository.mine(viewer, sessions);
        if (headers.isEmpty()) {
            return Map.of();
        }
        var attendees = repository.attendeeIds(headers.values().stream().map(ReservationRepository.Mine::reservation).toList());
        var ids = new ArrayList<UUID>();
        headers.values().forEach(header -> {
            ids.addAll(attendees.getOrDefault(header.reservation(), List.of()));
            ids.add(header.manager());
        });
        var people = people(ids);
        var result = new LinkedHashMap<UUID, Mine>();
        headers.forEach((session, header) -> {
            var members = attendees.getOrDefault(header.reservation(), List.of());
            result.put(session, new Mine(header.reservation(), viewer.equals(header.manager()), members.contains(viewer),
                    members.stream().filter(id -> !id.equals(viewer)).map(id -> people.get(id).givenName()).toList(),
                    people.get(header.manager()).givenName()));
        });
        return result;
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

    /** Applies the dining limit rules in order: the same session, an overlap, then the complimentary meal limit. */
    private static Limit limit(UUID passenger, Target target, List<Place> places, List<EntryPlace> entries) {
        for (String reason : List.of("ALREADY_IN_SESSION", "OVERLAP", "MEAL_LIMIT")) {
            for (var place : places) {
                var other = place.session();
                boolean matches = switch (reason) {
                    case "ALREADY_IN_SESSION" -> target.id().equals(other.id());
                    case "OVERLAP" -> target.startsAt().isBefore(other.endsAt()) && other.startsAt().isBefore(target.endsAt());
                    default -> target.complimentary() && "COMPLIMENTARY".equals(place.priceType())
                            && target.date().equals(other.settings().date())
                            && target.mealPeriod().equals(other.settings().mealPeriod());
                };
                if (matches) {
                    return new Limit(passenger, reason, conflict(place.session(), place.restaurantName()));
                }
            }
            for (var entry : entries) {
                var other = entry.session();
                boolean matches = switch (reason) {
                    case "ALREADY_IN_SESSION" -> target.id().equals(other.id());
                    case "OVERLAP" -> target.startsAt().isBefore(other.endsAt()) && other.startsAt().isBefore(target.endsAt());
                    default -> target.complimentary()
                            && (entry.countsForMealLimit() || "COMPLIMENTARY".equals(entry.priceType()))
                            && target.date().equals(other.settings().date())
                            && target.mealPeriod().equals(other.settings().mealPeriod());
                };
                if (matches) {
                    return new Limit(passenger, reason, conflict(entry.session(), entry.restaurantName()));
                }
            }
        }
        return null;
    }

    private static Conflict conflict(DiningSession session, String restaurantName) {
        var settings = session.settings();
        return new Conflict(restaurantName, settings.mealPeriod(), settings.start().toString(), settings.date().toString());
    }

    private Map<UUID, Eligibility> snapshotPeople(List<Snapshot> rows) {
        var ids = new ArrayList<UUID>();
        for (var row : rows) {
            if (row.id() != null) {
                ids.add(row.creator());
                ids.add(row.manager());
                ids.addAll(row.attendees());
            }
        }
        return people(ids);
    }

    private static List<DiningPlans.Attendee> attendees(Snapshot row, Map<UUID, Eligibility> people) {
        return row.attendees().stream().map(id -> {
            var value = people.get(id);
            int index = row.attendees().indexOf(id);
            return new DiningPlans.Attendee(id, value.givenName(), value.surname(), !value.adult(), row.statuses().get(index),
                    row.releasedAt().get(index));
        }).toList();
    }

    private static DiningPlans.Person person(Eligibility person) {
        return new DiningPlans.Person(person.passengerId(), person.givenName(), person.surname(), !person.adult());
    }

    private static Name name(Eligibility person) {
        return new Name(person.givenName(), person.surname());
    }

    private static LocalDate itemDate(ItineraryItem item) {
        return LocalDate.parse(item.sessionDate());
    }

    static DiningProblem missing(String code) {
        return new DiningProblem(404, code, "The requested reservation or session is not available.");
    }
}
