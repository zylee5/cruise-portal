-- OPS-01: audit production operator CLI actions for initial admin bootstrap, administrative permission changes, and break-glass password resets.
DO $$
DECLARE prior text;
BEGIN
 SELECT pg_get_constraintdef(oid) INTO prior FROM pg_constraint WHERE conrelid='audit_event'::regclass AND conname='audit_combination';
 ALTER TABLE audit_event DROP CONSTRAINT audit_combination;
 EXECUTE 'ALTER TABLE audit_event ADD CONSTRAINT audit_combination CHECK ((' || substring(prior FROM 8 FOR length(prior)-8) || ') OR COALESCE((
 action IN (''STAFF_OPERATOR_BOOTSTRAP'',''STAFF_OPERATOR_ADMIN_GRANT'',''STAFF_OPERATOR_ADMIN_REVOKE'',''STAFF_OPERATOR_PASSWORD_RESET'')
 AND target_type=''STAFF_ACCOUNT'' AND target_id IS NOT NULL AND actor_account_id IS NULL AND outcome=''SUCCESS'' AND reason_code IS NULL),false))';
END $$;
