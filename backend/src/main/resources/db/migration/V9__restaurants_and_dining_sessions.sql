CREATE EXTENSION IF NOT EXISTS btree_gist;

ALTER TABLE restaurant
 DROP CONSTRAINT restaurant_name_key,
 ADD CONSTRAINT restaurant_name_valid CHECK (
  char_length(name) BETWEEN 1 AND 80 AND name = btrim(name) AND name !~ '[[:cntrl:]]'),
 ADD COLUMN price_type text NOT NULL DEFAULT 'COMPLIMENTARY' CHECK (price_type IN ('COMPLIMENTARY','PAID')),
 ADD COLUMN default_admission_type text NOT NULL DEFAULT 'RESERVATION_ONLY'
  CHECK (default_admission_type IN ('RESERVATION_ONLY','RESERVATION_AND_WALK_IN','WALK_IN_ONLY')),
 ADD COLUMN default_seats integer NOT NULL DEFAULT 250 CHECK (default_seats BETWEEN 1 AND 1000),
 ADD COLUMN revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0);
CREATE UNIQUE INDEX restaurant_name_unique ON restaurant (lower(name));

CREATE TABLE dining_session (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 restaurant_id uuid NOT NULL REFERENCES restaurant (id) ON DELETE NO ACTION,
 voyage_id uuid NOT NULL REFERENCES voyage_voyage (id) ON DELETE NO ACTION,
 session_date date NOT NULL,
 meal_period text NOT NULL CHECK (meal_period IN ('BREAKFAST','LUNCH','DINNER')),
 local_start time NOT NULL,
 local_end time NOT NULL,
 timezone text NOT NULL,
 starts_at timestamptz NOT NULL,
 ends_at timestamptz NOT NULL,
 seats integer NOT NULL CHECK (seats BETWEEN 1 AND 1000),
 admission_type text NOT NULL CHECK (admission_type IN ('RESERVATION_ONLY','RESERVATION_AND_WALK_IN','WALK_IN_ONLY')),
 booking_opens_local timestamp,
 booking_closes_local timestamp,
 revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK (local_end > local_start AND local_end < time '24:00' AND ends_at > starts_at),
 CHECK (admission_type <> 'WALK_IN_ONLY' OR (booking_opens_local IS NULL AND booking_closes_local IS NULL)),
 CONSTRAINT dining_session_no_overlap EXCLUDE USING gist
  (restaurant_id WITH =, tstzrange(starts_at, ends_at, '[)') WITH &&)
);
CREATE INDEX dining_session_schedule ON dining_session (restaurant_id, voyage_id, starts_at);
CREATE INDEX dining_session_voyage ON dining_session (voyage_id);

CREATE FUNCTION set_dining_session_instants() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 NEW.starts_at := (NEW.session_date + NEW.local_start) AT TIME ZONE NEW.timezone;
 NEW.ends_at := (NEW.session_date + NEW.local_end) AT TIME ZONE NEW.timezone;
 RETURN NEW;
END $$;
CREATE TRIGGER dining_session_instants BEFORE INSERT OR UPDATE OF session_date,local_start,local_end,timezone,starts_at,ends_at
 ON dining_session FOR EACH ROW EXECUTE FUNCTION set_dining_session_instants();

CREATE TABLE dining_session_version (
 session_id uuid NOT NULL,
 revision bigint NOT NULL CHECK (revision >= 0),
 snapshot jsonb NOT NULL,
 deleted boolean NOT NULL,
 changed_by uuid REFERENCES staff_account (id) ON DELETE NO ACTION,
 changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY (session_id,revision)
);
CREATE TABLE dining_restaurant_version (
 restaurant_id uuid NOT NULL REFERENCES restaurant (id) ON DELETE NO ACTION,
 revision bigint NOT NULL CHECK (revision >= 0),
 snapshot jsonb NOT NULL,
 changed_by uuid REFERENCES staff_account (id) ON DELETE NO ACTION,
 changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY (restaurant_id,revision)
);
INSERT INTO dining_restaurant_version (restaurant_id,revision,snapshot)
 SELECT id,revision,to_jsonb(r) FROM restaurant r;

CREATE FUNCTION protect_dining_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Dining history is immutable'; END $$;
CREATE TRIGGER dining_session_version_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON dining_session_version
 FOR EACH STATEMENT EXECUTE FUNCTION protect_dining_version();
CREATE TRIGGER dining_restaurant_version_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON dining_restaurant_version
 FOR EACH STATEMENT EXECUTE FUNCTION protect_dining_version();

CREATE TABLE dining_mutation_receipt (
 actor_account_id uuid NOT NULL REFERENCES staff_account (id) ON DELETE NO ACTION,
 client_request_id uuid NOT NULL,
 operation text NOT NULL,
 payload_digest bytea NOT NULL,
 restaurant_id uuid REFERENCES restaurant (id) ON DELETE NO ACTION,
 result_status integer NOT NULL CHECK (result_status IN (200,201,204)),
 result_body jsonb NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY (actor_account_id,client_request_id)
);

ALTER TABLE staff_admin_permission DROP CONSTRAINT staff_admin_permission_allowed;
ALTER TABLE staff_admin_permission ADD CONSTRAINT staff_admin_permission_allowed
 CHECK (permission IN ('audit.read','staff.accounts.manage','staff.roles.manage','staff.assignments.manage','dining.restaurants.manage'));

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
 OR (((action IN ('DINING_RESTAURANT_CREATE','DINING_RESTAURANT_CHANGE') AND target_type='RESTAURANT')
   OR (action IN ('DINING_SESSION_CREATE','DINING_SESSION_CHANGE','DINING_SESSION_DELETE') AND target_type='DINING_SESSION'))
  AND actor_account_id IS NOT NULL AND (
   (outcome='SUCCESS' AND target_id IS NOT NULL AND reason_code IS NULL)
   OR (outcome='DENIED' AND reason_code='ACCESS_DENIED'
    AND (target_id IS NOT NULL OR action IN ('DINING_RESTAURANT_CREATE','DINING_SESSION_CREATE')))))
),false));
ALTER TABLE audit_event DROP CONSTRAINT audit_role_revision;
ALTER TABLE audit_event ADD CONSTRAINT audit_target_revision CHECK (
 CASE WHEN target_type IN ('STAFF_ROLE','RESTAURANT','DINING_SESSION') AND outcome='SUCCESS'
  THEN target_revision IS NOT NULL AND target_revision >= 0
  ELSE target_revision IS NULL END);
