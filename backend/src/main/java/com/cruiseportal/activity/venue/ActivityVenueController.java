package com.cruiseportal.activity.venue;

import com.cruiseportal.SessionActivity;
import com.cruiseportal.activity.venue.ActivityVenueRepository.ActivityVenue;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/staff/activity/venues", produces = MediaType.APPLICATION_JSON_VALUE)
class ActivityVenueController {
    record ActivityVenueResponse(UUID id, String name) {
        static ActivityVenueResponse from(ActivityVenue venue) {
            return new ActivityVenueResponse(venue.id(), venue.name());
        }
    }

    record ActivityVenueListResponse(List<ActivityVenueResponse> items) {}

    private final ActivityVenueService service;

    ActivityVenueController(ActivityVenueService service) {
        this.service = service;
    }

    @GetMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ActivityVenueListResponse list() {
        return new ActivityVenueListResponse(service.list().stream().map(ActivityVenueResponse::from).toList());
    }
}
