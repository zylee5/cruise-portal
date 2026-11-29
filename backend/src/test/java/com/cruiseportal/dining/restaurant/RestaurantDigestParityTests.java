package com.cruiseportal.dining.restaurant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Proves typed PostgreSQL restaurant digests match pre-ARC-13 raw JSON payload digests byte-for-byte. */
@SpringBootTest
class RestaurantDigestParityTests {
    @Autowired
    private RestaurantRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void typedRestaurantDigestsMatchLegacyRawJsonDigestsOnPostgres() {
        UUID mutationId = UUID.randomUUID();

        var createPayload = new LinkedHashMap<String, Object>();
        createPayload.put("mutationId", mutationId);
        createPayload.put("name", " Fictional Ocean Grill ");
        createPayload.put("priceType", "COMPLIMENTARY");
        createPayload.put("defaultAdmissionType", "RESERVATION_AND_WALK_IN");
        createPayload.put("defaultSeats", 180);
        assertThat(repository.createDigest(mutationId, " Fictional Ocean Grill ", "COMPLIMENTARY",
                "RESERVATION_AND_WALK_IN", 180)).containsExactly(legacyDigest(createPayload));

        var changePayload = new LinkedHashMap<String, Object>();
        changePayload.put("mutationId", mutationId);
        changePayload.put("expectedRevision", 2L);
        changePayload.put("name", "Fictional Ocean Grill");
        changePayload.put("priceType", "COMPLIMENTARY");
        changePayload.put("defaultAdmissionType", "WALK_IN_ONLY");
        changePayload.put("defaultSeats", 220);
        assertThat(repository.changeDigest(mutationId, 2L, "Fictional Ocean Grill", "COMPLIMENTARY",
                "WALK_IN_ONLY", 220)).containsExactly(legacyDigest(changePayload));
    }

    private byte[] legacyDigest(Object payload) {
        return jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))",
                byte[].class, mapper.writeValueAsString(payload));
    }
}
