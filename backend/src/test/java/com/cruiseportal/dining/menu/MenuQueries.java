package com.cruiseportal.dining.menu;

import com.cruiseportal.dining.DiningMenus;
import com.cruiseportal.dining.MenuFiles;
import com.cruiseportal.dining.session.DiningSessionRepository;
import com.cruiseportal.dining.window.PassengerDiningService;
import java.util.UUID;

/** Test adapter for package-private MenuQueryService from tests in com.cruiseportal.dining. */
public final class MenuQueries {
    private final MenuQueryService queries;

    private MenuQueries(MenuQueryService queries) {
        this.queries = queries;
    }

    public static MenuQueries create(PassengerDiningService window, DiningSessionRepository sessions,
            DiningMenus menus, MenuFiles files) {
        return new MenuQueries(new MenuQueryService(window, sessions, menus, files));
    }

    public UUID sessionMenuSessionId(UUID sessionId) {
        return queries.sessionMenu(sessionId).session().id();
    }

    public byte[] menuFileBytes(UUID fileId) {
        return queries.menuFile(fileId).bytes();
    }
}
