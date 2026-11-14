CREATE TABLE dining_menu (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 restaurant_id uuid NOT NULL REFERENCES restaurant(id),
 name text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 80 AND name=btrim(name) AND name !~ '[[:cntrl:]]'),
 meal_period text NOT NULL CHECK (meal_period IN ('BREAKFAST','LUNCH','DINNER')),
 format text NOT NULL CHECK (format IN ('DISHES','FILE')),
 content jsonb NOT NULL,
 note text CHECK (char_length(note)<=300),
 revision bigint NOT NULL DEFAULT 0 CHECK (revision>=0),
 deleted_at timestamptz,
 updated_by uuid REFERENCES staff_account(id),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE UNIQUE INDEX dining_menu_name_unique ON dining_menu(restaurant_id,lower(name)) WHERE deleted_at IS NULL;
CREATE TABLE dining_menu_version (
 menu_id uuid NOT NULL REFERENCES dining_menu(id),
 revision bigint NOT NULL,
 content jsonb NOT NULL,
 note text,
 name text NOT NULL,
 meal_period text NOT NULL,
 deleted boolean NOT NULL,
 actor uuid REFERENCES staff_account(id),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(menu_id,revision)
);
CREATE INDEX dining_menu_version_time ON dining_menu_version(menu_id,created_at);
CREATE TABLE dining_permanent_menu (
 restaurant_id uuid PRIMARY KEY REFERENCES restaurant(id),
 content jsonb NOT NULL,
 revision bigint NOT NULL CHECK(revision>0),
 updated_by uuid REFERENCES staff_account(id),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE dining_permanent_menu_version (
 restaurant_id uuid NOT NULL REFERENCES restaurant(id),
 revision bigint NOT NULL,
 content jsonb NOT NULL,
 actor uuid REFERENCES staff_account(id),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(restaurant_id,revision)
);
CREATE TABLE dining_menu_plan (
 restaurant_id uuid NOT NULL REFERENCES restaurant(id),
 voyage_id uuid NOT NULL REFERENCES voyage_voyage(id),
 plan_date date NOT NULL,
 meal_period text NOT NULL CHECK(meal_period IN ('BREAKFAST','LUNCH','DINNER')),
 menu_id uuid REFERENCES dining_menu(id),
 note text CHECK(char_length(note)<=300),
 revision bigint NOT NULL CHECK(revision>0),
 updated_by uuid REFERENCES staff_account(id),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(restaurant_id,voyage_id,plan_date,meal_period)
);
CREATE INDEX dining_menu_plan_menu ON dining_menu_plan(menu_id);
CREATE FUNCTION check_dining_plan_date() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF NOT EXISTS (SELECT 1 FROM voyage_voyage WHERE id=NEW.voyage_id AND NEW.plan_date BETWEEN start_date AND end_date) THEN
  RAISE EXCEPTION 'Menu plan date is outside voyage dates';
 END IF;
 IF NEW.menu_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM dining_menu WHERE id=NEW.menu_id
   AND restaurant_id=NEW.restaurant_id AND meal_period=NEW.meal_period) THEN
  RAISE EXCEPTION 'Menu plan restaurant or meal does not match';
 END IF;
 RETURN NEW;
END $$;
CREATE TRIGGER dining_menu_plan_valid BEFORE INSERT OR UPDATE ON dining_menu_plan
 FOR EACH ROW EXECUTE FUNCTION check_dining_plan_date();
CREATE TABLE dining_menu_plan_history (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 restaurant_id uuid NOT NULL REFERENCES restaurant(id),
 voyage_id uuid NOT NULL REFERENCES voyage_voyage(id),
 plan_date date NOT NULL,
 meal_period text NOT NULL,
 revision bigint NOT NULL,
 earlier_menu_id uuid REFERENCES dining_menu(id),
 earlier_note text,
 menu_id uuid REFERENCES dining_menu(id),
 note text,
 actor uuid REFERENCES staff_account(id),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 UNIQUE(restaurant_id,voyage_id,plan_date,meal_period,revision)
);
CREATE TABLE dining_session_menu (
 session_id uuid PRIMARY KEY REFERENCES dining_session(id) ON DELETE CASCADE,
 mode text NOT NULL CHECK(mode IN ('PLANNED','CHANGED','DIFFERENT')),
 menu_id uuid REFERENCES dining_menu(id),
 changes jsonb NOT NULL,
 note text CHECK(char_length(note)<=300),
 revision bigint NOT NULL CHECK(revision>0),
 updated_by uuid REFERENCES staff_account(id),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 CHECK ((mode='DIFFERENT')=(menu_id IS NOT NULL))
);
CREATE TABLE dining_session_menu_version (
 session_id uuid NOT NULL,
 revision bigint NOT NULL,
 mode text NOT NULL,
 menu_id uuid REFERENCES dining_menu(id),
 changes jsonb NOT NULL,
 note text,
 actor uuid REFERENCES staff_account(id),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY(session_id,revision)
);
CREATE TABLE dining_menu_file (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 restaurant_id uuid NOT NULL REFERENCES restaurant(id),
 menu_id uuid NOT NULL REFERENCES dining_menu(id),
 object_key uuid NOT NULL UNIQUE,
 status text NOT NULL CHECK(status IN ('CHECKING','PASSED','FAILED','CANCELLED')),
 failure_reason text CHECK(failure_reason IN ('TOO_LARGE','UNSUPPORTED_TYPE','UNREADABLE','TOO_MANY_PAGES',
   'IMAGE_TOO_LARGE','MALWARE_FOUND','SCAN_UNAVAILABLE')),
 actor_staff_id text NOT NULL,
 original_name text NOT NULL CHECK(char_length(original_name)<=120),
 detected_type text CHECK(detected_type IN ('PDF','PNG','JPEG')),
 size_bytes bigint NOT NULL CHECK(size_bytes>=0),
 pages integer,
 sha256 bytea NOT NULL,
 actor uuid REFERENCES staff_account(id),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 checked_at timestamptz,
 started_at timestamptz,
 object_deleted_at timestamptz
);
CREATE UNIQUE INDEX dining_menu_file_check ON dining_menu_file(menu_id) WHERE status='CHECKING';
CREATE TABLE dining_menu_file_deletion (
 object_key uuid PRIMARY KEY,
 attempts integer NOT NULL DEFAULT 0,
 last_error text,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
DO $$
DECLARE tab text;
BEGIN
 FOREACH tab IN ARRAY ARRAY['dining_menu_version','dining_permanent_menu_version','dining_menu_plan_history','dining_session_menu_version'] LOOP
  EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE OR TRUNCATE ON %I FOR EACH STATEMENT EXECUTE FUNCTION protect_dining_version()',tab||'_immutable',tab);
 END LOOP;
END $$;
ALTER TABLE dining_mutation_receipt DROP CONSTRAINT dining_mutation_receipt_result_status_check;
ALTER TABLE dining_mutation_receipt ADD CHECK(result_status IN (200,201,202,204));
-- Preserve all earlier audit combinations and extend the constraint for menu operations.
DO $$
DECLARE prior text;
BEGIN
 SELECT pg_get_constraintdef(oid) INTO prior FROM pg_constraint WHERE conrelid='audit_event'::regclass AND conname='audit_combination';
 ALTER TABLE audit_event DROP CONSTRAINT audit_combination;
 EXECUTE 'ALTER TABLE audit_event ADD CONSTRAINT audit_combination CHECK ((' || substring(prior FROM 8 FOR length(prior)-8) || ') OR COALESCE((
 target_id IS NOT NULL AND actor_account_id IS NOT NULL AND
 ((outcome=''SUCCESS'' AND reason_code IS NULL AND
 ((action IN (''MENU_CREATE'',''MENU_CHANGE'',''MENU_DELETE'') AND target_type=''DINING_MENU'') OR
 (action IN (''MENU_PLAN_SET'',''MENU_PLAN_REMOVE'',''MENU_ROTATION_APPLY'') AND target_type=''DINING_MENU_PLAN'') OR
 (action=''PERMANENT_MENU_CHANGE'' AND target_type=''DINING_PERMANENT_MENU'') OR
 (action=''SESSION_MENU_CHANGE'' AND target_type=''DINING_SESSION_MENU'') OR
 (action IN (''MENU_FILE_UPLOAD'',''MENU_FILE_PUBLISH'') AND target_type=''DINING_MENU_FILE''))) OR
 (action=''MENU_FILE_REJECT'' AND target_type=''DINING_MENU_FILE'' AND outcome=''FAILURE'' AND
 reason_code IN (''TOO_LARGE'',''UNSUPPORTED_TYPE'',''UNREADABLE'',''TOO_MANY_PAGES'',''IMAGE_TOO_LARGE'',''MALWARE_FOUND'',''SCAN_UNAVAILABLE'')))) ,false))';
END $$;
