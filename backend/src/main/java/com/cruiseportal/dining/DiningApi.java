package com.cruiseportal.dining;

import com.cruiseportal.staffaccess.api.StaffRouteHandler;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Legacy staff dining route handler for dining menus until ARC-15 migrates menus to Spring MVC. */
@Component
class DiningApi implements StaffRouteHandler {
    private final DiningMenus menus;

    DiningApi(DiningMenus menus) {
        this.menus = menus;
    }

    @Override
    public String prefix() {
        return "/dining";
    }

    @Override
    public Response authorizeUpload(String path, UUID requestId) {
        try {
            menus.authorizedRestaurant("POST", path, requestId);
            return new Response(204, null);
        } catch (DiningProblem problem) {
            return problem.response(requestId);
        }
    }

    @Override
    public String stageUpload(String path, Map<String, String> input) {
        return menus.stageUpload(input);
    }

    @Override
    public Response handle(String method, String path, Map<String, String> input, UUID requestId) {
        try {
            if (menus.supports(path)) {
                return menus.handle(method, path, input, requestId);
            }
            throw DiningProblem.field("path");
        } catch (DiningProblem problem) {
            return problem.response(requestId);
        }
    }
}
