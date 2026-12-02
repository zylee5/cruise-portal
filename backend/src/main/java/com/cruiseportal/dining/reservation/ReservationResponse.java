package com.cruiseportal.dining.reservation;

import com.cruiseportal.dining.session.DiningSession;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.UUID;

/** HTTP response record for passenger reservation views. Public within the dining module for DiningExceptionHandler. */
public record ReservationResponse(
        UUID id,
        String status,
        long revision,
        Session session,
        Person createdBy,
        Person manager,
        List<Attendee> attendees,
        Viewer viewer,
        String addUntilLocal,
        String changeUntilLocal,
        @JsonInclude(JsonInclude.Include.NON_NULL) LeavePreview leavePreview) {

    public record Mine(UUID reservationId, boolean manager, boolean attending, List<String> attendeeNames, String managerGivenName) {}
    public record OwnConflict(String reason, String restaurantName, String mealPeriod, String localStart, String sessionDate) {}
    public record Session(UUID id, UUID restaurantId, String restaurantName, String priceType, String sessionDate,
            String mealPeriod, String localStart, String localEnd, String timezone, String startsAt, String endsAt,
            String admissionType, int seats, int seatsLeft, String bookingOpensLocal, String bookingClosesLocal,
            String availability, Mine mine, OwnConflict ownConflict) {}
    public record Person(UUID passengerId, String givenName, String surname) {}
    public record Attendee(UUID passengerId, String givenName, String surname, boolean minor, boolean canManage,
            String status, String releasedAt, boolean entered) {}
    public record Viewer(UUID passengerId, boolean manager, boolean attendee) {}
    public record LeavePreview(Person successor, boolean cancels, List<Person> losing) {}

    public static ReservationResponse from(ReservationQueryService.Reservation source) {
        if (source == null) {
            return null;
        }
        return new ReservationResponse(
                source.id(),
                source.status(),
                source.revision(),
                session(source.session()),
                person(source.createdBy()),
                person(source.manager()),
                source.attendees().stream().map(ReservationResponse::attendee).toList(),
                new Viewer(source.viewer().passengerId(), source.viewer().manager(), source.viewer().attendee()),
                source.addUntilLocal(),
                source.changeUntilLocal(),
                leavePreview(source.leavePreview()));
    }

    private static Session session(DiningSession.PassengerView source) {
        return new Session(
                source.id(),
                source.restaurantId(),
                source.restaurantName(),
                source.priceType(),
                source.sessionDate(),
                source.mealPeriod(),
                source.localStart(),
                source.localEnd(),
                source.timezone(),
                source.startsAt(),
                source.endsAt(),
                source.admissionType(),
                source.seats(),
                source.seatsLeft(),
                source.bookingOpensLocal(),
                source.bookingClosesLocal(),
                source.availability(),
                source.mine() == null ? null : new Mine(source.mine().reservationId(), source.mine().manager(),
                        source.mine().attending(), source.mine().attendeeNames(), source.mine().managerGivenName()),
                source.ownConflict() == null ? null : new OwnConflict(source.ownConflict().reason(),
                        source.ownConflict().restaurantName(), source.ownConflict().mealPeriod(),
                        source.ownConflict().localStart(), source.ownConflict().sessionDate()));
    }

    private static Person person(ReservationQueryService.Person source) {
        return source == null ? null : new Person(source.passengerId(), source.givenName(), source.surname());
    }

    private static Attendee attendee(ReservationQueryService.Attendee source) {
        return new Attendee(source.passengerId(), source.givenName(), source.surname(), source.minor(),
                source.canManage(), source.status(), source.releasedAt(), source.entered());
    }

    private static LeavePreview leavePreview(ReservationQueryService.LeavePreview source) {
        return source == null ? null : new LeavePreview(
                person(source.successor()),
                source.cancels(),
                source.losing().stream().map(ReservationResponse::person).toList());
    }
}
