package com.cruiseportal.dining.session;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.dining.session.DiningSessionService.SessionInput;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Proves typed PostgreSQL dining session digests match pre-ARC-13 raw JSON payload digests byte-for-byte. */
@SpringBootTest
class DiningSessionDigestParityTests {
    @Autowired
    private DiningSessionRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void typedSessionAndBatchDigestsMatchLegacyRawJsonDigestsOnPostgres() {
        UUID mutationId = UUID.randomUUID();
        UUID voyageId = UUID.randomUUID();

        // Create session without optional booking fields.
        var createPlain = new LinkedHashMap<String, Object>();
        createPlain.put("mutationId", mutationId);
        createPlain.put("voyageId", voyageId);
        createPlain.put("sessionDate", "2026-12-01");
        createPlain.put("mealPeriod", "LUNCH");
        createPlain.put("localStart", "12:00");
        createPlain.put("localEnd", "13:30");
        createPlain.put("seats", 150);
        createPlain.put("admissionType", "RESERVATION_ONLY");
        var plainInput = SessionInput.of("2026-12-01", "LUNCH", "12:00", "13:30", 150,
                "RESERVATION_ONLY", null, null);
        assertThat(repository.createSessionDigest(mutationId, voyageId, plainInput))
                .containsExactly(legacyDigest(createPlain));

        // Create session with explicit null bookingOpensLocal and string bookingClosesLocal.
        var createExplicit = new LinkedHashMap<>(createPlain);
        createExplicit.put("bookingOpensLocal", null);
        createExplicit.put("bookingClosesLocal", "2026-12-01T11:30");
        var explicitInput = SessionInput.of("2026-12-01", "LUNCH", "12:00", "13:30", 150,
                "RESERVATION_ONLY", Optional.empty(), Optional.of("2026-12-01T11:30"));
        assertThat(repository.createSessionDigest(mutationId, voyageId, explicitInput))
                .containsExactly(legacyDigest(createExplicit));
        assertThat(repository.createSessionDigest(mutationId, voyageId, explicitInput))
                .isNotEqualTo(repository.createSessionDigest(mutationId, voyageId, plainInput));

        // Batch create with mixed optional fields.
        var itemOne = new LinkedHashMap<String, Object>();
        itemOne.put("sessionDate", "2026-12-01");
        itemOne.put("mealPeriod", "LUNCH");
        itemOne.put("localStart", "12:00");
        itemOne.put("localEnd", "13:00");
        itemOne.put("seats", 100);
        itemOne.put("admissionType", "RESERVATION_ONLY");
        itemOne.put("bookingOpensLocal", "2026-11-30T10:00");
        var itemTwo = new LinkedHashMap<String, Object>();
        itemTwo.put("sessionDate", "2026-12-02");
        itemTwo.put("mealPeriod", "DINNER");
        itemTwo.put("localStart", "18:00");
        itemTwo.put("localEnd", "20:00");
        itemTwo.put("seats", 80);
        itemTwo.put("admissionType", "WALK_IN_ONLY");
        var batchPayload = new LinkedHashMap<String, Object>();
        batchPayload.put("mutationId", mutationId);
        batchPayload.put("voyageId", voyageId);
        batchPayload.put("items", List.of(itemOne, itemTwo));
        var batchItems = List.of(
                SessionInput.of("2026-12-01", "LUNCH", "12:00", "13:00", 100,
                        "RESERVATION_ONLY", Optional.of("2026-11-30T10:00"), null),
                SessionInput.of("2026-12-02", "DINNER", "18:00", "20:00", 80,
                        "WALK_IN_ONLY", null, null));
        assertThat(repository.batchCreateDigest(mutationId, voyageId, batchItems))
                .containsExactly(legacyDigest(batchPayload));

        // Change session.
        var changePayload = new LinkedHashMap<String, Object>();
        changePayload.put("mutationId", mutationId);
        changePayload.put("expectedRevision", 3L);
        changePayload.put("sessionDate", "2026-12-01");
        changePayload.put("mealPeriod", "LUNCH");
        changePayload.put("localStart", "12:00");
        changePayload.put("localEnd", "13:30");
        changePayload.put("seats", 160);
        changePayload.put("admissionType", "RESERVATION_AND_WALK_IN");
        changePayload.put("bookingClosesLocal", "2026-12-01T11:45");
        var changeInput = SessionInput.of("2026-12-01", "LUNCH", "12:00", "13:30", 160,
                "RESERVATION_AND_WALK_IN", null, Optional.of("2026-12-01T11:45"));
        assertThat(repository.changeSessionDigest(mutationId, 3L, changeInput))
                .containsExactly(legacyDigest(changePayload));

        // Delete session.
        var deletePayload = new LinkedHashMap<String, Object>();
        deletePayload.put("mutationId", mutationId);
        deletePayload.put("expectedRevision", 4L);
        deletePayload.put("confirmed", true);
        assertThat(repository.deleteSessionDigest(mutationId, 4L, true))
                .containsExactly(legacyDigest(deletePayload));
    }

    private byte[] legacyDigest(Object payload) {
        return jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))",
                byte[].class, mapper.writeValueAsString(payload));
    }
}
