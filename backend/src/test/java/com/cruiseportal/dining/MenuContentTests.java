package com.cruiseportal.dining;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MenuContentTests {
    @Test
    void contentLimitsCountCodePointsAndRejectDuplicateIdsAndChanges() {
        var mapper = JsonMapper.builder().build();
        var request = mapper.createObjectNode().put("name", " 🍽 ");
        assertThat(MenuContent.text(request, "name", 1, 1)).isEqualTo("🍽");
        request.put("name", "bad\nname");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> MenuContent.menuName(request)).isInstanceOf(DiningProblem.class);
        var ids = new java.util.HashSet<String>();
        String id = MenuContent.id(mapper.createObjectNode(), ids);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> MenuContent.id(mapper.createObjectNode().put("id", id), ids)).isInstanceOf(DiningProblem.class);
        assertThat(MenuFiles.originalName("C:\\private\\bad\nname.pdf")).isEqualTo("badname.pdf");
    }
}
