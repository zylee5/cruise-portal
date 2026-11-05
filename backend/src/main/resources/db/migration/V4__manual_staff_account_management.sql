ALTER TABLE staff_account
 ADD COLUMN revision bigint NOT NULL DEFAULT 0 CONSTRAINT staff_revision_nonnegative CHECK (revision >= 0),
 ADD COLUMN current_identity_id uuid,
 ADD COLUMN activated_at timestamptz;
UPDATE staff_account SET activated_at=created_at WHERE state='ACTIVE';
CREATE OR REPLACE FUNCTION protect_staff_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF TG_OP = 'DELETE' OR NEW.id <> OLD.id OR NEW.staff_id <> OLD.staff_id THEN
 RAISE EXCEPTION 'Staff identifiers are immutable'; END IF;
 IF OLD.current_identity_id IS NOT NULL AND NEW.current_identity_id IS NULL THEN
 RAISE EXCEPTION 'Current staff identity is required'; END IF;
 IF OLD.activated_at IS NOT NULL AND NEW.activated_at IS DISTINCT FROM OLD.activated_at THEN
 RAISE EXCEPTION 'Initial staff activation time is immutable'; END IF;
 RETURN NEW;
END $$;

CREATE TABLE staff_identity_version (
 id uuid CONSTRAINT staff_identity_version_pk PRIMARY KEY DEFAULT uuidv7(),
 staff_account_id uuid NOT NULL CONSTRAINT staff_identity_account_fk REFERENCES staff_account(id) ON DELETE NO ACTION,
 version bigint NOT NULL CONSTRAINT staff_identity_positive_version CHECK (version > 0),
 ciphertext bytea NOT NULL,
 nonce bytea NOT NULL CONSTRAINT staff_identity_nonce_length CHECK (octet_length(nonce)=12),
 key_version text NOT NULL CONSTRAINT staff_identity_key_version CHECK (key_version='v1'),
 normalization_version integer NOT NULL CONSTRAINT staff_identity_normalization_version CHECK (normalization_version=1),
 document_digest bytea NOT NULL CONSTRAINT staff_identity_document_digest_length CHECK (octet_length(document_digest)=32),
 name_birth_digest bytea NOT NULL CONSTRAINT staff_identity_name_digest_length CHECK (octet_length(name_birth_digest)=32),
 changed_by uuid NOT NULL CONSTRAINT staff_identity_actor_fk REFERENCES staff_account(id) ON DELETE NO ACTION,
 changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CONSTRAINT staff_identity_version_unique UNIQUE(staff_account_id,version),
 CONSTRAINT staff_identity_owner_unique UNIQUE(staff_account_id,id),
 CONSTRAINT staff_identity_nonce_unique UNIQUE(key_version,nonce)
);
CREATE INDEX staff_identity_document_lookup ON staff_identity_version(document_digest);
CREATE INDEX staff_identity_name_birth_lookup ON staff_identity_version(name_birth_digest);
CREATE INDEX staff_identity_history_lookup ON staff_identity_version(staff_account_id,id DESC);
ALTER TABLE staff_account ADD CONSTRAINT staff_current_identity_owner_fk
 FOREIGN KEY(id,current_identity_id) REFERENCES staff_identity_version(staff_account_id,id)
 ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED;
CREATE FUNCTION protect_staff_identity_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Staff identity history is immutable'; END $$;
CREATE TRIGGER staff_identity_version_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON staff_identity_version
 FOR EACH STATEMENT EXECUTE FUNCTION protect_staff_identity_version();
-- Existing accounts may remain incomplete until the explicit local completion command.
CREATE FUNCTION require_new_staff_identity() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NOT EXISTS(SELECT 1 FROM staff_account WHERE id=NEW.id AND current_identity_id IS NOT NULL) THEN
 RAISE EXCEPTION 'New staff accounts require a current identity'; END IF; RETURN NULL;
END $$;
CREATE CONSTRAINT TRIGGER new_staff_identity_required AFTER INSERT ON staff_account
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION require_new_staff_identity();

ALTER TABLE staff_credential
 ADD COLUMN kind text NOT NULL DEFAULT 'PERMANENT',
 ADD COLUMN expires_at timestamptz,
 ADD CONSTRAINT staff_credential_kind CHECK (
  (kind='PERMANENT' AND expires_at IS NULL) OR (kind='TEMPORARY' AND expires_at IS NOT NULL));
ALTER TABLE staff_admin_permission DROP CONSTRAINT staff_admin_permission_permission_check;
ALTER TABLE staff_admin_permission ADD CONSTRAINT staff_admin_permission_allowed
 CHECK(permission IN ('audit.read','staff.accounts.manage'));

CREATE TABLE staff_mutation_receipt (
 id uuid CONSTRAINT staff_mutation_receipt_pk PRIMARY KEY DEFAULT uuidv7(),
 actor_account_id uuid NOT NULL CONSTRAINT staff_receipt_actor_fk REFERENCES staff_account(id) ON DELETE NO ACTION,
 client_request_id uuid NOT NULL,
 operation text NOT NULL,
 payload_digest bytea NOT NULL CONSTRAINT staff_receipt_digest_length CHECK(octet_length(payload_digest)=32),
 target_staff_id text NOT NULL CONSTRAINT staff_receipt_target_fk REFERENCES staff_account(staff_id) ON DELETE NO ACTION,
 result_status integer NOT NULL CONSTRAINT staff_receipt_success_status CHECK(result_status IN (200,201)),
 result_revision bigint NOT NULL CONSTRAINT staff_receipt_revision CHECK(result_revision >= 0),
 result_state text NOT NULL CONSTRAINT staff_receipt_state CHECK(result_state IN ('PENDING_ACTIVATION','ACTIVE','DISABLED')),
 result_warnings text[] NOT NULL DEFAULT '{}',
 credential_expires_at timestamptz,
 completed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CONSTRAINT staff_receipt_request_unique UNIQUE(actor_account_id,client_request_id)
);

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
 (action IN ('STAFF_LOCAL_IDENTITY_COMPLETE','STAFF_LOCAL_ADMIN_GRANT') AND target_type='STAFF_ACCOUNT'
  AND target_id IS NOT NULL AND actor_account_id IS NULL AND outcome='SUCCESS' AND reason_code IS NULL)
),false));
