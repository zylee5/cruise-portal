package com.cruiseportal;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.HeaderParameter;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springdoc.core.models.GroupedOpenApi;
import org.springdoc.webmvc.api.MultipleOpenApiWebMvcResource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Generates OpenAPI 3.1 descriptions from Spring MVC controllers via springdoc-openapi (TDD §5, Decision Q11),
 * adding the portal authentication routes that remain in the portal adapters (Exception X1).
 * Enabled only in local development and test configurations (SEC-10).
 */
@Configuration
@ConditionalOnProperty(name = "cruise.openapi.enabled", havingValue = "true")
public class PortalOpenApi {
    private static final String PASSENGER_PREFIX = "/api/v1/passenger";
    private static final String STAFF_PREFIX = "/api/v1/staff";

    private final ObjectProvider<MultipleOpenApiWebMvcResource> resource;
    private volatile byte[] passengerJson;
    private volatile byte[] staffJson;

    PortalOpenApi(ObjectProvider<MultipleOpenApiWebMvcResource> resource) {
        this.resource = resource;
    }

    public byte[] passenger(HttpServletRequest request) {
        byte[] cached = passengerJson;
        if (cached == null) {
            cached = resource.getObject().openapiJson(
                    request, PASSENGER_PREFIX + "/openapi", "passenger", Locale.getDefault());
            passengerJson = cached;
        }
        return cached;
    }

    public byte[] staff(HttpServletRequest request) {
        byte[] cached = staffJson;
        if (cached == null) {
            cached = resource.getObject().openapiJson(
                    request, STAFF_PREFIX + "/openapi", "staff", Locale.getDefault());
            staffJson = cached;
        }
        return cached;
    }

    @Bean
    GroupedOpenApi passengerOpenApi() {
        return GroupedOpenApi.builder()
                .group("passenger")
                .pathsToMatch(PASSENGER_PREFIX + "/**")
                .addOpenApiCustomizer(PortalOpenApi::customizePassenger)
                .build();
    }

    @Bean
    GroupedOpenApi staffOpenApi() {
        return GroupedOpenApi.builder()
                .group("staff")
                .pathsToMatch(STAFF_PREFIX + "/**")
                .addOpenApiCustomizer(PortalOpenApi::customizeStaff)
                .build();
    }

    private static void customizePassenger(OpenAPI openApi) {
        configureBase(openApi, "Cruise Portal Passenger API", "passengerSession", "PASSENGER_SESSION");
        enrichMvcOperations(openApi, "passengerSession");
        addPassengerAuthPaths(openApi);
        markRecordPropertiesRequired(openApi);
    }

    private static void customizeStaff(OpenAPI openApi) {
        configureBase(openApi, "Cruise Portal Staff API", "staffSession", "STAFF_SESSION");
        enrichMvcOperations(openApi, "staffSession");
        addStaffAuthPaths(openApi);
        markRecordPropertiesRequired(openApi);
    }

    private static void configureBase(OpenAPI openApi, String title, String schemeName, String cookieName) {
        openApi.setOpenapi("3.1.0");
        openApi.setInfo(new Info().title(title).version("v1"));
        // Relative server URL ensures local Swagger UI sends same-origin requests behind nginx.
        openApi.setServers(List.of(new Server().url("/")));
        Components components = openApi.getComponents();
        if (components == null) {
            components = new Components();
            openApi.setComponents(components);
        }
        components.addSecuritySchemes(schemeName, new SecurityScheme()
                .type(SecurityScheme.Type.APIKEY)
                .in(SecurityScheme.In.COOKIE)
                .name(cookieName));
    }

    private static void enrichMvcOperations(OpenAPI openApi, String schemeName) {
        if (openApi.getPaths() == null) {
            return;
        }
        openApi.getPaths().forEach((path, item) -> {
            item.readOperationsMap().forEach((method, operation) -> {
                operation.addSecurityItem(new SecurityRequirement().addList(schemeName));
                if (method == PathItem.HttpMethod.POST || method == PathItem.HttpMethod.PUT) {
                    prependCsrfHeader(operation);
                }
                ApiResponses responses = operation.getResponses();
                if (responses == null) {
                    responses = new ApiResponses();
                    operation.setResponses(responses);
                }
                responses.putIfAbsent("default", errorResponse());
            });
        });
    }

    private static void addPassengerAuthPaths(OpenAPI openApi) {
        var paths = openApi.getPaths();
        paths.addPathItem(PASSENGER_PREFIX + "/auth/csrf", new PathItem().get(new Operation()
                .summary("Get a session-backed CSRF token")
                .responses(new ApiResponses()
                        .addApiResponse("200", jsonResponse("Success", objectSchema(
                                Map.of("token", stringSchema(), "headerName", stringSchema()),
                                List.of("token", "headerName"))))
                        .addApiResponse("default", errorResponse()))));

        Schema<?> loginRequest = new Schema<>();
        loginRequest.addType("object");
        loginRequest.additionalProperties(false);
        loginRequest.addProperty("bookingReference", stringSchema().maxLength(64)
                .description("Letters, digits, and hyphens. Lower-case letters are accepted."));
        loginRequest.addProperty("pin", stringSchema().format("password").pattern("^[0-9]{6}$"));
        loginRequest.required(List.of("bookingReference", "pin"));
        Schema<?> givenName = objectSchema(Map.of("givenName", stringSchema()), List.of("givenName"));

        paths.addPathItem(PASSENGER_PREFIX + "/auth/login", new PathItem().post(new Operation()
                .summary("Sign in with a booking reference and PIN")
                .parameters(List.of(csrfParameter()))
                .requestBody(new RequestBody().required(true).content(jsonContent(loginRequest)))
                .responses(new ApiResponses()
                        .addApiResponse("200", jsonResponse("Success", givenName))
                        .addApiResponse("default", errorResponse()))));

        paths.addPathItem(PASSENGER_PREFIX + "/auth/session", new PathItem().get(new Operation()
                .summary("Get the given name of the signed-in passenger")
                .addSecurityItem(new SecurityRequirement().addList("passengerSession"))
                .responses(new ApiResponses()
                        .addApiResponse("200", jsonResponse("Success", givenName))
                        .addApiResponse("default", errorResponse()))));

        paths.addPathItem(PASSENGER_PREFIX + "/auth/logout", new PathItem().post(new Operation()
                .summary("End the current passenger session")
                .addSecurityItem(new SecurityRequirement().addList("passengerSession"))
                .parameters(List.of(csrfParameter()))
                .responses(new ApiResponses()
                        .addApiResponse("204", new ApiResponse().description("Success"))
                        .addApiResponse("default", errorResponse()))));
    }

    private static void addStaffAuthPaths(OpenAPI openApi) {
        var paths = openApi.getPaths();
        paths.addPathItem(STAFF_PREFIX + "/auth/csrf", new PathItem().get(new Operation()
                .summary("Get a session-backed CSRF token")
                .responses(new ApiResponses()
                        .addApiResponse("200", jsonResponse("Success", objectSchema(
                                Map.of("token", stringSchema(), "headerName", stringSchema()),
                                List.of("token", "headerName"))))
                        .addApiResponse("default", errorResponse()))));

        Schema<?> loginRequest = objectSchema(
                Map.of("staffId", stringSchema(), "password", stringSchema().format("password")),
                List.of("staffId", "password"));

        paths.addPathItem(STAFF_PREFIX + "/auth/login", new PathItem().post(new Operation()
                .summary("Authenticate staff")
                .parameters(List.of(csrfParameter()))
                .requestBody(new RequestBody().required(true).content(jsonContent(loginRequest)))
                .responses(new ApiResponses()
                        .addApiResponse("200", new ApiResponse().description("Success"))
                        .addApiResponse("default", errorResponse()))));

        paths.addPathItem(STAFF_PREFIX + "/auth/session", new PathItem().get(new Operation()
                .summary("Get current staff identity")
                .addSecurityItem(new SecurityRequirement().addList("staffSession"))
                .responses(new ApiResponses()
                        .addApiResponse("200", new ApiResponse().description("Success"))
                        .addApiResponse("default", errorResponse()))));

        paths.addPathItem(STAFF_PREFIX + "/auth/logout", new PathItem().post(new Operation()
                .summary("Revoke the current session")
                .addSecurityItem(new SecurityRequirement().addList("staffSession"))
                .parameters(List.of(csrfParameter()))
                .responses(new ApiResponses()
                        .addApiResponse("204", new ApiResponse().description("Success"))
                        .addApiResponse("default", errorResponse()))));
    }

    private static void prependCsrfHeader(Operation operation) {
        List<Parameter> existing = operation.getParameters();
        var updated = new ArrayList<Parameter>();
        updated.add(csrfParameter());
        if (existing != null) {
            for (Parameter parameter : existing) {
                if (!"X-CSRF-TOKEN".equals(parameter.getName())) {
                    updated.add(parameter);
                }
            }
        }
        operation.setParameters(updated);
    }

    private static Parameter csrfParameter() {
        return new HeaderParameter()
                .name("X-CSRF-TOKEN")
                .required(true)
                .schema(stringSchema());
    }

    private static ApiResponse errorResponse() {
        Schema<?> schema = objectSchema(
                Map.of("code", stringSchema(), "message", stringSchema(), "requestId", uuidSchema()),
                List.of("code", "message", "requestId"));
        return jsonResponse("JSON error: code, message, requestId", schema);
    }

    private static ApiResponse jsonResponse(String description, Schema<?> schema) {
        return new ApiResponse().description(description).content(jsonContent(schema));
    }

    private static Content jsonContent(Schema<?> schema) {
        return new Content().addMediaType("application/json", new MediaType().schema(schema));
    }

    private static Schema<?> stringSchema() {
        var schema = new Schema<>();
        schema.addType("string");
        return schema;
    }

    private static Schema<?> uuidSchema() {
        var schema = new Schema<>();
        schema.addType("string");
        schema.format("uuid");
        return schema;
    }

    @SuppressWarnings("rawtypes")
    private static Schema<?> objectSchema(Map<String, Schema> properties, List<String> required) {
        var schema = new Schema<>();
        schema.addType("object");
        var ordered = new LinkedHashMap<String, Schema>();
        ordered.putAll(properties);
        schema.setProperties(ordered);
        schema.setRequired(new ArrayList<>(required));
        return schema;
    }

    @SuppressWarnings("rawtypes")
    private static void markRecordPropertiesRequired(OpenAPI openApi) {
        if (openApi.getComponents() == null || openApi.getComponents().getSchemas() == null) {
            return;
        }
        for (var entry : openApi.getComponents().getSchemas().entrySet()) {
            String name = entry.getKey();
            Schema<?> schema = entry.getValue();
            if (schema == null || schema.getProperties() == null || schema.getProperties().isEmpty()
                    || name.endsWith("Request")) {
                continue;
            }
            if (schema.getRequired() == null || schema.getRequired().isEmpty()) {
                var required = new ArrayList<String>();
                for (Object key : schema.getProperties().keySet()) {
                    if (!"leavePreview".equals(key)) {
                        required.add(key.toString());
                    }
                }
                schema.setRequired(required);
            }
        }
    }
}
