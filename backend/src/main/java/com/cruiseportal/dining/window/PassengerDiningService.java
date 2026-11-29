package com.cruiseportal.dining.window;

import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Passenger dining window and booking-group reads (R-02, R-04). Public within the dining module only. */
@Service
public class PassengerDiningService {
    public record DateRange(UUID voyageId, String timezone, LocalDate today, LocalDate first, LocalDate last, Instant now) {}
    public record Viewer(UUID passengerId, boolean adult, boolean eligible) {}
    public record Sessions(String timezone, String today, List<String> dates, List<DiningSession.PassengerView> items, Viewer viewer) {}
    public record GroupMember(UUID passengerId, String givenName, String surname, boolean minor, boolean onboard, boolean viewer) {}

    private final PassengerAccess passengers;
    private final VoyageDirectory voyages;
    private final DiningSessionRepository sessions;
    private final ReservationQueryService reservations;

    public PassengerDiningService(PassengerAccess passengers, VoyageDirectory voyages, DiningSessionRepository sessions,
            ReservationQueryService reservations) {
        this.passengers = passengers;
        this.voyages = voyages;
        this.sessions = sessions;
        this.reservations = reservations;
    }

    /** Computes the passenger's active 3-day reservation window using the database clock and ship timezone. */
    public DateRange currentWindow() {
        var voyage = voyages.find(passengers.currentVoyageId().orElseThrow()).orElseThrow();
        Instant now = sessions.now();
        LocalDate today = now.atZone(ZoneId.of(voyage.shipTimezone())).toLocalDate();
        LocalDate first = today.isBefore(voyage.startDate()) ? voyage.startDate() : today;
        LocalDate last = today.plusDays(2).isAfter(voyage.endDate()) ? voyage.endDate() : today.plusDays(2);
        return new DateRange(voyage.id(), voyage.shipTimezone(), today, first, last, now);
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    public Sessions sessions() {
        var window = currentWindow();
        var dates = window.first().isAfter(window.last())
                ? List.<String>of()
                : window.first().datesUntil(window.last().plusDays(1)).map(Object::toString).toList();
        var viewer = passengers.eligibility(List.of(passengers.currentPassengerId().orElseThrow())).getFirst();
        var items = reservations.forViewer(
                sessions.passengerSessions(window.voyageId(), window.first(), window.last(), window.now()),
                window.voyageId(), viewer.passengerId());
        return new Sessions(window.timezone(), window.today().toString(), dates, items,
                new Viewer(viewer.passengerId(), viewer.adult(), viewer.eligible()));
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    public List<GroupMember> group() {
        UUID actorId = passengers.currentPassengerId().orElseThrow();
        var actor = passengers.eligibility(List.of(actorId)).getFirst();
        if (!actor.adult()) {
            throw new DiningProblem(403, "ADULT_REQUIRED", "An adult must read the booking group.");
        }
        return passengers.groupMembers(actor.bookingGroupId()).stream()
                .filter(member -> member.person().eligible())
                .map(member -> new GroupMember(
                        member.person().passengerId(),
                        member.person().givenName(),
                        member.person().surname(),
                        !member.person().adult(),
                        member.onboard(),
                        actorId.equals(member.person().passengerId())))
                .sorted(Comparator.comparing(GroupMember::viewer).reversed()
                        .thenComparing(GroupMember::givenName)
                        .thenComparing(GroupMember::surname))
                .toList();
    }
}
