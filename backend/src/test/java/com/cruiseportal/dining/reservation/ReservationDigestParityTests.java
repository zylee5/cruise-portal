package com.cruiseportal.dining.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies that typed PostgreSQL jsonb_build_object(...) idempotency digests match pre-ARC-06 raw-JSON
 * payload_digest bytes for every passenger reservation write operation (developer decision, 29 November 2026).
 */
@SpringBootTest
class ReservationDigestParityTests {
    @Autowired
    private ReservationRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Test
    void typedCommandDigestsMatchPreArc06RawJsonDigestsOnPostgres() {
        UUID mutationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID reservationId = UUID.randomUUID();
        UUID passengerId = UUID.randomUUID();
        UUID newManagerId = UUID.randomUUID();
        UUID attendeeOne = UUID.randomUUID();
        UUID attendeeTwo = UUID.randomUUID();

        // Create: single attendee, multi-attendee (non-sorted order), and empty attendee list.
        for (List<UUID> attendees : List.of(List.of(attendeeOne), List.of(attendeeTwo, attendeeOne), List.<UUID>of())) {
            var payload = new LinkedHashMap<String, Object>();
            payload.put("mutationId", mutationId);
            payload.put("sessionId", sessionId);
            payload.put("attendeeIds", attendees);
            byte[] legacy = jdbc.queryForObject(
                    "SELECT sha256(convert_to((?::jsonb)::text,'UTF8'))",
                    byte[].class, mapper.writeValueAsString(payload));
            byte[] typed = repository.createDigest(mutationId, sessionId, attendees);
            assertThat(typed).containsExactly(legacy);
        }

        // Order matters in create digest.
        assertThat(repository.createDigest(mutationId, sessionId, List.of(attendeeOne, attendeeTwo)))
                .isNotEqualTo(repository.createDigest(mutationId, sessionId, List.of(attendeeTwo, attendeeOne)));

        // Transfer.
        var transferPayload = new LinkedHashMap<String, Object>();
        transferPayload.put("mutationId", mutationId);
        transferPayload.put("expectedRevision", 3L);
        transferPayload.put("newManagerId", newManagerId);
        byte[] legacyTransfer = jdbc.queryForObject("""
                SELECT sha256(convert_to(jsonb_build_object('reservationId',?::uuid,'body',?::jsonb)::text,'UTF8'))
                """, byte[].class, reservationId, mapper.writeValueAsString(transferPayload));
        assertThat(repository.transferDigest(reservationId, mutationId, 3L, newManagerId))
                .containsExactly(legacyTransfer);

        // Add attendees.
        var addPayload = new LinkedHashMap<String, Object>();
        addPayload.put("mutationId", mutationId);
        addPayload.put("expectedRevision", 2L);
        addPayload.put("attendeeIds", List.of(attendeeTwo, attendeeOne));
        byte[] legacyAdd = jdbc.queryForObject("""
                SELECT sha256(convert_to(jsonb_build_object('reservationId',?::uuid,'passengerId',?::uuid,'body',?::jsonb)::text,'UTF8'))
                """, byte[].class, reservationId, null, mapper.writeValueAsString(addPayload));
        assertThat(repository.addDigest(reservationId, mutationId, 2L, List.of(attendeeTwo, attendeeOne)))
                .containsExactly(legacyAdd);

        // Remove attendee.
        var removePayload = new LinkedHashMap<String, Object>();
        removePayload.put("mutationId", mutationId);
        removePayload.put("expectedRevision", 1L);
        byte[] legacyRemove = jdbc.queryForObject("""
                SELECT sha256(convert_to(jsonb_build_object('reservationId',?::uuid,'passengerId',?::uuid,'body',?::jsonb)::text,'UTF8'))
                """, byte[].class, reservationId, passengerId, mapper.writeValueAsString(removePayload));
        assertThat(repository.removeDigest(reservationId, passengerId, mutationId, 1L))
                .containsExactly(legacyRemove);

        // Cancel reservation.
        var cancelPayload = new LinkedHashMap<String, Object>();
        cancelPayload.put("mutationId", mutationId);
        cancelPayload.put("expectedRevision", 0L);
        byte[] legacyCancel = jdbc.queryForObject("""
                SELECT sha256(convert_to(jsonb_build_object('reservationId',?::uuid,'passengerId',?::uuid,'body',?::jsonb)::text,'UTF8'))
                """, byte[].class, reservationId, null, mapper.writeValueAsString(cancelPayload));
        assertThat(repository.cancelDigest(reservationId, mutationId, 0L))
                .containsExactly(legacyCancel);
    }
}
