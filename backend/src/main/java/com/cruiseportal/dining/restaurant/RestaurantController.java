package com.cruiseportal.dining.restaurant;

import com.cruiseportal.ApiError;
import com.cruiseportal.SessionActivity;
import com.cruiseportal.dining.DiningJson;
import com.cruiseportal.dining.restaurant.RestaurantRepository.Restaurant;
import com.cruiseportal.dining.restaurant.RestaurantService.ChangeRestaurant;
import com.cruiseportal.dining.restaurant.RestaurantService.CreateRestaurant;
import com.cruiseportal.dining.restaurant.RestaurantService.VisibleRestaurant;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.annotation.JsonDeserialize;

@RestController
@RequestMapping(value = "/api/v1/staff/dining/restaurants", produces = MediaType.APPLICATION_JSON_VALUE)
class RestaurantController {
    record CreateRestaurantRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictString.class) String name,
            @JsonDeserialize(using = DiningJson.StrictString.class) String priceType,
            @JsonDeserialize(using = DiningJson.StrictString.class) String defaultAdmissionType,
            @JsonDeserialize(using = DiningJson.StrictInt.class) Integer defaultSeats) {}

    record ChangeRestaurantRequest(
            @JsonDeserialize(using = DiningJson.StrictUuid.class) UUID mutationId,
            @JsonDeserialize(using = DiningJson.StrictLong.class) Long expectedRevision,
            @JsonDeserialize(using = DiningJson.StrictString.class) String name,
            @JsonDeserialize(using = DiningJson.StrictString.class) String priceType,
            @JsonDeserialize(using = DiningJson.StrictString.class) String defaultAdmissionType,
            @JsonDeserialize(using = DiningJson.StrictInt.class) Integer defaultSeats) {}

    record RestaurantItemResponse(UUID id, String name, String priceType, String defaultAdmissionType,
            int defaultSeats, long revision, boolean sessionsManage, boolean reservationsAccess,
            boolean menusManage, boolean attendanceScan) {}

    record RestaurantListResponse(List<RestaurantItemResponse> items) {}

    record RestaurantResponse(UUID id, String name, String priceType, String defaultAdmissionType,
            int defaultSeats, long revision) {}

    private final RestaurantService service;

    RestaurantController(RestaurantService service) {
        this.service = service;
    }

    @GetMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    RestaurantListResponse list() {
        return new RestaurantListResponse(service.list().stream().map(RestaurantController::item).toList());
    }

    @PostMapping
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ResponseEntity<RestaurantResponse> create(@RequestBody CreateRestaurantRequest request, HttpServletRequest http) {
        var result = service.create(new CreateRestaurant(
                request.mutationId(), request.name(), request.priceType(),
                request.defaultAdmissionType(), request.defaultSeats(), requestId(http)));
        return ResponseEntity.status(result.status()).body(restaurant(result.restaurant()));
    }

    @PutMapping("/{restaurantId}")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    ResponseEntity<RestaurantResponse> change(@PathVariable UUID restaurantId,
            @RequestBody ChangeRestaurantRequest request, HttpServletRequest http) {
        var result = service.change(new ChangeRestaurant(
                restaurantId, request.mutationId(), request.expectedRevision(), request.name(),
                request.priceType(), request.defaultAdmissionType(), request.defaultSeats(), requestId(http)));
        return ResponseEntity.status(result.status()).body(restaurant(result.restaurant()));
    }

    private static RestaurantItemResponse item(VisibleRestaurant source) {
        return new RestaurantItemResponse(source.id(), source.name(), source.priceType(),
                source.defaultAdmissionType(), source.defaultSeats(), source.revision(),
                source.sessionsManage(), source.reservationsAccess(), source.menusManage(), source.attendanceScan());
    }

    private static RestaurantResponse restaurant(Restaurant source) {
        return new RestaurantResponse(source.id(), source.name(), source.priceType(),
                source.defaultAdmissionType(), source.defaultSeats(), source.revision());
    }

    private static UUID requestId(HttpServletRequest request) {
        Object value = request.getAttribute(ApiError.REQUEST_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : UUID.randomUUID();
    }
}
