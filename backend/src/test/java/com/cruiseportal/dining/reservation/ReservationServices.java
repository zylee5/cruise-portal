package com.cruiseportal.dining.reservation;

import com.cruiseportal.dining.DiningLocks;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.reservation.ReservationCommandService.AddAttendees;
import com.cruiseportal.dining.reservation.ReservationCommandService.CancelReservation;
import com.cruiseportal.dining.reservation.ReservationCommandService.CreateReservation;
import com.cruiseportal.dining.reservation.ReservationCommandService.RemoveAttendee;
import com.cruiseportal.dining.reservation.ReservationCommandService.TransferReservation;
import com.cruiseportal.dining.reservation.ReservationQueryService.Reservation;
import com.cruiseportal.dining.restaurant.RestaurantRepository;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.voyage.api.VoyageDirectory;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Builds and invokes reservation services for tests outside this package, keeping ReservationCommandService package-private. */
public final class ReservationServices {
    public record Change(Reservation reservation) {}

    public static final class Commands {
        private final ReservationCommandService delegate;

        private Commands(ReservationCommandService delegate) {
            this.delegate = delegate;
        }

        public Reservation create(UUID mutationId, UUID sessionId, List<UUID> attendeeIds) {
            return delegate.create(new CreateReservation(mutationId, sessionId, attendeeIds));
        }

        public Reservation transfer(UUID reservationId, UUID mutationId, long expectedRevision, UUID newManagerId) {
            return delegate.transfer(new TransferReservation(reservationId, mutationId, expectedRevision, newManagerId));
        }

        public Change add(UUID reservationId, UUID mutationId, long expectedRevision, List<UUID> attendeeIds) {
            return new Change(delegate.add(new AddAttendees(reservationId, mutationId, expectedRevision, attendeeIds)).reservation());
        }

        public Change remove(UUID reservationId, UUID passengerId, UUID mutationId, long expectedRevision) {
            return new Change(delegate.remove(new RemoveAttendee(reservationId, passengerId, mutationId, expectedRevision)).reservation());
        }

        public Change cancel(UUID reservationId, UUID mutationId, long expectedRevision) {
            return new Change(delegate.cancel(new CancelReservation(reservationId, mutationId, expectedRevision)).reservation());
        }
    }

    public record Services(Commands commands, ReservationQueryService queries) {}

    private ReservationServices() {}

    public static Services create(JdbcTemplate jdbc, DiningSessionRepository sessions, RestaurantRepository restaurants,
            DiningLocks locks, DiningSavepoint savepoint, PassengerAccess passengers, VoyageDirectory voyages,
            StaffAccess staff, ObjectMapper mapper) {
        var repository = new ReservationRepository(jdbc);
        var queries = new ReservationQueryService(repository, sessions, restaurants, passengers, voyages, staff);
        var commands = new ReservationCommandService(repository, queries, sessions, locks, savepoint, passengers, mapper);
        return new Services(new Commands(commands), queries);
    }
}
