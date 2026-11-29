package com.cruiseportal.passenger.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.SessionActivity;
import com.cruiseportal.passenger.api.PassengerRouteHandler;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest
class PassengerPortalRouteTests {
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private List<PassengerRouteHandler> handlers;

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
                for (var httpMethod : info.getMethodsCondition().getMethods()) {
                    assertThat(mvc.add(httpMethod.name() + " " + pattern))
                            .as("Duplicate MVC mapping %s %s", httpMethod, pattern)
                            .isTrue();
                }
            }
        });

        assertThat(mvc).containsExactly("GET /api/v1/passenger/me/itinerary");
        assertThat(legacy).doesNotContainAnyElementsOf(mvc);

        Set<String> union = new LinkedHashSet<>(legacy);
        union.addAll(mvc);
        Set<String> catalog = Arrays.stream(PassengerApi.Route.values())
                .map(route -> route.method + " " + PassengerApi.PREFIX + route.path)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        assertThat(union).isEqualTo(catalog);

        assertThat(handlers).noneMatch(handler -> handler.supports("/me/itinerary"));
    }
}
