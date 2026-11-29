package com.cruiseportal.passenger.profile;

import com.cruiseportal.SessionActivity;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/passenger/me", produces = MediaType.APPLICATION_JSON_VALUE)
class PassengerSummaryController {
    record PassengerSummaryResponse(String givenName, String surname, String bookingReference, String shipName,
            String voyageName, String startDate, String endDate, String shipTimezone, String cabinLabel) {}

    private final PassengerSummaryService service;

    PassengerSummaryController(PassengerSummaryService service) {
        this.service = service;
    }

    @GetMapping("/voyage")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    PassengerSummaryResponse voyage() {
        var summary = service.summary();
        return new PassengerSummaryResponse(
                summary.givenName(),
                summary.surname(),
                summary.bookingReference(),
                summary.shipName(),
                summary.voyageName(),
                summary.startDate(),
                summary.endDate(),
                summary.shipTimezone(),
                summary.cabinLabel());
    }
}
