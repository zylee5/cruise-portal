package com.cruiseportal.staffaccess.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.SessionActivity;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest
class StaffPortalRouteTests {
    private static final String PREFIX = "/api/v1/staff";

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private StaffSessions sessions;

    @Test
    void defaultStaffLockWaitTimeoutIsBounded() {
        assertThat(sessions.lockWaitTimeoutMs()).isEqualTo(5000L);
    }

    @Test
    void staffLegacyAndMvcRoutesAreDisjointCompleteAndDeclareActivity() {
        Set<String> legacy = StaffApiRoutes.legacyRoutes().stream()
                .map(route -> route.method() + " " + PREFIX + route.path())
                .collect(Collectors.toCollection(LinkedHashSet::new));

        Map<String, SessionActivity.Kind> mvc = new LinkedHashMap<>();
        mappings.getHandlerMethods().forEach((info, method) -> {
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith(PREFIX + "/")) {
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
                    String route = httpMethod.name() + " " + pattern;
                    assertThat(mvc.put(route, activity.value())).as("Duplicate MVC mapping %s", route).isNull();
                }
            }
        });

        Map<String, SessionActivity.Kind> expectedMvc = new LinkedHashMap<>();
        for (String route : java.util.List.of(
                "POST /api/v1/staff/auth/password",
                "GET /api/v1/staff/accounts",
                "POST /api/v1/staff/accounts",
                "POST /api/v1/staff/accounts/search",
                "GET /api/v1/staff/accounts/{staffId}",
                "GET /api/v1/staff/accounts/{staffId}/identity-history",
                "PUT /api/v1/staff/accounts/{staffId}/identity",
                "POST /api/v1/staff/accounts/{staffId}/status",
                "POST /api/v1/staff/accounts/{staffId}/recovery",
                "GET /api/v1/staff/roles",
                "POST /api/v1/staff/roles",
                "POST /api/v1/staff/roles/{roleId}/preview",
                "PUT /api/v1/staff/roles/{roleId}",
                "POST /api/v1/staff/roles/{roleId}/delete",
                "GET /api/v1/staff/accounts/{staffId}/assignments",
                "PUT /api/v1/staff/accounts/{staffId}/assignments",
                "PUT /api/v1/staff/accounts/{staffId}/assignments/{venueType}/{venueId}",
                "GET /api/v1/staff/dining/restaurants",
                "POST /api/v1/staff/dining/restaurants",
                "PUT /api/v1/staff/dining/restaurants/{restaurantId}",
                "GET /api/v1/staff/dining/voyages",
                "GET /api/v1/staff/dining/restaurants/{restaurantId}/sessions",
                "POST /api/v1/staff/dining/restaurants/{restaurantId}/sessions",
                "POST /api/v1/staff/dining/restaurants/{restaurantId}/sessions/batch-preview",
                "POST /api/v1/staff/dining/restaurants/{restaurantId}/sessions/batch",
                "PUT /api/v1/staff/dining/sessions/{sessionId}",
                "GET /api/v1/staff/dining/sessions/{sessionId}/reservations",
                "POST /api/v1/staff/dining/sessions/{sessionId}/delete",
                "GET /api/v1/staff/dining/sessions/{sessionId}/entry",
                "POST /api/v1/staff/dining/sessions/{sessionId}/entry/scan",
                "POST /api/v1/staff/dining/sessions/{sessionId}/entry/admit",
                "POST /api/v1/staff/dining/sessions/{sessionId}/entry/release",
                "GET /api/v1/staff/activity/venues",
                "GET /api/v1/staff/audit/events")) {
            expectedMvc.put(route, SessionActivity.Kind.RENEWS);
        }
        assertThat(mvc).containsExactlyInAnyOrderEntriesOf(expectedMvc);
        assertThat(legacy).doesNotContainAnyElementsOf(mvc.keySet());

        Set<String> union = new LinkedHashSet<>(legacy);
        union.addAll(mvc.keySet());
        Set<String> catalog = StaffApiRoutes.ROUTES.stream()
                .map(route -> route.method() + " " + PREFIX + route.path())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        assertThat(union).isEqualTo(catalog);
    }
}
