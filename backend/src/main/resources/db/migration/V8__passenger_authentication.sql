ALTER TABLE passenger_booking_group
    DROP CONSTRAINT passenger_booking_group_reference_nonblank,
    ADD CONSTRAINT passenger_booking_group_reference_format
    CHECK (booking_reference COLLATE "C" ~ '^[A-Z0-9-]{1,64}$');

CREATE TABLE passenger_credential (
    id uuid CONSTRAINT passenger_credential_pk PRIMARY KEY DEFAULT uuidv7(),
    passenger_id uuid NOT NULL CONSTRAINT passenger_credential_passenger_unique UNIQUE,
    booking_group_id uuid NOT NULL,
    pin_hash text NOT NULL,
    pin_lookup text NOT NULL CONSTRAINT passenger_credential_lookup_format CHECK (pin_lookup ~ '^[0-9a-f]{64}$'),
    state text NOT NULL CONSTRAINT passenger_credential_state_valid CHECK (state = 'ACTIVE'),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT passenger_credential_member_fk FOREIGN KEY (booking_group_id, passenger_id)
        REFERENCES passenger_passenger(booking_group_id, id) ON DELETE NO ACTION,
    CONSTRAINT passenger_credential_group_lookup_unique UNIQUE (booking_group_id, pin_lookup)
);

CREATE TABLE passenger_login_guard (
    id uuid CONSTRAINT passenger_login_guard_pk PRIMARY KEY DEFAULT uuidv7(),
    login_key text NOT NULL CONSTRAINT passenger_login_guard_key_unique UNIQUE
        CONSTRAINT passenger_login_guard_key_format CHECK (login_key COLLATE "C" ~ '^[A-Z0-9-]{1,64}$'),
    restricted_until timestamptz
);

CREATE TABLE passenger_login_failure (
    id uuid CONSTRAINT passenger_login_failure_pk PRIMARY KEY DEFAULT uuidv7(),
    guard_id uuid NOT NULL CONSTRAINT passenger_login_failure_guard_fk
        REFERENCES passenger_login_guard(id) ON DELETE NO ACTION,
    failed_at timestamptz NOT NULL
);
CREATE INDEX passenger_login_failure_window_idx ON passenger_login_failure(guard_id, failed_at);

CREATE TABLE passenger_session (
    primary_id char(36) CONSTRAINT passenger_session_pk PRIMARY KEY,
    session_id char(36) NOT NULL CONSTRAINT passenger_session_id_unique UNIQUE,
    creation_time bigint NOT NULL,
    last_access_time bigint NOT NULL,
    max_inactive_interval integer NOT NULL,
    expiry_time bigint NOT NULL,
    principal_name varchar(100)
);
CREATE INDEX passenger_session_expiry_idx ON passenger_session(expiry_time);
CREATE INDEX passenger_session_principal_idx ON passenger_session(principal_name);

CREATE TABLE passenger_session_attributes (
    session_primary_id char(36) NOT NULL CONSTRAINT passenger_session_attribute_session_fk
        REFERENCES passenger_session(primary_id) ON DELETE CASCADE,
    attribute_name varchar(200) NOT NULL,
    attribute_bytes bytea NOT NULL,
    CONSTRAINT passenger_session_attributes_pk PRIMARY KEY (session_primary_id, attribute_name)
);

ALTER TABLE audit_event DROP CONSTRAINT audit_combination;
ALTER TABLE audit_event ADD CONSTRAINT audit_combination CHECK(COALESCE((
 (action='STAFF_LOGIN' AND target_type='STAFF_ACCOUNT' AND target_id IS NOT NULL AND (
  (outcome='SUCCESS' AND actor_account_id IS NOT NULL AND reason_code IS NULL) OR
  (outcome='FAILURE' AND actor_account_id IS NULL AND reason_code='INVALID_CREDENTIALS') OR
  (outcome='RESTRICTED' AND actor_account_id IS NULL AND reason_code='LOGIN_RESTRICTED'))) OR
 (action='STAFF_LOGOUT' AND target_type='STAFF_ACCOUNT' AND target_id IS NOT NULL
  AND outcome='SUCCESS' AND actor_account_id IS NOT NULL AND reason_code IS NULL) OR
 (action='AUDIT_READ' AND target_type='AUDIT_EVENTS' AND target_id IS NULL AND actor_account_id IS NOT NULL AND (
  (outcome='SUCCESS' AND reason_code IS NULL) OR (outcome='DENIED' AND reason_code='ACCESS_DENIED'))) OR
 (action IN ('STAFF_ACCOUNT_CREATE','STAFF_ACCOUNT_READ','STAFF_IDENTITY_HISTORY_READ','STAFF_IDENTITY_CHANGE',
  'STAFF_ACCOUNT_STATUS_CHANGE','STAFF_RECOVERY_ISSUE','STAFF_PASSWORD_CHANGE')
  AND target_type='STAFF_ACCOUNT' AND target_id IS NOT NULL AND actor_account_id IS NOT NULL AND (
  (outcome='SUCCESS' AND reason_code IS NULL) OR (outcome='DENIED' AND reason_code='ACCESS_DENIED'))) OR
 (action='STAFF_ACCOUNT_LIST_READ' AND target_type='STAFF_ACCOUNTS' AND target_id IS NULL AND actor_account_id IS NOT NULL AND (
  (outcome='SUCCESS' AND reason_code IS NULL) OR (outcome='DENIED' AND reason_code='ACCESS_DENIED'))) OR
 (action IN ('STAFF_LOCAL_IDENTITY_COMPLETE','STAFF_LOCAL_ADMIN_GRANT','STAFF_LOCAL_PASSWORD_RESET') AND target_type='STAFF_ACCOUNT'
  AND target_id IS NOT NULL AND actor_account_id IS NULL AND outcome='SUCCESS' AND reason_code IS NULL)
 OR (action IN ('STAFF_ROLE_CREATE','STAFF_ROLE_CHANGE','STAFF_ROLE_DELETE','STAFF_ROLE_IMPACT_READ')
  AND target_type='STAFF_ROLE' AND actor_account_id IS NOT NULL AND (
   (outcome='SUCCESS' AND target_id IS NOT NULL AND reason_code IS NULL) OR
   (outcome='DENIED' AND (target_id IS NOT NULL OR action='STAFF_ROLE_CREATE') AND reason_code='ACCESS_DENIED')))
 OR (action='STAFF_ASSIGNMENT_CHANGE' AND target_type='STAFF_ACCOUNT' AND target_id IS NOT NULL
  AND actor_account_id IS NOT NULL AND (
   (outcome='SUCCESS' AND reason_code IS NULL) OR (outcome='DENIED' AND reason_code='ACCESS_DENIED')))
 OR (action IN ('PASSENGER_LOGIN','PASSENGER_LOGOUT') AND actor_account_id IS NULL
  AND outcome='SUCCESS' AND target_type='PASSENGER' AND target_id IS NOT NULL AND reason_code IS NULL)
 OR (action='PASSENGER_LOGIN' AND actor_account_id IS NULL AND target_type='BOOKING_GROUP' AND (
  (outcome='FAILURE' AND reason_code='INVALID_CREDENTIALS') OR
  (outcome='RESTRICTED' AND reason_code='LOGIN_RESTRICTED')))
),false));
