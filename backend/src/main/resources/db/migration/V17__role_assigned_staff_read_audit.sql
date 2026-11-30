-- F-08.1: audit each read of the staff who hold a role (F-08 contract, Decision 13.5).
-- The read shows staff names, so it is audited like STAFF_ROLE_IMPACT_READ. The target is the role, and a successful read records its revision.
DO $$
DECLARE prior text;
BEGIN
 SELECT pg_get_constraintdef(oid) INTO prior FROM pg_constraint WHERE conrelid='audit_event'::regclass AND conname='audit_combination';
 ALTER TABLE audit_event DROP CONSTRAINT audit_combination;
 EXECUTE 'ALTER TABLE audit_event ADD CONSTRAINT audit_combination CHECK ((' || substring(prior FROM 8 FOR length(prior)-8) || ') OR COALESCE((
 action=''STAFF_ROLE_ASSIGNMENTS_READ'' AND target_type=''STAFF_ROLE'' AND target_id IS NOT NULL AND actor_account_id IS NOT NULL AND (
  (outcome=''SUCCESS'' AND reason_code IS NULL) OR (outcome=''DENIED'' AND reason_code=''ACCESS_DENIED''))),false))';
END $$;
