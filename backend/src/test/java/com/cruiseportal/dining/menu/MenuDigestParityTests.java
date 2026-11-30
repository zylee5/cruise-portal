package com.cruiseportal.dining.menu;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.dining.menu.MenuContent.ChangeInput;
import com.cruiseportal.dining.menu.MenuContent.DishInput;
import com.cruiseportal.dining.menu.MenuContent.SectionInput;
import com.cruiseportal.dining.menu.MenuPlanService.RemovePlanCellCommand;
import com.cruiseportal.dining.menu.MenuPlanService.RotationApplyCommand;
import com.cruiseportal.dining.menu.MenuPlanService.SetPlanCellCommand;
import com.cruiseportal.dining.menu.MenuService.ChangeMenuCommand;
import com.cruiseportal.dining.menu.MenuService.CreateMenuCommand;
import com.cruiseportal.dining.menu.MenuService.SavePermanentCommand;
import com.cruiseportal.dining.menu.MenuService.SaveSessionMenuCommand;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies on PostgreSQL that typed menu command digests match the pre-ARC-15 raw-JSON digests byte-for-byte
 * across all 11 menu write operations (TDD §2.2, ARC-06/ARC-15 parity decision).
 */
@SpringBootTest
class MenuDigestParityTests {
    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private MenuRepository repository;

    @Test
    void typedMenuWriteDigestsMatchPreArc15RawJsonDigestsOnPostgresql() {
        UUID mutationId = UUID.fromString("01960000-0000-7000-8000-000000000101");
        UUID restaurantId = UUID.fromString("01960000-0000-7000-8000-000000000102");
        UUID menuId = UUID.fromString("01960000-0000-7000-8000-000000000103");
        UUID voyageId = UUID.fromString("01960000-0000-7000-8000-000000000104");
        UUID sessionId = UUID.fromString("01960000-0000-7000-8000-000000000105");
        UUID dishId = UUID.fromString("01960000-0000-7000-8000-000000000106");
        UUID fileId = UUID.fromString("01960000-0000-7000-8000-000000000107");
        UUID requestId = UUID.fromString("01960000-0000-7000-8000-000000000108");

        // 1. Create dish menu.
        String createRaw = """
                {"mutationId":"%s","name":"Lunch","mealPeriod":"LUNCH","format":"DISHES","note":null,
                 "sections":[{"name":"Starters","dishes":[{"name":"Soup","description":"Fresh"}]}]}
                """.formatted(mutationId);
        var createCmd = new CreateMenuCommand(restaurantId, mutationId, "Lunch", "LUNCH", "DISHES",
                Optional.of(List.of(new SectionInput(null, "Starters", null,
                        List.of(new DishInput(null, "Soup", "Fresh"))))),
                null, Optional.empty(), requestId);
        assertThat(repository.jsonDigest(MenuService.createMenuDigestBody(createCmd)))
                .isEqualTo(legacyDigest(createRaw, null, null));

        // 2. Create file menu (sections omitted, note omitted).
        String createFileRaw = """
                {"mutationId":"%s","name":"PDF Menu","mealPeriod":"DINNER","format":"FILE","fileId":"%s"}
                """.formatted(mutationId, fileId);
        var createFileCmd = new CreateMenuCommand(restaurantId, mutationId, "PDF Menu", "DINNER", "FILE",
                null, Optional.of(fileId.toString()), null, requestId);
        assertThat(repository.jsonDigest(MenuService.createMenuDigestBody(createFileCmd)))
                .isEqualTo(legacyDigest(createFileRaw, null, null));

        // 3. Change menu.
        String changeRaw = """
                {"mutationId":"%s","expectedRevision":2,"name":"Updated","mealPeriod":"LUNCH",
                 "sections":[{"id":"%s","name":"Mains","dishes":[{"id":"%s","name":"Pasta","description":""}]}],
                 "note":"Chef note"}
                """.formatted(mutationId, menuId, dishId);
        var changeCmd = new ChangeMenuCommand(menuId, mutationId, 2L, "Updated", "LUNCH",
                Optional.of(List.of(new SectionInput(menuId.toString(), "Mains", null,
                        List.of(new DishInput(dishId.toString(), "Pasta", ""))))),
                null, Optional.of("Chef note"), requestId);
        assertThat(repository.jsonDigest(MenuService.changeMenuDigestBody(changeCmd)))
                .isEqualTo(legacyDigest(changeRaw, null, null));

        // 4. Delete menu.
        String deleteRaw = """
                {"mutationId":"%s","expectedRevision":3}
                """.formatted(mutationId);
        assertThat(repository.deleteMenuDigest(mutationId, 3L))
                .isEqualTo(legacyDigest(deleteRaw, null, null));

        // 5. Save permanent menu.
        String permanentRaw = """
                {"mutationId":"%s","expectedRevision":0,
                 "sections":[{"name":"Every evening","meals":["DINNER"],"dishes":[{"name":"Steak","description":"Grilled"}]}]}
                """.formatted(mutationId);
        var permanentCmd = new SavePermanentCommand(restaurantId, mutationId, 0L,
                List.of(new SectionInput(null, "Every evening", List.of("DINNER"),
                        List.of(new DishInput(null, "Steak", "Grilled")))),
                requestId);
        assertThat(repository.jsonDigest(MenuService.savePermanentDigestBody(permanentCmd)))
                .isEqualTo(legacyDigest(permanentRaw, null, null));

        // 6. Set plan cell (null expectedRevision).
        String setCellRaw = """
                {"mutationId":"%s","voyageId":"%s","date":"2026-12-01","mealPeriod":"LUNCH","menuId":"%s",
                 "note":"Date note","expectedRevision":null}
                """.formatted(mutationId, voyageId, menuId);
        var setCellCmd = new SetPlanCellCommand(restaurantId, mutationId, voyageId, "2026-12-01", "LUNCH",
                menuId, Optional.of("Date note"), Optional.empty(), requestId);
        assertThat(repository.jsonDigest(MenuPlanService.setCellDigestBody(setCellCmd)))
                .isEqualTo(legacyDigest(setCellRaw, null, null));

        // 7. Remove plan cell.
        String removeCellRaw = """
                {"mutationId":"%s","voyageId":"%s","date":"2026-12-01","mealPeriod":"LUNCH","expectedRevision":1}
                """.formatted(mutationId, voyageId);
        var removeCellCmd = new RemovePlanCellCommand(restaurantId, mutationId, voyageId, "2026-12-01", "LUNCH",
                Optional.of(1L), requestId);
        assertThat(repository.jsonDigest(MenuPlanService.removeCellDigestBody(removeCellCmd)))
                .isEqualTo(legacyDigest(removeCellRaw, null, null));

        // 8. Apply rotation.
        String rotationRaw = """
                {"mutationId":"%s","voyageId":"%s","mealPeriod":"LUNCH","startDate":"2026-12-01","menuIds":["%s"]}
                """.formatted(mutationId, voyageId, menuId);
        var rotationCmd = new RotationApplyCommand(restaurantId, mutationId, voyageId, "LUNCH", "2026-12-01",
                List.of(menuId.toString()), requestId);
        assertThat(repository.jsonDigest(MenuPlanService.rotationDigestBody(rotationCmd)))
                .isEqualTo(legacyDigest(rotationRaw, null, null));

        // 9. Save session menu.
        String sessionRaw = """
                {"mutationId":"%s","expectedRevision":0,"mode":"CHANGED","menuId":null,
                 "changes":[{"type":"REMOVE","dishId":"%s"}],"note":"Session note"}
                """.formatted(mutationId, dishId);
        var sessionCmd = new SaveSessionMenuCommand(sessionId, mutationId, 0L, "CHANGED", Optional.empty(),
                List.of(new ChangeInput("REMOVE", dishId.toString(), null, null, null)),
                Optional.of("Session note"), requestId);
        assertThat(repository.jsonDigest(MenuService.saveSessionMenuDigestBody(sessionCmd)))
                .isEqualTo(legacyDigest(sessionRaw, null, null));

        // 10. Cancel / dismiss file (mutationId only).
        String mutationOnlyRaw = "{\"mutationId\":\"%s\"}".formatted(mutationId);
        assertThat(repository.mutationOnlyDigest(mutationId))
                .isEqualTo(legacyDigest(mutationOnlyRaw, null, null));

        // 11. Two-phase file upload.
        byte[] sampleBytes = new byte[] {1, 2, 3, (byte) 0x89, 0x50};
        String uploadRaw = "{\"mutationId\":\"%s\"}".formatted(mutationId);
        assertThat(repository.uploadDigest(mutationId, sampleBytes, "menu.png"))
                .isEqualTo(legacyDigest(uploadRaw, Base64.getEncoder().encodeToString(sampleBytes), "menu.png"));
    }

    private byte[] legacyDigest(String bodyJson, String uploadBase64, String filename) {
        var envelope = new LinkedHashMap<String, Object>();
        envelope.put("body", mapper.readTree(bodyJson));
        envelope.put("upload", uploadBase64);
        envelope.put("name", filename);
        return jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))",
                byte[].class, mapper.writeValueAsString(envelope));
    }
}
