package com.cruiseportal.passengerplans;

import com.cruiseportal.dining.api.DiningPlans;
import com.cruiseportal.passenger.api.PassengerAccess;
import com.cruiseportal.passenger.api.PassengerRouteHandler;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
class PassengerPlansApi implements PassengerRouteHandler {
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
        return "/me/managed-reservations".equals(path);
    }

    @Override
    public Response handle(String method, String path, String body, UUID requestId) {
        if (!"GET".equals(method) || !supports(path)) {
            throw new IllegalArgumentException("Unknown passenger plans route");
        }
        UUID id = passengers.currentPassengerId().orElseThrow();
        var viewer = passengers.eligibility(List.of(id)).getFirst();
        return new Response(200, Map.of("items", viewer.adult() ? dining.managed(id) : List.of()));
    }
}
