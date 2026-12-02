package com.cruiseportal;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Verifies OpenAPI specs are disabled by default and return 404 under the demo profile (SEC-10). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"staff.demo-account-guard=off", "dining.files.malware-scan=off"})
@ActiveProfiles("demo")
class OpenApiDisabledTests {
    @LocalServerPort
    private int port;

    @Autowired
    private ObjectProvider<PortalOpenApi> openApi;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("SPRING_DATASOURCE_URL"));
        properties.add("spring.datasource.username", () -> System.getenv("SPRING_DATASOURCE_USERNAME"));
        properties.add("spring.datasource.password", () -> System.getenv("SPRING_DATASOURCE_PASSWORD"));
    }

    @Test
    void openApiEndpointsReturn404AndBeanIsNotCreatedWhenDisabled() throws Exception {
        assertThat(openApi.getIfAvailable()).isNull();
        var client = HttpClient.newHttpClient();
        for (String path : new String[] {"/api/v1/staff/openapi", "/api/v1/passenger/openapi"}) {
            var response = client.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                            .header("X-Forwarded-Proto", "https")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(path).isEqualTo(404);
            assertThat(response.body()).as(path).doesNotContain("openapi");
        }
    }
}
