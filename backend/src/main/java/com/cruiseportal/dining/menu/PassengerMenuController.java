package com.cruiseportal.dining.menu;

import com.cruiseportal.SessionActivity;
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
    record Session(UUID id, String sessionDate, String mealPeriod, String localStart, String localEnd, String restaurantName) {}
    record Dish(String name, String description) {}
    record Section(String name, List<Dish> dishes) {}
    record MenuFile(UUID id, String detectedType, long sizeBytes, Integer pages) {}
    record Menu(String name, List<String> notes, String format, List<Section> sections, MenuFile file, List<Section> everyDay) {}
    record MenuSessionResponse(Session session, Menu menu) {}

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
    ResponseEntity<byte[]> menuFile(@PathVariable UUID fileId) {
        var file = queries.menuFile(fileId);
        var headers = new HttpHeaders();
        file.headers().forEach(headers::set);
        return ResponseEntity.ok().headers(headers).body(file.bytes());
    }

    private static Session session(MenuQueryService.SessionInfo source) {
        return new Session(source.id(), source.sessionDate(), source.mealPeriod(), source.localStart(),
                source.localEnd(), source.restaurantName());
    }

    private static Menu menu(MenuQueryService.EffectiveMenu source) {
        if (source == null) {
            return null;
        }
        return new Menu(
                source.name(),
                source.notes(),
                source.format(),
                sections(source.sections()),
                source.file() == null ? null : new MenuFile(
                        source.file().id(), source.file().detectedType(), source.file().sizeBytes(), source.file().pages()),
                sections(source.everyDay()));
    }

    private static List<Section> sections(List<MenuQueryService.Section> source) {
        return source.stream().map(section -> new Section(
                section.name(),
                section.dishes().stream().map(dish -> new Dish(dish.name(), dish.description())).toList())).toList();
    }
}
