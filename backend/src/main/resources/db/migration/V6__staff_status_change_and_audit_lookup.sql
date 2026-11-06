CREATE TABLE staff_status_change (
 id uuid CONSTRAINT staff_status_change_pk PRIMARY KEY DEFAULT uuidv7(),
 staff_account_id uuid NOT NULL CONSTRAINT staff_status_account_fk REFERENCES staff_account(id) ON DELETE NO ACTION,
 from_state text NOT NULL,
 to_state text NOT NULL,
 reason text,
 changed_by uuid NOT NULL CONSTRAINT staff_status_actor_fk REFERENCES staff_account(id) ON DELETE NO ACTION,
 changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CONSTRAINT staff_status_transition CHECK(
  (from_state IN ('ACTIVE','PENDING_ACTIVATION') AND to_state='DISABLED' AND reason IS NOT NULL
   AND char_length(reason) BETWEEN 1 AND 500 AND reason ~ '\S' AND reason !~ '[\u0001-\u001f\u007f-\u009f]') OR
  (from_state='DISABLED' AND to_state IN ('ACTIVE','PENDING_ACTIVATION') AND reason IS NULL))
);
CREATE INDEX staff_status_change_lookup ON staff_status_change(staff_account_id,id DESC);
CREATE FUNCTION protect_staff_status_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Staff status history is immutable'; END $$;
CREATE TRIGGER staff_status_change_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON staff_status_change
 FOR EACH STATEMENT EXECUTE FUNCTION protect_staff_status_change();

CREATE INDEX audit_event_latest_lookup ON audit_event(action,target_id,id DESC);
