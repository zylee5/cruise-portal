package com.cruiseportal.staffaccess.portal;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.PortalOpenApi;
import com.cruiseportal.SessionActivity;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
class StaffPortalRouteTests {
    private static final String PREFIX = "/api/v1/staff";

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Autowired
    private StaffSessions sessions;

    @Autowired
    private PortalOpenApi openApi;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void defaultStaffLockWaitTimeoutIsBounded() {
        assertThat(sessions.lockWaitTimeoutMs()).isEqualTo(5000L);
    }

    @Test
    void staffPortalAuthAndMvcRoutesAreDisjointCompleteAndCoveredByOpenApi() throws Exception {
        Set<String> adapterAuth = Arrays.stream(StaffApiFilter.AuthRoute.values())
                .map(route -> route.method + " " + PREFIX + route.path)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        assertThat(adapterAuth).containsExactlyInAnyOrder(
                "GET /api/v1/staff/auth/csrf",
                "POST /api/v1/staff/auth/login",
                "GET /api/v1/staff/auth/session",
                "POST /api/v1/staff/auth/logout",
                "GET /api/v1/staff/openapi");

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
        for (String route : List.of(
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
                "GET /api/v1/staff/roles/{roleId}/assignments",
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
                "GET /api/v1/staff/dining/restaurants/{restaurantId}/menus",
                "POST /api/v1/staff/dining/restaurants/{restaurantId}/menus",
                "GET /api/v1/staff/dining/menus/{menuId}",
                "PUT /api/v1/staff/dining/menus/{menuId}",
                "POST /api/v1/staff/dining/menus/{menuId}/delete",
                "POST /api/v1/staff/dining/menus/{menuId}/file",
                "POST /api/v1/staff/dining/restaurants/{restaurantId}/menu-files",
                "GET /api/v1/staff/dining/menu-files/{fileId}",
                "GET /api/v1/staff/dining/menu-files/{fileId}/status",
                "POST /api/v1/staff/dining/menu-files/{fileId}/cancel",
                "POST /api/v1/staff/dining/menu-files/{fileId}/dismiss",
                "GET /api/v1/staff/dining/restaurants/{restaurantId}/permanent-menu",
                "PUT /api/v1/staff/dining/restaurants/{restaurantId}/permanent-menu",
                "GET /api/v1/staff/dining/restaurants/{restaurantId}/menu-plan",
                "PUT /api/v1/staff/dining/restaurants/{restaurantId}/menu-plan/cells",
                "POST /api/v1/staff/dining/restaurants/{restaurantId}/menu-plan/cells/remove",
                "POST /api/v1/staff/dining/restaurants/{restaurantId}/menu-plan/rotation-preview",
                "POST /api/v1/staff/dining/restaurants/{restaurantId}/menu-plan/rotation",
                "GET /api/v1/staff/dining/sessions/{sessionId}/menu",
                "PUT /api/v1/staff/dining/sessions/{sessionId}/menu",
                "GET /api/v1/staff/dining/sessions/{sessionId}/entry",
                "POST /api/v1/staff/dining/sessions/{sessionId}/entry/scan",
                "POST /api/v1/staff/dining/sessions/{sessionId}/entry/admit",
                "POST /api/v1/staff/dining/sessions/{sessionId}/entry/release",
                "GET /api/v1/staff/activity/venues",
                "GET /api/v1/staff/audit/events")) {
            expectedMvc.put(route, SessionActivity.Kind.RENEWS);
        }
        assertThat(mvc).containsExactlyInAnyOrderEntriesOf(expectedMvc);
        assertThat(adapterAuth).doesNotContainAnyElementsOf(mvc.keySet());

        // ARC-16: generated OpenAPI covers every route except /openapi itself.
        var spec = mapper.readTree(openApi.staff(new MockHttpServletRequest("GET", PREFIX + "/openapi")));
        Set<String> documented = new LinkedHashSet<>();
        spec.path("paths").properties().forEach(pathEntry -> pathEntry.getValue().properties().forEach(opEntry -> {
            documented.add(opEntry.getKey().toUpperCase(Locale.ROOT) + " " + pathEntry.getKey());
        }));
        Set<String> expectedDocumented = new LinkedHashSet<>(mvc.keySet());
        adapterAuth.stream().filter(route -> !route.endsWith("/openapi")).forEach(expectedDocumented::add);
        assertThat(documented).isEqualTo(expectedDocumented);
    }
}
