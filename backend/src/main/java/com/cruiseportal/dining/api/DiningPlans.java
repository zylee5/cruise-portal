package com.cruiseportal.dining.api;

import java.util.List;
import java.util.UUID;

/** Read-only dining data for passenger views. */
public interface DiningPlans {
    record Person(UUID passengerId, String givenName, String surname, boolean minor) {}
    record ItineraryItem(UUID reservationId, String sessionDate, String mealPeriod, String localStart, String localEnd,
            String startsAt, String endsAt, String restaurantName, boolean ended, List<Person> attendees,
            Person manager, boolean viewerManages) {}
    record Itinerary(String today, List<ItineraryItem> items) {}
    record ManagedItem(UUID reservationId, String sessionDate, String mealPeriod, String localStart, String localEnd,
            String restaurantName, List<Person> attendees, boolean viewerAttends) {}

    Itinerary itinerary(UUID passengerId);
    List<ManagedItem> managed(UUID passengerId);
}
