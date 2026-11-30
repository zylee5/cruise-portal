package com.cruiseportal.dining.menu;

import com.cruiseportal.SessionActivity;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(value = "/api/v1/passenger/dining", produces = MediaType.APPLICATION_JSON_VALUE)
class PassengerMenuController {
    record PassengerMenuSession(UUID id, String sessionDate, String mealPeriod, String localStart, String localEnd, String restaurantName) {}
    record PassengerMenuDish(String name, String description) {}
    record PassengerMenuSection(String name, List<PassengerMenuDish> dishes) {}
    record PassengerMenuFile(UUID id, String detectedType, long sizeBytes, Integer pages) {}
    record PassengerMenu(String name, List<String> notes, String format, List<PassengerMenuSection> sections, PassengerMenuFile file, List<PassengerMenuSection> everyDay) {}
    record MenuSessionResponse(PassengerMenuSession session, PassengerMenu menu) {}

    private final MenuQueryService queries;

    PassengerMenuController(MenuQueryService queries) {
        this.queries = queries;
    }

    @GetMapping("/sessions/{sessionId}/menu")
    @SessionActivity(SessionActivity.Kind.RENEWS)
    MenuSessionResponse sessionMenu(@PathVariable UUID sessionId) {
        var result = queries.sessionMenu(sessionId);
        return new MenuSessionResponse(session(result.session()), menu(result.menu()));
    }

    @GetMapping(value = "/menu-files/{fileId}", produces = {
            MediaType.APPLICATION_PDF_VALUE, MediaType.IMAGE_PNG_VALUE, MediaType.IMAGE_JPEG_VALUE})
    @SessionActivity(SessionActivity.Kind.RENEWS)
    @Operation(summary = "Read an authorized private menu file",
            responses = @ApiResponse(responseCode = "200", description = "Private menu file with safe response headers",
                    content = {
                            @Content(mediaType = MediaType.APPLICATION_PDF_VALUE, schema = @Schema(type = "string", format = "binary")),
                            @Content(mediaType = MediaType.IMAGE_PNG_VALUE, schema = @Schema(type = "string", format = "binary")),
                            @Content(mediaType = MediaType.IMAGE_JPEG_VALUE, schema = @Schema(type = "string", format = "binary"))
                    }))
    ResponseEntity<byte[]> menuFile(@PathVariable UUID fileId) {
        var file = queries.menuFile(fileId);
        var headers = new HttpHeaders();
        file.headers().forEach(headers::set);
        return ResponseEntity.ok().headers(headers).body(file.bytes());
    }

    private static PassengerMenuSession session(MenuQueryService.SessionInfo source) {
        return new PassengerMenuSession(source.id(), source.sessionDate(), source.mealPeriod(), source.localStart(),
                source.localEnd(), source.restaurantName());
    }

    private static PassengerMenu menu(MenuQueryService.PassengerEffectiveMenu source) {
        if (source == null) {
            return null;
        }
        return new PassengerMenu(
                source.name(),
                source.notes(),
                source.format(),
                sections(source.sections()),
                source.file() == null ? null : new PassengerMenuFile(
                        source.file().id(), source.file().detectedType(), source.file().sizeBytes(), source.file().pages()),
                sections(source.everyDay()));
    }

    private static List<PassengerMenuSection> sections(List<MenuQueryService.Section> source) {
        return source.stream().map(section -> new PassengerMenuSection(
                section.name(),
                section.dishes().stream().map(dish -> new PassengerMenuDish(dish.name(), dish.description())).toList())).toList();
    }
}
