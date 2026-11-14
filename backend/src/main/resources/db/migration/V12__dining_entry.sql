CREATE TABLE passenger_cruise_card (
 passenger_id uuid NOT NULL REFERENCES passenger_passenger(id),
 credential_hash bytea NOT NULL UNIQUE CHECK(octet_length(credential_hash)=32),
 issued_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 revoked_at timestamptz,
 PRIMARY KEY(passenger_id,issued_at)
);
CREATE UNIQUE INDEX passenger_cruise_card_active ON passenger_cruise_card(passenger_id) WHERE revoked_at IS NULL;

ALTER TABLE dining_reservation_attendee DROP CONSTRAINT dining_reservation_attendee_status_check;
ALTER TABLE dining_reservation_attendee ADD CHECK(status IN ('ACTIVE','RELEASED','REMOVED','CANCELLED')),
 ADD COLUMN released_at timestamptz,
 ADD COLUMN released_by uuid REFERENCES staff_account(id),
 ADD CONSTRAINT dining_attendee_release CHECK ((status='RELEASED')=(released_at IS NOT NULL)
  AND (released_at IS NULL)=(released_by IS NULL)),
 ADD CONSTRAINT dining_attendee_entry_key UNIQUE(id,session_id,passenger_id);
ALTER TABLE dining_reservation_history ADD COLUMN actor_staff_account_id uuid REFERENCES staff_account(id);

CREATE TABLE dining_entry (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 session_id uuid NOT NULL REFERENCES dining_session(id),
 passenger_id uuid NOT NULL REFERENCES passenger_passenger(id),
 attendee_id uuid,
 admission text NOT NULL CHECK(admission IN ('ON_TIME','LATE','WALK_IN','EXCEPTION')),
 late_minutes integer CHECK(late_minutes>=0),
 place_was_released boolean NOT NULL,
 exception_reason text CHECK(char_length(exception_reason)<=200),
 counts_for_meal_limit boolean NOT NULL,
 recorded_by uuid NOT NULL REFERENCES staff_account(id),
 recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE(session_id,passenger_id),
 FOREIGN KEY(attendee_id,session_id,passenger_id) REFERENCES dining_reservation_attendee(id,session_id,passenger_id),
 CHECK((admission='WALK_IN')=(attendee_id IS NULL)),
 CHECK(admission='EXCEPTION' OR exception_reason IS NULL),
 CHECK(NOT counts_for_meal_limit OR admission='WALK_IN'),
 CHECK(NOT place_was_released OR attendee_id IS NOT NULL)
);
CREATE INDEX dining_entry_meal_limit ON dining_entry(passenger_id,session_id) WHERE counts_for_meal_limit;
CREATE TRIGGER dining_entry_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON dining_entry
 FOR EACH STATEMENT EXECUTE FUNCTION protect_dining_version();

CREATE TABLE dining_entry_scan (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 session_id uuid NOT NULL REFERENCES dining_session(id),
 passenger_id uuid NOT NULL REFERENCES passenger_passenger(id),
 kind text NOT NULL CHECK(kind IN ('WALK_IN','LATE_RELEASED','EXCEPTION')),
 staff_account_id uuid NOT NULL REFERENCES staff_account(id),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 used_at timestamptz
);
CREATE INDEX dining_entry_scan_cleanup ON dining_entry_scan(created_at);

DO $$
DECLARE prior text;
BEGIN
 SELECT pg_get_constraintdef(oid) INTO prior FROM pg_constraint WHERE conrelid='audit_event'::regclass AND conname='audit_combination';
 ALTER TABLE audit_event DROP CONSTRAINT audit_combination;
 EXECUTE 'ALTER TABLE audit_event ADD CONSTRAINT audit_combination CHECK ((' || substring(prior FROM 8 FOR length(prior)-8) || ') OR COALESCE((
 target_type=''DINING_SESSION'' AND target_id IS NOT NULL AND actor_account_id IS NOT NULL AND outcome=''SUCCESS'' AND
 ((action=''DINING_ENTRY'' AND reason_code IN (''ON_TIME'',''LATE'',''WALK_IN'',''EXCEPTION'')) OR
 (action IN (''DINING_PLACE_RELEASE'',''DINING_ENTRY_EXCEPTION'') AND reason_code IS NULL))),false))';
END $$;
ALTER TABLE audit_event DROP CONSTRAINT audit_target_revision;
ALTER TABLE audit_event ADD CONSTRAINT audit_target_revision CHECK (
 CASE WHEN target_type IN ('STAFF_ROLE','RESTAURANT','DINING_SESSION') AND outcome='SUCCESS'
  AND action NOT IN ('DINING_ENTRY','DINING_PLACE_RELEASE','DINING_ENTRY_EXCEPTION')
  THEN target_revision IS NOT NULL AND target_revision>=0 ELSE target_revision IS NULL END);
