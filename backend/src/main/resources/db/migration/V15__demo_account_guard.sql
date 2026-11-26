-- F-10.8: the cloud demo guard for the published staff accounts (F-10 contract, Decision 13).
-- The demo seeder marks the published accounts. The guard is active only with DEMO_ACCOUNT_GUARD=on in the cloud profile.
ALTER TABLE staff_account ADD COLUMN demo_guarded boolean NOT NULL DEFAULT false;

-- The audit log records each refusal.
DO $$
DECLARE prior text;
BEGIN
 SELECT pg_get_constraintdef(oid) INTO prior FROM pg_constraint WHERE conrelid='audit_event'::regclass AND conname='audit_combination';
 ALTER TABLE audit_event DROP CONSTRAINT audit_combination;
 EXECUTE 'ALTER TABLE audit_event ADD CONSTRAINT audit_combination CHECK ((' || substring(prior FROM 8 FOR length(prior)-8) || ') OR COALESCE((
 action=''DEMO_ACCOUNT_GUARD'' AND target_type IN (''STAFF_ACCOUNT'',''STAFF_ROLE'',''DINING_MENU'') AND target_id IS NOT NULL
 AND actor_account_id IS NOT NULL AND outcome=''DENIED'' AND reason_code=''DEMO_ACCOUNT_PROTECTED''),false))';
END $$;
