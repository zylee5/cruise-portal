-- SEC-08: add progressive lockout backoff tracking columns to passenger_login_guard.
ALTER TABLE passenger_login_guard
    ADD COLUMN restriction_count integer NOT NULL DEFAULT 0
        CONSTRAINT passenger_login_guard_restriction_count_nonneg CHECK (restriction_count >= 0),
    ADD COLUMN last_restricted_at timestamptz;
