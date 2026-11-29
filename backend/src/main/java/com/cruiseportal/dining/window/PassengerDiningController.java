package com.cruiseportal.dining.window;

import com.cruiseportal.SessionActivity;
import com.cruiseportal.dining.reservation.ReservationQueryService;
import com.cruiseportal.dining.session.DiningSession;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/passenger/dining", produces = MediaType.APPLICATION_JSON_VALUE)
class PassengerDiningController {
    record Mine(UUID reservationId, boolean manager, boolean attending, List<String> attendeeNames, String managerGivenName) {}
    record OwnConflict(String reason, String restaurantName, String mealPeriod, String localStart, String sessionDate) {}
    record SessionItem(UUID id, UUID restaurantId, String restaurantName, String priceType, String sessionDate,
            String mealPeriod, String localStart, String localEnd, String timezone, String startsAt, String endsAt,
            String admissionType, int seats, int seatsLeft, String bookingOpensLocal, String bookingClosesLocal,
            @Schema(allowableValues = {"WALK_IN_ONLY", "NOT_YET_OPEN", "CLOSED", "FULL", "OPEN"}) String availability,
            Mine mine, OwnConflict ownConflict) {}
    record DiningWindowViewer(UUID passengerId, boolean adult, boolean eligible) {}
    record PassengerDiningSessionsResponse(String timezone, String today, List<String> dates, List<SessionItem> items, DiningWindowViewer viewer) {}
    record GroupMember(UUID passengerId, String givenName, String surname, boolean minor, boolean onboard, boolean viewer) {}
    record PassengerDiningGroupResponse(List<GroupMember> items) {}

    private final PassengerDiningService service;

    PassengerDiningController(PassengerDiningService service) {
        this.service = service;
    }

    @GetMapping("/sessions")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    PassengerDiningSessionsResponse sessions() {
        var result = service.sessions();
        return new PassengerDiningSessionsResponse(
                result.timezone(),
                result.today(),
                result.dates(),
                result.items().stream().map(PassengerDiningController::sessionItem).toList(),
                new DiningWindowViewer(result.viewer().passengerId(), result.viewer().adult(), result.viewer().eligible()));
    }

    @GetMapping("/group")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    PassengerDiningGroupResponse group() {
        return new PassengerDiningGroupResponse(
                service.group().stream().map(member -> new GroupMember(
                        member.passengerId(), member.givenName(), member.surname(), member.minor(),
                        member.onboard(), member.viewer())).toList());
    }

    private static SessionItem sessionItem(DiningSession.PassengerView source) {
        return new SessionItem(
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
                mine(source.mine()),
                ownConflict(source.ownConflict()));
    }

    private static Mine mine(ReservationQueryService.Mine source) {
        return source == null ? null : new Mine(source.reservationId(), source.manager(), source.attending(),
                source.attendeeNames(), source.managerGivenName());
    }

    private static OwnConflict ownConflict(ReservationQueryService.OwnConflict source) {
        return source == null ? null : new OwnConflict(source.reason(), source.restaurantName(),
                source.mealPeriod(), source.localStart(), source.sessionDate());
    }
}
