package com.cruiseportal.dining.menu;

import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.dining.window.PassengerDiningService;
import java.util.UUID;

/** Test adapter for package-private MenuQueryService. */
final class MenuQueries {
    private final MenuQueryService queries;

    private MenuQueries(MenuQueryService queries) {
        this.queries = queries;
    }

    static MenuQueries create(PassengerDiningService window, DiningSessionRepository sessions,
            MenuService menus, MenuFileService files) {
        return new MenuQueries(new MenuQueryService(window, sessions, menus, files));
    }

    UUID sessionMenuSessionId(UUID sessionId) {
        return queries.sessionMenu(sessionId).session().id();
    }

    byte[] menuFileBytes(UUID fileId) {
        return queries.menuFile(fileId).bytes();
    }
}
