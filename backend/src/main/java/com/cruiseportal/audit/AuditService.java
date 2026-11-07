package com.cruiseportal.audit;

import com.cruiseportal.audit.api.AuditEventDetails;
import com.cruiseportal.audit.api.AuditEvent;
import com.cruiseportal.audit.api.AuditPage;
import com.cruiseportal.audit.api.AuditQuery;
import com.cruiseportal.audit.api.AuditTrail;
import java.sql.Timestamp;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class AuditService implements AuditTrail {
    private final JdbcTemplate jdbc;
    AuditService(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    @org.springframework.transaction.annotation.Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public UUID append(AuditEventDetails e) {
        return jdbc.queryForObject("""
                INSERT INTO audit_event(occurred_at,actor_account_id,actor_staff_id,action,target_type,
                target_id,outcome,request_id,reason_code,target_revision) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id
                """, UUID.class, Timestamp.from(e.occurredAt()), e.actorAccountId(), e.actorStaffId(),
                e.action(), e.targetType(), e.targetId(), e.outcome(), e.requestId(), e.reasonCode(), e.targetRevision());
    }
    public java.util.Optional<AuditEvent> latest(String action, String targetId, String outcome) {
        return jdbc.query("""
                SELECT * FROM audit_event WHERE action=? AND target_id=? AND outcome=? ORDER BY id DESC LIMIT 1
                """, (rs, n) -> new AuditEvent(rs.getObject("id", UUID.class), new AuditEventDetails(
                rs.getTimestamp("occurred_at").toInstant(), rs.getObject("actor_account_id", UUID.class),
                rs.getString("actor_staff_id"), rs.getString("action"), rs.getString("target_type"),
                rs.getString("target_id"), rs.getString("outcome"), rs.getObject("request_id", UUID.class),
                rs.getString("reason_code"), rs.getObject("target_revision", Long.class))), action, targetId, outcome).stream().findFirst();
    }
    public AuditPage read(AuditQuery q) {
        var items = jdbc.query("""
                SELECT * FROM audit_event WHERE (?::uuid IS NULL OR id < ?::uuid)
                ORDER BY id DESC LIMIT ?
                """, (rs, n) -> new AuditEvent(rs.getObject("id", UUID.class), new AuditEventDetails(
                rs.getTimestamp("occurred_at").toInstant(), rs.getObject("actor_account_id", UUID.class),
                rs.getString("actor_staff_id"), rs.getString("action"), rs.getString("target_type"),
                rs.getString("target_id"), rs.getString("outcome"), rs.getObject("request_id", UUID.class),
                rs.getString("reason_code"), rs.getObject("target_revision", Long.class))), q.before(), q.before(), q.limit() + 1);
        boolean more = items.size() > q.limit();
        var page = items.subList(0, Math.min(items.size(), q.limit()));
        return new AuditPage(page, more ? page.getLast().id() : null);
    }
}
