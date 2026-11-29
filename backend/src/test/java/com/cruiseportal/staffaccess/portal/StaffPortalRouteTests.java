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
                for (var httpMethod : info.getMethodsCondition().getMethods()) {
                    String route = httpMethod.name() + " " + pattern;
                    assertThat(mvc.put(route, activity.value())).as("Duplicate MVC mapping %s", route).isNull();
                }
            }
        });

        assertThat(mvc).containsExactlyEntriesOf(Map.of(
                "GET /api/v1/staff/dining/sessions/{sessionId}/reservations", SessionActivity.Kind.RENEWS));
        assertThat(legacy).doesNotContainAnyElementsOf(mvc.keySet());

        Set<String> union = new LinkedHashSet<>(legacy);
        union.addAll(mvc.keySet());
        Set<String> catalog = StaffApiRoutes.ROUTES.stream()
                .map(route -> route.method() + " " + PREFIX + route.path())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        assertThat(union).isEqualTo(catalog);
    }
}
