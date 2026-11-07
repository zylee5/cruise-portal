-- Dining and Activity own the venue records. Staff & Access references their IDs.
CREATE TABLE restaurant (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 name text NOT NULL UNIQUE CHECK (name ~ '\S')
);
CREATE TABLE activity_venue (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 name text NOT NULL UNIQUE CHECK (name ~ '\S')
);

ALTER TABLE staff_admin_permission DROP CONSTRAINT staff_admin_permission_allowed;
ALTER TABLE staff_admin_permission ADD CONSTRAINT staff_admin_permission_allowed
 CHECK (permission IN ('audit.read','staff.accounts.manage','staff.roles.manage','staff.assignments.manage'));

ALTER TABLE staff_account ADD COLUMN assignment_revision bigint NOT NULL DEFAULT 0 CHECK (assignment_revision >= 0);

CREATE TABLE staff_role (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 venue_type text NOT NULL CHECK (venue_type IN ('RESTAURANT','ACTIVITY_VENUE')),
 name text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 60 AND name ~ '\S' AND name !~ '[\u0001-\u001f\u007f-\u009f]'),
 revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE (id, venue_type)
);
CREATE UNIQUE INDEX staff_role_name_unique ON staff_role (venue_type, lower(name));

CREATE TABLE staff_role_permission (
 role_id uuid NOT NULL,
 venue_type text NOT NULL,
 permission text NOT NULL,
 PRIMARY KEY (role_id, permission),
 FOREIGN KEY (role_id, venue_type) REFERENCES staff_role (id, venue_type) ON DELETE CASCADE,
 CHECK ((venue_type = 'RESTAURANT' AND permission IN (
   'dining.reservations.access','dining.attendance.scan','dining.menus.manage',
   'dining.sessions.manage','dining.late-cancellation.exception')) OR
  (venue_type = 'ACTIVITY_VENUE' AND permission IN (
   'activity.sessions.manage','activity.attendance.operate','activity.actual-times.confirm','activity.attendance.correct')))
);

CREATE TABLE staff_role_version (
 role_id uuid NOT NULL,
 revision bigint NOT NULL CHECK (revision >= 0),
 name text NOT NULL,
 permissions text[] NOT NULL CHECK (cardinality(permissions) > 0),
 changed_by uuid NOT NULL REFERENCES staff_account (id) ON DELETE NO ACTION,
 changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY (role_id, revision)
);
CREATE FUNCTION protect_staff_role_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Staff role history is immutable'; END $$;
CREATE TRIGGER staff_role_version_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON staff_role_version
 FOR EACH STATEMENT EXECUTE FUNCTION protect_staff_role_version();

CREATE TABLE staff_venue_assignment (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 staff_account_id uuid NOT NULL REFERENCES staff_account (id) ON DELETE NO ACTION,
 role_id uuid NOT NULL,
 restaurant_id uuid REFERENCES restaurant (id) ON DELETE NO ACTION,
 activity_venue_id uuid REFERENCES activity_venue (id) ON DELETE NO ACTION,
 venue_type text GENERATED ALWAYS AS
  (CASE WHEN restaurant_id IS NOT NULL THEN 'RESTAURANT' ELSE 'ACTIVITY_VENUE' END) STORED,
 CHECK ((restaurant_id IS NULL) <> (activity_venue_id IS NULL)),
 FOREIGN KEY (role_id, venue_type) REFERENCES staff_role (id, venue_type) ON DELETE NO ACTION,
 UNIQUE (staff_account_id, restaurant_id),
 UNIQUE (staff_account_id, activity_venue_id)
);
CREATE INDEX staff_venue_assignment_role ON staff_venue_assignment (role_id, id);
CREATE INDEX staff_venue_assignment_restaurant ON staff_venue_assignment (restaurant_id);
CREATE INDEX staff_venue_assignment_activity ON staff_venue_assignment (activity_venue_id);

-- Share the receipt key across account and venue mutations. Preserve the F-06 result format.
ALTER TABLE staff_mutation_receipt
 ALTER COLUMN target_staff_id DROP NOT NULL,
 ALTER COLUMN result_revision DROP NOT NULL,
 ALTER COLUMN result_state DROP NOT NULL,
 DROP CONSTRAINT staff_receipt_success_status,
 ADD COLUMN venue_result jsonb,
 ADD CONSTRAINT staff_receipt_result CHECK (
  (venue_result IS NULL AND result_status IN (200,201)
   AND target_staff_id IS NOT NULL AND result_revision IS NOT NULL AND result_state IS NOT NULL) OR
  (venue_result IS NOT NULL AND result_status IN (200,201,204)
   AND target_staff_id IS NULL AND result_revision IS NULL AND result_state IS NULL AND credential_expires_at IS NULL));

ALTER TABLE audit_event ADD COLUMN target_revision bigint;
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
),false));
ALTER TABLE audit_event ADD CONSTRAINT audit_role_revision CHECK (
 CASE WHEN target_type='STAFF_ROLE' AND outcome='SUCCESS'
  THEN target_revision IS NOT NULL AND target_revision >= 0
  ELSE target_revision IS NULL END);
