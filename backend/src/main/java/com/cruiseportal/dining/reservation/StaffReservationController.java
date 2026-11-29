package com.cruiseportal.dining.reservation;

import com.cruiseportal.SessionActivity;
import com.cruiseportal.dining.session.DiningSession;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/staff/dining/sessions", produces = MediaType.APPLICATION_JSON_VALUE)
class StaffReservationController {
    record Session(UUID id, UUID restaurantId, UUID voyageId, String sessionDate, String mealPeriod, String localStart,
            String localEnd, String timezone, String startsAt, String endsAt, int seats, String admissionType,
            String bookingOpensLocal, String bookingClosesLocal, String effectiveBookingOpensLocal,
            String effectiveBookingClosesLocal, boolean editable, long revision, int activePlaces, boolean hadReservations) {}
    record Name(String givenName, String surname) {}
    record Attendee(String givenName, String surname, boolean minor) {}
    record Item(UUID id, Name createdBy, Name manager, List<Attendee> attendees, int seats) {}
    record ReservationSessionResponse(Session session, int activePlaces, int seatsLeft, List<Item> items) {}

    private final ReservationQueryService queries;

    StaffReservationController(ReservationQueryService queries) {
        this.queries = queries;
    }

    @GetMapping("/{sessionId}/reservations")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ReservationSessionResponse sessionReservations(@PathVariable UUID sessionId) {
        var result = queries.sessionReservations(sessionId);
        return new ReservationSessionResponse(
                session(result.session()),
                result.activePlaces(),
                result.seatsLeft(),
                result.items().stream().map(StaffReservationController::item).toList());
    }

    private static Session session(DiningSession.View source) {
        return new Session(
                source.id(),
                source.restaurantId(),
                source.voyageId(),
                source.sessionDate(),
                source.mealPeriod(),
                source.localStart(),
                source.localEnd(),
                source.timezone(),
                source.startsAt(),
                source.endsAt(),
                source.seats(),
                source.admissionType(),
                source.bookingOpensLocal(),
                source.bookingClosesLocal(),
                source.effectiveBookingOpensLocal(),
                source.effectiveBookingClosesLocal(),
                source.editable(),
                source.revision(),
                source.activePlaces(),
                source.hadReservations());
    }

    private static Item item(ReservationQueryService.StaffReservation source) {
        return new Item(
                source.id(),
                new Name(source.createdBy().givenName(), source.createdBy().surname()),
                new Name(source.manager().givenName(), source.manager().surname()),
                source.attendees().stream().map(attendee -> new Attendee(
                        attendee.givenName(), attendee.surname(), attendee.minor())).toList(),
                source.seats());
    }
}
