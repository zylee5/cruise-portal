package com.cruiseportal.passenger.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.PortalOpenApi;
import com.cruiseportal.SessionActivity;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
class PassengerPortalRouteTests {
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private PortalOpenApi openApi;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void passengerAuthAndMvcRoutesAreDisjointCompleteAndCoveredByOpenApi() throws Exception {
        Set<String> adapterAuth = Arrays.stream(PassengerApi.AuthRoute.values())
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

        assertThat(adapterAuth).containsExactlyInAnyOrder(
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
        assertThat(adapterAuth).doesNotContainAnyElementsOf(mvc);

        // ARC-16: generated OpenAPI covers every route except /openapi itself.
        var spec = mapper.readTree(openApi.passenger(new MockHttpServletRequest("GET", PassengerApi.PREFIX + "/openapi")));
        Set<String> documented = new LinkedHashSet<>();
        spec.path("paths").properties().forEach(pathEntry -> pathEntry.getValue().properties().forEach(opEntry -> {
            documented.add(opEntry.getKey().toUpperCase(Locale.ROOT) + " " + pathEntry.getKey());
        }));
        Set<String> expectedDocumented = new LinkedHashSet<>(mvc);
        adapterAuth.stream().filter(route -> !route.endsWith("/openapi")).forEach(expectedDocumented::add);
        assertThat(documented).isEqualTo(expectedDocumented);
    }
}
