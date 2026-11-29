package com.cruiseportal.staffaccess;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.SessionActivity;
import com.cruiseportal.staffaccess.portal.StaffMultipart;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootTest
@Transactional
class DiningMenuHttpTests extends StaffManagementTestSupport {
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    @Test
    void menuAndScanOnlyRolesDiscoverRestaurantsVoyagesAndSessionsWithoutWritePermission() {
        String admin = venueAdmin();
        for (String permission : List.of("dining.menus.manage", "dining.attendance.scan")) {
            String staff = permanent(false);
            String cookie = login(staff, PASSWORD);
            String restaurant = restaurant();
            assertThat(assign(admin, staff, restaurant, role(admin, permission).path("id").asString(), 0).status()).isEqualTo(200);
            var visible = read("/dining/restaurants", cookie).body().path("items");
            assertThat(visible.size()).isEqualTo(1);
            assertThat(visible.get(0).path("menusManage").asBoolean()).isEqualTo(permission.equals("dining.menus.manage"));
            assertThat(visible.get(0).path("attendanceScan").asBoolean()).isEqualTo(permission.equals("dining.attendance.scan"));
            assertThat(read("/dining/voyages", cookie).status()).isEqualTo(200);
            var voyage = voyage();
            assertThat(request("GET", "/dining/restaurants/" + restaurant + "/sessions", cookie, null, Map.of("voyageId", voyage)).status()).isEqualTo(200);
            assertThat(write("POST", "/dining/restaurants/" + restaurant + "/sessions", cookie, Map.of("mutationId", UUID.randomUUID())).status()).isEqualTo(403);
            int menuStatus = read("/dining/restaurants/" + restaurant + "/menus", cookie).status();
            assertThat(menuStatus).isEqualTo(permission.equals("dining.menus.manage") ? 200 : 403);
        }
    }

    @Test
    void everyMenuRouteChecksRestaurantPermissionAndRenewalCatalog() throws Exception {
        String cookie = login(permanent(false), PASSWORD);
        UUID restaurant = UUID.fromString(restaurant());
        UUID menu = jdbc.queryForObject("INSERT INTO dining_menu(restaurant_id,name,meal_period,format,content) VALUES (?,'File','LUNCH','FILE','{}') RETURNING id", UUID.class, restaurant);
        UUID voyage = voyage();
        UUID session = jdbc.queryForObject("""
                INSERT INTO dining_session(restaurant_id,voyage_id,session_date,meal_period,local_start,local_end,timezone,seats,admission_type)
                SELECT ?,id,start_date,'LUNCH','12:00','14:00',ship_timezone,100,'RESERVATION_ONLY' FROM voyage_voyage WHERE id=? RETURNING id
                """, UUID.class, restaurant, voyage);
        UUID file = jdbc.queryForObject("""
                INSERT INTO dining_menu_file(restaurant_id,menu_id,object_key,status,original_name,size_bytes,sha256,actor_staff_id)
                VALUES (?,?,uuidv7(),'CHECKING','file.pdf',1,sha256('test'::bytea),'STAFF-000001') RETURNING id
                """, UUID.class, restaurant, menu);
        var menuRoutes = new ArrayList<String[]>();
        mappings.getHandlerMethods().forEach((info, method) -> {
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith("/api/v1/staff/dining/")) {
                    continue;
                }
                String rel = pattern.substring("/api/v1/staff".length());
                if (rel.contains("/menus") || rel.contains("/menu-plan") || rel.contains("/menu-files")
                        || rel.contains("/permanent-menu") || rel.endsWith("/menu")) {
                    var activity = method.getMethodAnnotation(SessionActivity.class);
                    assertThat(activity).as(rel).isNotNull();
                    assertThat(activity.value()).as(rel).isEqualTo(SessionActivity.Kind.RENEWS);
                    for (var httpMethod : info.getMethodsCondition().getMethods()) {
                        menuRoutes.add(new String[] {httpMethod.name(), rel});
                    }
                }
            }
        });
        assertThat(menuRoutes).hasSize(20);
        for (var route : menuRoutes) {
            String method = route[0];
            String rel = route[1];
            String path = rel.replace("{restaurantId}", restaurant.toString()).replace("{menuId}", menu.toString())
                    .replace("{sessionId}", session.toString()).replace("{fileId}", file.toString());
            boolean fileUpload = rel.equals("/dining/menus/{menuId}/file")
                    || rel.equals("/dining/restaurants/{restaurantId}/menu-files");
            if (fileUpload) {
                var csrf = read("/auth/csrf", cookie).body().path("token").asString();
                assertThat(upload(path, cookie, csrf, true).getStatus()).isEqualTo(403);
                assertThat(upload(path, cookie, null, true).getContentAsString()).contains("CSRF_INVALID");
            } else {
                var result = method.equals("GET") ? request("GET", path, cookie, null, Map.of("voyageId", voyage))
                        : write(method, path, cookie, Map.of("mutationId", UUID.randomUUID()));
                assertThat(result.status()).as(rel).isEqualTo(403);
                assertThat(result.body().path("code").asString()).isEqualTo("ACCESS_DENIED");
            }
        }
    }

    @Test
    void multipartParserKeepsBytesAndBoundsDuplicateOrInvalidParts() {
        byte[] body = multipart(new byte[] {0, (byte) 255, 13, 10, 1});
        var parsed = StaffMultipart.parse("multipart/form-data; boundary=menu-boundary", body);
        assertThat(java.util.Base64.getDecoder().decode(parsed.get("file"))).containsExactly(0, 255, 13, 10, 1);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> StaffMultipart.parse("application/json", body)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named = "MENU_STORAGE_ENDPOINT", matches = ".+")
    void authorizedMultipartUploadUsesProtectedStorageAndReturnsTheCreatorName() throws Exception {
        String admin = venueAdmin();
        String staff = permanent(false);
        String cookie = login(staff, PASSWORD);
        String restaurant = restaurant();
        assertThat(assign(admin, staff, restaurant, role(admin, "dining.menus.manage").path("id").asString(), 0).status()).isEqualTo(200);
        // The file of a new menu uploads before the menu exists.
        String path = "/dining/restaurants/" + restaurant + "/menu-files";
        String csrf = read("/auth/csrf", cookie).body().path("token").asString();
        var uploaded = upload(path, cookie, csrf);
        assertThat(uploaded.getStatus()).as(uploaded.getContentAsString()).isEqualTo(202);
        var metadata = mapper.readTree(uploaded.getContentAsByteArray());
        assertThat(metadata.path("status").asString()).isEqualTo("CHECKING");
        assertThat(metadata.path("createdByName").asString()).startsWith("Fictional ");
        var tooLarge = performUpload(path, cookie, csrf, new byte[StaffMultipart.BODY_LIMIT + 1], false);
        assertThat(tooLarge.getStatus()).isEqualTo(413);
        assertThat(tooLarge.getContentAsString()).contains("FILE_TOO_LARGE");
    }

    private UUID voyage() {
        jdbc.update("INSERT INTO voyage_ship(name) VALUES ('Menu HTTP ship') ON CONFLICT(singleton) DO NOTHING");
        return jdbc.queryForObject("""
                INSERT INTO voyage_voyage(ship_id,name,start_date,end_date,status,ship_timezone)
                SELECT id,'Menu HTTP voyage',current_date+1,current_date+3,'PLANNED','UTC' FROM voyage_ship RETURNING id
                """, UUID.class);
    }

    private MockHttpServletResponse upload(String path, String cookie, String csrf) throws Exception {
        return upload(path, cookie, csrf, false);
    }

    private MockHttpServletResponse upload(String path, String cookie, String csrf, boolean forbidBody) throws Exception {
        return performUpload(path, cookie, csrf, multipart(new byte[] {1, 2, 3}), forbidBody);
    }

    private MockHttpServletResponse performUpload(String path, String cookie, String csrf, byte[] body, boolean forbidBody)
            throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(chain).build();
        return mvc.perform(servletContext -> {
            var request = new MockHttpServletRequest(servletContext, "POST", "/api/v1/staff" + path) {
                @Override
                public jakarta.servlet.ServletInputStream getInputStream() {
                    if (forbidBody) {
                        throw new AssertionError("Read a denied upload body");
                    }
                    return super.getInputStream();
                }
            };
            request.setSecure(true);
            request.setCookies(new jakarta.servlet.http.Cookie("STAFF_SESSION", cookie));
            if (csrf != null) {
                request.addHeader("X-CSRF-TOKEN", csrf);
            }
            request.setContentType("multipart/form-data; boundary=menu-boundary");
            request.setContent(body);
            return request;
        }).andReturn().getResponse();
    }

    private byte[] multipart(byte[] file) {
        var header = ("--menu-boundary\r\nContent-Disposition: form-data; name=\"mutationId\"\r\n\r\n" + UUID.randomUUID()
                + "\r\n--menu-boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"menu.png\"\r\nContent-Type: image/png\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1);
        var body = new java.io.ByteArrayOutputStream();
        body.writeBytes(header);
        body.writeBytes(file);
        body.writeBytes("\r\n--menu-boundary--\r\n".getBytes(StandardCharsets.US_ASCII));
        return body.toByteArray();
    }
}
