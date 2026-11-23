-- D-01.1: staff can remove a ready replacement file that they do not publish, so it no longer shows.
-- A new file menu's file is checked before the menu exists. The file gets its menu when staff save the menu.
ALTER TABLE dining_menu_file ALTER COLUMN menu_id DROP NOT NULL;
ALTER TABLE dining_menu_file ADD COLUMN dismissed_at timestamptz, ADD COLUMN dismissed_by uuid REFERENCES staff_account(id),
  ADD CONSTRAINT dining_menu_file_dismiss CHECK ((dismissed_at IS NULL AND dismissed_by IS NULL) OR (status='PASSED' AND dismissed_at IS NOT NULL AND dismissed_by IS NOT NULL));
DO $$
DECLARE prior text;
BEGIN
 SELECT pg_get_constraintdef(oid) INTO prior FROM pg_constraint WHERE conrelid='audit_event'::regclass AND conname='audit_combination';
 ALTER TABLE audit_event DROP CONSTRAINT audit_combination;
 EXECUTE 'ALTER TABLE audit_event ADD CONSTRAINT audit_combination CHECK ((' || substring(prior FROM 8 FOR length(prior)-8) || ') OR COALESCE((
 action=''MENU_FILE_DISMISS'' AND target_type=''DINING_MENU_FILE'' AND target_id IS NOT NULL AND actor_account_id IS NOT NULL
 AND outcome=''SUCCESS'' AND reason_code IS NULL),false))';
END $$;
