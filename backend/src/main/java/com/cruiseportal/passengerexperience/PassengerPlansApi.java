package com.cruiseportal.passengerexperience;

import com.cruiseportal.dining.api.DiningPlans;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerRouteHandler;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class PassengerPlansApi implements PassengerRouteHandler {
    record Viewer(UUID passengerId, boolean adult) {}
    record Itinerary(String today, Viewer viewer, List<DiningPlans.ItineraryItem> items) {}

    private final PassengerAccess passengers;
    private final DiningPlans dining;

    PassengerPlansApi(PassengerAccess passengers, DiningPlans dining) {
        this.passengers = passengers;
        this.dining = dining;
    }

    @Override
    public String prefix() {
        return "/me";
    }

    @Override
    public boolean supports(String path) {
        return "/me/itinerary".equals(path) || "/me/managed-reservations".equals(path);
    }

    @Override
    public Response handle(String method, String path, String body, UUID requestId) {
        if (!"GET".equals(method) || !supports(path)) {
            throw new IllegalArgumentException("Unknown passenger plans route");
        }
        UUID id = passengers.currentPassengerId().orElseThrow();
        var viewer = passengers.eligibility(List.of(id)).getFirst();
        if ("/me/managed-reservations".equals(path)) {
            return new Response(200, Map.of("items", viewer.adult() ? dining.managed(id) : List.of()));
        }
        var itinerary = dining.itinerary(id);
        return new Response(200, new Itinerary(itinerary.today(), new Viewer(id, viewer.adult()), itinerary.items()));
    }
}
