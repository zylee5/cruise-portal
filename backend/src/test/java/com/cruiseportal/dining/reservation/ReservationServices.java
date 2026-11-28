package com.cruiseportal.dining.reservation;

import com.cruiseportal.dining.DiningLocks;
import com.cruiseportal.dining.DiningSavepoint;
import com.cruiseportal.dining.DiningStore;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.staffaccess.api.StaffAccess;
import com.cruiseportal.voyage.api.VoyageDirectory;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Builds the reservation services for tests outside this package, with the production constructors. */
public final class ReservationServices {
    public record Services(ReservationCommands commands, ReservationViews views) {}

    private ReservationServices() {}

    public static Services create(JdbcTemplate jdbc, DiningStore store, DiningLocks locks, DiningSavepoint savepoint,
            PassengerAccess passengers, VoyageDirectory voyages, StaffAccess staff, ObjectMapper mapper) {
        var repository = new ReservationRepository(jdbc);
        var views = new ReservationViews(repository, store, passengers, voyages, staff);
        return new Services(new ReservationCommands(repository, views, store, locks, savepoint, passengers, mapper), views);
    }
}
