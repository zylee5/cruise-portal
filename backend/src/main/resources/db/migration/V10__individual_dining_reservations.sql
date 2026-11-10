CREATE TABLE dining_reservation (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 session_id uuid NOT NULL REFERENCES dining_session(id) ON DELETE NO ACTION,
 created_by uuid NOT NULL REFERENCES passenger_passenger(id) ON DELETE NO ACTION,
 manager_id uuid NOT NULL REFERENCES passenger_passenger(id) ON DELETE NO ACTION,
 status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','CANCELLED')),
 revision bigint NOT NULL DEFAULT 0 CHECK (revision >= 0),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 cancelled_at timestamptz,
 UNIQUE (id,session_id),
 CHECK ((status = 'CANCELLED') = (cancelled_at IS NOT NULL))
);
CREATE INDEX dining_reservation_session ON dining_reservation(session_id);
CREATE INDEX dining_reservation_manager ON dining_reservation(manager_id);

CREATE SEQUENCE dining_attendee_added_order;
CREATE TABLE dining_reservation_attendee (
 id uuid PRIMARY KEY DEFAULT uuidv7(),
 reservation_id uuid NOT NULL,
 session_id uuid NOT NULL,
 passenger_id uuid NOT NULL REFERENCES passenger_passenger(id) ON DELETE NO ACTION,
 status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','REMOVED','CANCELLED')),
 added_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 added_order bigint NOT NULL DEFAULT nextval('dining_attendee_added_order'),
 removed_at timestamptz,
 CONSTRAINT dining_attendee_session_consistent FOREIGN KEY (reservation_id,session_id)
  REFERENCES dining_reservation(id,session_id) ON DELETE NO ACTION
);
ALTER SEQUENCE dining_attendee_added_order OWNED BY dining_reservation_attendee.added_order;
CREATE UNIQUE INDEX dining_attendee_active_session_passenger
 ON dining_reservation_attendee(session_id,passenger_id) WHERE status='ACTIVE';
CREATE INDEX dining_attendee_reservation ON dining_reservation_attendee(reservation_id,added_order);
CREATE INDEX dining_attendee_passenger ON dining_reservation_attendee(passenger_id) WHERE status='ACTIVE';

CREATE TABLE dining_reservation_history (
 reservation_id uuid NOT NULL REFERENCES dining_reservation(id) ON DELETE NO ACTION,
 revision bigint NOT NULL CHECK (revision >= 0),
 action text NOT NULL,
 actor_passenger_id uuid REFERENCES passenger_passenger(id) ON DELETE NO ACTION,
 snapshot jsonb NOT NULL,
 changed_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY (reservation_id,revision)
);
CREATE TRIGGER dining_reservation_history_immutable
 BEFORE UPDATE OR DELETE OR TRUNCATE ON dining_reservation_history
 FOR EACH STATEMENT EXECUTE FUNCTION protect_dining_version();

CREATE TABLE dining_passenger_receipt (
 passenger_id uuid NOT NULL REFERENCES passenger_passenger(id) ON DELETE NO ACTION,
 mutation_id uuid NOT NULL,
 operation text NOT NULL,
 payload_digest bytea NOT NULL,
 result_status integer NOT NULL CHECK (result_status IN (200,201,204)),
 result_body jsonb NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 PRIMARY KEY (passenger_id,mutation_id)
);
