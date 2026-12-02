-- SEC-09: allow STAFF_PASSWORD_CHANGE failure audit events and limit unattached CHECKING menu uploads to 1 per restaurant.
DO $$
DECLARE prior text;
BEGIN
 SELECT pg_get_constraintdef(oid) INTO prior FROM pg_constraint WHERE conrelid='audit_event'::regclass AND conname='audit_combination';
 ALTER TABLE audit_event DROP CONSTRAINT audit_combination;
 EXECUTE 'ALTER TABLE audit_event ADD CONSTRAINT audit_combination CHECK ((' || substring(prior FROM 8 FOR length(prior)-8) || ') OR COALESCE((
 action=''STAFF_PASSWORD_CHANGE'' AND target_type=''STAFF_ACCOUNT'' AND target_id IS NOT NULL
 AND actor_account_id IS NOT NULL AND outcome=''FAILURE'' AND reason_code=''INVALID_CREDENTIALS''),false))';
END $$;

CREATE UNIQUE INDEX dining_menu_file_restaurant_check
    ON dining_menu_file(restaurant_id)
    WHERE menu_id IS NULL AND status = 'CHECKING';
