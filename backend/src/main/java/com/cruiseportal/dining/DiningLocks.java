package com.cruiseportal.dining;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Advisory locks that several dining capabilities share. */
@Component
public class DiningLocks {
    private final JdbcTemplate jdbc;

    public DiningLocks(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Locks each passenger's dining places until the transaction ends. Every write that changes active places must
     * call this before it locks a session, so all writers lock passengers first and in ascending order.
     */
    public void lockPassengers(List<UUID> ids) {
        for (UUID id : ids.stream().distinct().sorted().toList()) {
            jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", "dining-passenger:" + id);
        }
    }

    /** Serializes duplicate retries for one staff actor and mutation ID on dining entry release. */
    public void lockEntryReceipt(UUID actorAccountId, UUID mutationId) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", actorAccountId + ":" + mutationId);
    }
}
