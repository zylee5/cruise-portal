package com.cruiseportal.staffaccess.login;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC queries for staff login credentials and rate-limit guards (F-05). */
@Repository
class StaffLoginRepository {
    record CredentialSnapshot(UUID accountId, String state, String passwordHash, String kind, Instant expiresAt) {}

    record Guard(UUID id, Instant restrictedUntil) {}

    private final JdbcTemplate jdbc;

    StaffLoginRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    boolean isValidStaffId(String staffId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT valid_staff_id(?)", Boolean.class, staffId));
    }

    void lockGuard(String loginKey) {
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))", loginKey);
    }

    Optional<Instant> findActiveRestriction(String loginKey) {
        var restrictions = jdbc.queryForList(
                "SELECT restricted_until FROM staff_login_guard WHERE login_key=? AND restricted_until>clock_timestamp()",
                Timestamp.class, loginKey);
        return restrictions.isEmpty() ? Optional.empty() : Optional.of(restrictions.getFirst().toInstant());
    }

    Optional<CredentialSnapshot> findCredential(String staffId) {
        return jdbc.query("""
                SELECT a.id, a.state, c.password_hash, c.kind, c.expires_at
                FROM staff_account a
                JOIN staff_credential c ON c.staff_account_id = a.id
                WHERE a.staff_id = ?
                """, (rs, n) -> {
                    Timestamp expires = rs.getTimestamp("expires_at");
                    return new CredentialSnapshot(rs.getObject("id", UUID.class), rs.getString("state"),
                            rs.getString("password_hash"), rs.getString("kind"),
                            expires == null ? null : expires.toInstant());
                }, staffId).stream().findFirst();
    }

    Guard ensureAndReadGuard(String loginKey) {
        jdbc.update("INSERT INTO staff_login_guard(login_key) VALUES (?) ON CONFLICT DO NOTHING", loginKey);
        return jdbc.queryForObject("SELECT id, restricted_until FROM staff_login_guard WHERE login_key=?",
                (rs, n) -> {
                    Timestamp until = rs.getTimestamp("restricted_until");
                    return new Guard(rs.getObject("id", UUID.class), until == null ? null : until.toInstant());
                }, loginKey);
    }

    int recordFailureAndCountRecent(UUID guardId, Instant now) {
        jdbc.update("INSERT INTO staff_login_failure(guard_id,failed_at) VALUES (?,?)", guardId, Timestamp.from(now));
        return jdbc.queryForObject("SELECT count(*) FROM staff_login_failure WHERE guard_id=? AND failed_at>?",
                Integer.class, guardId, Timestamp.from(now.minusSeconds(900)));
    }

    void restrictGuard(UUID guardId, Instant until) {
        jdbc.update("UPDATE staff_login_guard SET restricted_until=? WHERE id=?", Timestamp.from(until), guardId);
    }

    void clearGuard(UUID guardId) {
        jdbc.update("DELETE FROM staff_login_failure WHERE guard_id=?", guardId);
        jdbc.update("UPDATE staff_login_guard SET restricted_until=NULL WHERE id=?", guardId);
    }

    List<String> allGuardKeys() {
        return jdbc.queryForList("SELECT login_key FROM staff_login_guard", String.class);
    }

    void cleanupGuard(String key) {
        lockGuard(key);
        jdbc.update("""
                DELETE FROM staff_login_failure WHERE guard_id IN
                (SELECT id FROM staff_login_guard WHERE login_key=?) AND failed_at<=clock_timestamp()-interval '15 minutes'
                """, key);
        jdbc.update("""
                DELETE FROM staff_login_guard g WHERE login_key=?
                AND (restricted_until IS NULL OR restricted_until<=clock_timestamp())
                AND NOT EXISTS(SELECT 1 FROM staff_login_failure f WHERE f.guard_id=g.id)
                """, key);
    }
}
