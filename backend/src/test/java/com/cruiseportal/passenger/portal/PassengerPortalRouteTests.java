package com.cruiseportal.passenger.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.SessionActivity;
import com.cruiseportal.passenger.api.PassengerRouteHandler;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest
class PassengerPortalRouteTests {
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private ObjectProvider<PassengerRouteHandler> handlers;

    @Test
    void passengerLegacyAndMvcRoutesAreDisjointAndComplete() {
        Set<String> legacy = PassengerApi.Route.legacyRoutes().stream()
                .map(route -> route.method + " " + PassengerApi.PREFIX + route.path)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Set<String> mvc = new LinkedHashSet<>();
        mappings.getHandlerMethods().forEach((info, method) -> {
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith(PassengerApi.PREFIX + "/")) {
                    continue;
                }
                var activity = method.getMethodAnnotation(SessionActivity.class);
                assertThat(activity).as("Missing @SessionActivity on %s", method).isNotNull();
                // ARC-12.1: each route declares its formats, so a non-JSON Accept header gives 406 before the handler runs.
                var produces = info.getProducesCondition().getProducibleMediaTypes();
                assertThat(produces).as("Missing produces on %s", method).isNotEmpty();
                if (!pattern.endsWith("/menu-files/{fileId}")) {
                    assertThat(produces).as("Non-JSON produces on %s", method).containsExactly(MediaType.APPLICATION_JSON);
                }
                for (var httpMethod : info.getMethodsCondition().getMethods()) {
                    assertThat(mvc.add(httpMethod.name() + " " + pattern))
                            .as("Duplicate MVC mapping %s %s", httpMethod, pattern)
                            .isTrue();
                }
            }
        });

        assertThat(legacy).containsExactlyInAnyOrder(
                "GET /api/v1/passenger/auth/csrf",
                "POST /api/v1/passenger/auth/login",
                "GET /api/v1/passenger/auth/session",
                "POST /api/v1/passenger/auth/logout",
                "GET /api/v1/passenger/openapi");
        assertThat(mvc).containsExactlyInAnyOrder(
                "GET /api/v1/passenger/me/voyage",
                "GET /api/v1/passenger/me/itinerary",
                "GET /api/v1/passenger/me/managed-reservations",
                "GET /api/v1/passenger/dining/sessions",
                "GET /api/v1/passenger/dining/sessions/{sessionId}/menu",
                "GET /api/v1/passenger/dining/menu-files/{fileId}",
                "GET /api/v1/passenger/dining/group",
                "POST /api/v1/passenger/dining/reservations",
                "GET /api/v1/passenger/dining/reservations/{reservationId}",
                "POST /api/v1/passenger/dining/reservations/{reservationId}/transfer",
                "POST /api/v1/passenger/dining/reservations/{reservationId}/attendees",
                "POST /api/v1/passenger/dining/reservations/{reservationId}/attendees/{passengerId}/remove",
                "POST /api/v1/passenger/dining/reservations/{reservationId}/cancel");
        assertThat(legacy).doesNotContainAnyElementsOf(mvc);

        Set<String> union = new LinkedHashSet<>(legacy);
        union.addAll(mvc);
        Set<String> catalog = Arrays.stream(PassengerApi.Route.values())
                .map(route -> route.method + " " + PassengerApi.PREFIX + route.path)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        assertThat(union).isEqualTo(catalog);

        assertThat(handlers.stream().toList()).isEmpty();
    }
}
