package com.cruiseportal.dining.menu;

import com.cruiseportal.dining.DiningMenus;
import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.MenuFiles;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.dining.window.PassengerDiningService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Passenger menu and authorized private menu-file reads within the active reservation window (D-01-D-02). */
@Service
class MenuQueryService {
    record SessionInfo(UUID id, String sessionDate, String mealPeriod, String localStart, String localEnd,
            String restaurantName) {}
    record Dish(String name, String description) {}
    record Section(String name, List<Dish> dishes) {}
    record MenuFile(UUID id, String detectedType, long sizeBytes, Integer pages) {}
    record EffectiveMenu(String name, List<String> notes, String format, List<Section> sections, MenuFile file,
            List<Section> everyDay) {}
    record SessionMenu(SessionInfo session, EffectiveMenu menu) {}
    record FileDownload(byte[] bytes, Map<String, String> headers) {}

    private final PassengerDiningService window;
    private final DiningSessionRepository sessions;
    private final DiningMenus menus;
    private final MenuFiles files;

    MenuQueryService(PassengerDiningService window, DiningSessionRepository sessions, DiningMenus menus, MenuFiles files) {
        this.window = window;
        this.sessions = sessions;
        this.menus = menus;
        this.files = files;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    SessionMenu sessionMenu(UUID sessionId) {
        var session = windowSessions().stream().filter(candidate -> candidate.id().equals(sessionId)).findFirst()
                .orElseThrow(() -> new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist."));
        return new SessionMenu(toSessionInfo(menus.sessionInfo(session, true)), toEffectiveMenu(menus.passengerMenu(session)));
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    FileDownload menuFile(UUID fileId) {
        boolean visible = windowSessions().stream().anyMatch(session -> {
            var menu = menus.passengerMenu(session);
            return menu != null && menu.get("file") instanceof Map<?, ?> file && fileId.equals(file.get("id"));
        });
        if (!visible) {
            throw new DiningProblem(404, "FILE_NOT_FOUND", "The file does not exist.");
        }
        var file = files.download(fileId);
        return new FileDownload(file.bytes(), file.headers());
    }

    private List<DiningSession> windowSessions() {
        var range = window.currentWindow();
        return sessions.windowSessions(range.voyageId(), range.first(), range.last(), range.now());
    }

    private static SessionInfo toSessionInfo(Map<String, Object> source) {
        return new SessionInfo(
                (UUID) source.get("id"),
                (String) source.get("sessionDate"),
                (String) source.get("mealPeriod"),
                (String) source.get("localStart"),
                (String) source.get("localEnd"),
                (String) source.get("restaurantName"));
    }

    @SuppressWarnings("unchecked")
    private static EffectiveMenu toEffectiveMenu(Map<String, Object> source) {
        if (source == null) {
            return null;
        }
        var notes = ((List<String>) source.get("notes"));
        var sections = toSections((List<Map<String, Object>>) source.get("sections"));
        var everyDay = toSections((List<Map<String, Object>>) source.get("everyDay"));
        var file = toFile((Map<String, Object>) source.get("file"));
        return new EffectiveMenu(
                (String) source.get("name"),
                notes,
                (String) source.get("format"),
                sections,
                file,
                everyDay);
    }

    @SuppressWarnings("unchecked")
    private static List<Section> toSections(List<Map<String, Object>> source) {
        return source.stream().map(section -> new Section(
                (String) section.get("name"),
                ((List<Map<String, Object>>) section.get("dishes")).stream()
                        .map(dish -> new Dish((String) dish.get("name"), (String) dish.get("description")))
                        .toList())).toList();
    }

    private static MenuFile toFile(Map<String, Object> source) {
        if (source == null) {
            return null;
        }
        Number pages = (Number) source.get("pages");
        return new MenuFile(
                (UUID) source.get("id"),
                (String) source.get("detectedType"),
                ((Number) source.get("sizeBytes")).longValue(),
                pages == null ? null : pages.intValue());
    }
}
