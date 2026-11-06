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
),false));
