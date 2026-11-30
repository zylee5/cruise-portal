package com.cruiseportal.dining.menu;

import com.cruiseportal.dining.DiningProblem;
import com.cruiseportal.dining.menu.MenuContent.PublicSection;
import com.cruiseportal.dining.menu.MenuFileService.FileDownload;
import com.cruiseportal.dining.menu.MenuService.EffectiveMenu;
import com.cruiseportal.dining.menu.MenuService.PassengerSessionInfo;
import com.cruiseportal.dining.session.DiningSession;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.dining.window.PassengerDiningService;
import java.util.List;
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

    record PassengerEffectiveMenu(String name, List<String> notes, String format, List<Section> sections,
            MenuFile file, List<Section> everyDay) {}

    record SessionMenu(SessionInfo session, PassengerEffectiveMenu menu) {}

    private final PassengerDiningService window;
    private final DiningSessionRepository sessions;
    private final MenuService menus;
    private final MenuFileService files;

    MenuQueryService(PassengerDiningService window, DiningSessionRepository sessions,
            MenuService menus, MenuFileService files) {
        this.window = window;
        this.sessions = sessions;
        this.menus = menus;
        this.files = files;
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    SessionMenu sessionMenu(UUID sessionId) {
        var session = windowSessions().stream().filter(candidate -> candidate.id().equals(sessionId)).findFirst()
                .orElseThrow(() -> new DiningProblem(404, "SESSION_NOT_FOUND", "The session does not exist."));
        return new SessionMenu(toSessionInfo(menus.passengerSessionInfo(session)),
                toEffectiveMenu(menus.effectivePassengerMenu(session)));
    }

    @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = {DiningProblem.class, AccessDeniedException.class})
    FileDownload menuFile(UUID fileId) {
        boolean visible = windowSessions().stream().anyMatch(session -> {
            var menu = menus.effectivePassengerMenu(session);
            return menu != null && menu.file() != null && fileId.equals(menu.file().id());
        });
        if (!visible) {
            throw new DiningProblem(404, "FILE_NOT_FOUND", "The file does not exist.");
        }
        return files.downloadForPassenger(fileId);
    }

    private List<DiningSession> windowSessions() {
        var range = window.currentWindow();
        return sessions.windowSessions(range.voyageId(), range.first(), range.last(), range.now());
    }

    private static SessionInfo toSessionInfo(PassengerSessionInfo source) {
        return new SessionInfo(source.id(), source.sessionDate(), source.mealPeriod(), source.localStart(),
                source.localEnd(), source.restaurantName());
    }

    private static PassengerEffectiveMenu toEffectiveMenu(EffectiveMenu source) {
        if (source == null) {
            return null;
        }
        return new PassengerEffectiveMenu(
                source.name(),
                source.notes(),
                source.format(),
                toSections(source.sections()),
                source.file() == null ? null : new MenuFile(source.file().id(), source.file().detectedType(),
                        source.file().sizeBytes(), source.file().pages()),
                toSections(source.everyDay()));
    }

    private static List<Section> toSections(List<PublicSection> source) {
        return source.stream().map(section -> new Section(
                section.name(),
                section.dishes().stream().map(dish -> new Dish(dish.name(), dish.description())).toList())).toList();
    }
}
