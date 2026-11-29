package com.cruiseportal.passengerplans.itinerary;

import com.cruiseportal.SessionActivity;
import com.cruiseportal.dining.api.DiningPlans;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/passenger/me", produces = MediaType.APPLICATION_JSON_VALUE)
class PassengerPlansController {
    record ItineraryViewer(UUID passengerId, boolean adult) {}
    record ItineraryPerson(UUID passengerId, String givenName, String surname, boolean minor) {}
    record ItineraryAttendee(UUID passengerId, String givenName, String surname, boolean minor, String status, String releasedAt) {}
    record ItineraryItem(UUID reservationId, String sessionDate, String mealPeriod, String localStart, String localEnd,
            String startsAt, String endsAt, String restaurantName, boolean ended, List<ItineraryAttendee> attendees,
            ItineraryPerson manager, boolean viewerManages) {}
    record ManagedReservationItem(UUID reservationId, String sessionDate, String mealPeriod, String localStart, String localEnd,
            String restaurantName, List<ItineraryAttendee> attendees, boolean viewerAttends) {}
    record PassengerPlansItineraryResponse(String today, ItineraryViewer viewer, List<ItineraryItem> items) {}
    record PassengerPlansManagedResponse(List<ManagedReservationItem> items) {}

    private final PassengerPlansService service;

    PassengerPlansController(PassengerPlansService service) {
        this.service = service;
    }

    @GetMapping("/itinerary")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    PassengerPlansItineraryResponse itinerary() {
        var itinerary = service.itinerary();
        return new PassengerPlansItineraryResponse(
                itinerary.today(),
                new ItineraryViewer(itinerary.viewer().passengerId(), itinerary.viewer().adult()),
                itinerary.items().stream().map(PassengerPlansController::item).toList());
    }

    @GetMapping("/managed-reservations")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    PassengerPlansManagedResponse managedReservations() {
        return new PassengerPlansManagedResponse(
                service.managedReservations().stream().map(PassengerPlansController::managedItem).toList());
    }

    private static ItineraryItem item(DiningPlans.ItineraryItem source) {
        return new ItineraryItem(
                source.reservationId(),
                source.sessionDate(),
                source.mealPeriod(),
                source.localStart(),
                source.localEnd(),
                source.startsAt(),
                source.endsAt(),
                source.restaurantName(),
                source.ended(),
                source.attendees().stream().map(PassengerPlansController::attendee).toList(),
                person(source.manager()),
                source.viewerManages());
    }

    private static ManagedReservationItem managedItem(DiningPlans.ManagedItem source) {
        return new ManagedReservationItem(
                source.reservationId(),
                source.sessionDate(),
                source.mealPeriod(),
                source.localStart(),
                source.localEnd(),
                source.restaurantName(),
                source.attendees().stream().map(PassengerPlansController::attendee).toList(),
                source.viewerAttends());
    }

    private static ItineraryAttendee attendee(DiningPlans.Attendee source) {
        return new ItineraryAttendee(source.passengerId(), source.givenName(), source.surname(), source.minor(),
                source.status(), source.releasedAt());
    }

    private static ItineraryPerson person(DiningPlans.Person source) {
        return new ItineraryPerson(source.passengerId(), source.givenName(), source.surname(), source.minor());
    }
}
