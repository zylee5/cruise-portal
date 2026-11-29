package com.cruiseportal.passengerplans.itinerary;

import com.cruiseportal.dining.api.DiningPlans;
import com.cruiseportal.passenger.api.PassengerAccess;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Composes passenger itinerary and managed-reservation views from source modules without copying records (TDD §2.2 X2, §7.3). */
@Service
class PassengerPlansService {
    record Viewer(UUID passengerId, boolean adult) {}
    record Itinerary(String today, Viewer viewer, List<DiningPlans.ItineraryItem> items) {}

    private final PassengerAccess passengers;
    private final DiningPlans dining;

    PassengerPlansService(PassengerAccess passengers, DiningPlans dining) {
        this.passengers = passengers;
        this.dining = dining;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = AccessDeniedException.class)
    Itinerary itinerary() {
        UUID id = passengers.currentPassengerId().orElseThrow();
        var viewer = passengers.eligibility(List.of(id)).getFirst();
        var itinerary = dining.itinerary(id);
        return new Itinerary(itinerary.today(), new Viewer(id, viewer.adult()), itinerary.items());
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = AccessDeniedException.class)
    List<DiningPlans.ManagedItem> managedReservations() {
        UUID id = passengers.currentPassengerId().orElseThrow();
        var viewer = passengers.eligibility(List.of(id)).getFirst();
        return viewer.adult() ? dining.managed(id) : List.of();
    }
}
