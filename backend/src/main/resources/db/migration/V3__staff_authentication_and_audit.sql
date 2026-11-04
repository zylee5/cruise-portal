CREATE SEQUENCE staff_id_sequence AS bigint START WITH 1 NO CYCLE;
CREATE FUNCTION next_staff_id() RETURNS text LANGUAGE plpgsql AS $$
DECLARE n text := nextval('staff_id_sequence')::text;
BEGIN RETURN 'STAFF-' || lpad(n, greatest(6, length(n)), '0'); END $$;
CREATE FUNCTION valid_staff_id(value text) RETURNS boolean LANGUAGE sql IMMUTABLE AS $$
 SELECT CASE WHEN value ~ '^STAFF-([0-9]{6}|[1-9][0-9]{6,18})$'
 THEN substring(value FROM 7)::numeric BETWEEN 1 AND 9223372036854775807 ELSE false END
$$;
CREATE TABLE staff_account (
 id uuid PRIMARY KEY DEFAULT uuidv7(), staff_id text NOT NULL DEFAULT next_staff_id(),
 state text NOT NULL, created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CONSTRAINT staff_account_staff_id_unique UNIQUE (staff_id),
 CONSTRAINT staff_account_id_format CHECK(valid_staff_id(staff_id)),
 CONSTRAINT staff_account_state CHECK(state IN ('PENDING_ACTIVATION','ACTIVE','DISABLED','ARCHIVED'))
);
CREATE FUNCTION protect_staff_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP = 'DELETE' OR NEW.id <> OLD.id OR NEW.staff_id <> OLD.staff_id THEN
 RAISE EXCEPTION 'Staff identifiers are immutable'; END IF; RETURN NEW;
END $$;
CREATE TRIGGER staff_identity_immutable BEFORE UPDATE OR DELETE ON staff_account FOR EACH ROW EXECUTE FUNCTION protect_staff_identity();
CREATE TABLE staff_credential (
 id uuid PRIMARY KEY DEFAULT uuidv7(), staff_account_id uuid NOT NULL UNIQUE REFERENCES staff_account(id), password_hash text NOT NULL
);
CREATE TABLE staff_admin_permission (
 id uuid PRIMARY KEY DEFAULT uuidv7(), staff_account_id uuid NOT NULL REFERENCES staff_account(id),
 permission text NOT NULL CHECK(permission = 'audit.read'), UNIQUE(staff_account_id,permission)
);
CREATE TABLE staff_login_guard (
 id uuid PRIMARY KEY DEFAULT uuidv7(), login_key text NOT NULL UNIQUE CHECK(valid_staff_id(login_key)), restricted_until timestamptz
);
CREATE TABLE staff_login_failure (
 id uuid PRIMARY KEY DEFAULT uuidv7(), guard_id uuid NOT NULL REFERENCES staff_login_guard(id), failed_at timestamptz NOT NULL
);
CREATE INDEX staff_failure_window ON staff_login_failure(guard_id,failed_at);
CREATE TABLE spring_session (
 primary_id char(36) PRIMARY KEY, session_id char(36) NOT NULL UNIQUE,
 creation_time bigint NOT NULL, last_access_time bigint NOT NULL, max_inactive_interval integer NOT NULL,
 expiry_time bigint NOT NULL, principal_name varchar(100)
);
CREATE INDEX spring_session_expiry ON spring_session(expiry_time);
CREATE INDEX spring_session_principal ON spring_session(principal_name);
CREATE TABLE spring_session_attributes (
 session_primary_id char(36) NOT NULL REFERENCES spring_session(primary_id) ON DELETE CASCADE,
 attribute_name varchar(200) NOT NULL, attribute_bytes bytea NOT NULL,
 PRIMARY KEY(session_primary_id,attribute_name)
);
CREATE TABLE audit_event (
 id uuid PRIMARY KEY DEFAULT uuidv7(), occurred_at timestamptz NOT NULL,
 actor_account_id uuid, actor_staff_id text, action text NOT NULL, target_type text NOT NULL,
 target_id text, outcome text NOT NULL, request_id uuid NOT NULL, reason_code text,
 CONSTRAINT audit_actor CHECK ((actor_account_id IS NULL) = (actor_staff_id IS NULL)),
 CONSTRAINT audit_combination CHECK (COALESCE((
 (action='STAFF_LOGIN' AND target_type='STAFF_ACCOUNT' AND target_id IS NOT NULL AND (
 (outcome='SUCCESS' AND actor_account_id IS NOT NULL AND reason_code IS NULL) OR
 (outcome='FAILURE' AND actor_account_id IS NULL AND reason_code='INVALID_CREDENTIALS') OR
 (outcome='RESTRICTED' AND actor_account_id IS NULL AND reason_code='LOGIN_RESTRICTED'))) OR
 (action='STAFF_LOGOUT' AND target_type='STAFF_ACCOUNT' AND target_id IS NOT NULL AND outcome='SUCCESS' AND actor_account_id IS NOT NULL AND reason_code IS NULL) OR
 (action='AUDIT_READ' AND target_type='AUDIT_EVENTS' AND target_id IS NULL AND actor_account_id IS NOT NULL AND (
 (outcome='SUCCESS' AND reason_code IS NULL) OR (outcome='DENIED' AND reason_code='ACCESS_DENIED')))), false))
);
CREATE FUNCTION protect_audit_event() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Audit events are immutable'; END $$;
CREATE TRIGGER audit_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_event FOR EACH STATEMENT EXECUTE FUNCTION protect_audit_event();
