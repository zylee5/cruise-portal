package com.cruiseportal.dining.entry;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/** Proves typed PostgreSQL dining entry release digest matches pre-ARC-14 raw JSON payload digest byte-for-byte. */
@SpringBootTest
class DiningEntryDigestParityTests {
    @Autowired
    private DiningEntryRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void typedReleaseDigestMatchesLegacyRawJsonDigestOnPostgres() {
        UUID mutationId = UUID.randomUUID();
        UUID attendeeId = UUID.randomUUID();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("mutationId", mutationId);
        payload.put("attendeeId", attendeeId);
        byte[] legacy = jdbc.queryForObject("SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))",
                byte[].class, mapper.writeValueAsString(payload));
        assertThat(repository.releaseDigest(mutationId, attendeeId)).containsExactly(legacy);
    }
}
