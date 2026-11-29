package com.cruiseportal.dining.menu;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cruiseportal.dining.DiningProblem;
import java.util.HashSet;
import org.junit.jupiter.api.Test;

class MenuContentTests {
    @Test
    void contentLimitsCountCodePointsAndRejectDuplicateIdsAndChanges() {
        assertThat(MenuContent.text(" 🍽 ", "name", 1, 1)).isEqualTo("🍽");
        assertThatThrownBy(() -> MenuContent.menuName("bad\nname")).isInstanceOf(DiningProblem.class);
        var ids = new HashSet<String>();
        String id = MenuContent.id(null, ids);
        assertThatThrownBy(() -> MenuContent.id(id, ids)).isInstanceOf(DiningProblem.class);
        assertThat(MenuContent.originalName("C:\\private\\bad\nname.pdf")).isEqualTo("badname.pdf");
    }
}
