CREATE TABLE voyage_ship (
    id uuid CONSTRAINT voyage_ship_pk PRIMARY KEY DEFAULT uuidv7(),
    name text NOT NULL CONSTRAINT voyage_ship_name_nonblank CHECK (name ~ '[^[:space:]]'),
    singleton boolean NOT NULL DEFAULT true
        CONSTRAINT voyage_ship_singleton_true CHECK (singleton)
        CONSTRAINT voyage_ship_singleton_unique UNIQUE
);

CREATE TABLE voyage_voyage (
    id uuid CONSTRAINT voyage_voyage_pk PRIMARY KEY DEFAULT uuidv7(),
    ship_id uuid NOT NULL CONSTRAINT voyage_voyage_ship_fk REFERENCES voyage_ship(id) ON DELETE NO ACTION,
    name text NOT NULL CONSTRAINT voyage_voyage_name_nonblank CHECK (name ~ '[^[:space:]]'),
    start_date date NOT NULL,
    end_date date NOT NULL,
    status text NOT NULL CONSTRAINT voyage_voyage_status_valid CHECK (status IN ('PLANNED', 'ACTIVE', 'COMPLETED')),
    ship_timezone text NOT NULL CONSTRAINT voyage_voyage_timezone_nonblank CHECK (ship_timezone ~ '[^[:space:]]'),
    CONSTRAINT voyage_voyage_dates_valid CHECK (end_date >= start_date)
);
CREATE INDEX voyage_voyage_ship_idx ON voyage_voyage(ship_id);

CREATE TABLE voyage_cabin (
    id uuid CONSTRAINT voyage_cabin_pk PRIMARY KEY DEFAULT uuidv7(),
    ship_id uuid NOT NULL CONSTRAINT voyage_cabin_ship_fk REFERENCES voyage_ship(id) ON DELETE NO ACTION,
    label text NOT NULL CONSTRAINT voyage_cabin_label_nonblank CHECK (label ~ '[^[:space:]]'),
    CONSTRAINT voyage_cabin_ship_label_unique UNIQUE (ship_id, label)
);

CREATE TABLE passenger_booking_group (
    id uuid CONSTRAINT passenger_booking_group_pk PRIMARY KEY DEFAULT uuidv7(),
    voyage_id uuid NOT NULL CONSTRAINT passenger_booking_group_voyage_fk REFERENCES voyage_voyage(id) ON DELETE NO ACTION,
    booking_reference text NOT NULL
        CONSTRAINT passenger_booking_group_reference_nonblank CHECK (booking_reference ~ '[^[:space:]]')
        CONSTRAINT passenger_booking_group_reference_unique UNIQUE,
    primary_passenger_id uuid NOT NULL
);
CREATE INDEX passenger_booking_group_voyage_idx ON passenger_booking_group(voyage_id);

CREATE TABLE passenger_passenger (
    id uuid CONSTRAINT passenger_passenger_pk PRIMARY KEY DEFAULT uuidv7(),
    booking_group_id uuid NOT NULL
        CONSTRAINT passenger_passenger_group_fk REFERENCES passenger_booking_group(id) ON DELETE NO ACTION,
    given_name text NOT NULL CONSTRAINT passenger_passenger_given_name_nonblank CHECK (given_name ~ '[^[:space:]]'),
    surname text NOT NULL CONSTRAINT passenger_passenger_surname_nonblank CHECK (surname ~ '[^[:space:]]'),
    birth_date date NOT NULL,
    participation_active boolean NOT NULL,
    onboard boolean NOT NULL,
    CONSTRAINT passenger_passenger_group_id_unique UNIQUE (booking_group_id, id)
);

ALTER TABLE passenger_booking_group ADD CONSTRAINT passenger_booking_group_primary_member_fk
    FOREIGN KEY (id, primary_passenger_id) REFERENCES passenger_passenger(booking_group_id, id)
    ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE passenger_cabin_assignment (
    id uuid CONSTRAINT passenger_cabin_assignment_pk PRIMARY KEY DEFAULT uuidv7(),
    passenger_id uuid NOT NULL
        CONSTRAINT passenger_cabin_assignment_passenger_fk REFERENCES passenger_passenger(id) ON DELETE NO ACTION,
    cabin_id uuid NOT NULL CONSTRAINT passenger_cabin_assignment_cabin_fk REFERENCES voyage_cabin(id) ON DELETE NO ACTION,
    assigned_at timestamptz NOT NULL,
    ended_at timestamptz,
    CONSTRAINT passenger_cabin_assignment_interval_valid CHECK (ended_at > assigned_at)
);
CREATE INDEX passenger_cabin_assignment_passenger_idx ON passenger_cabin_assignment(passenger_id);
CREATE INDEX passenger_cabin_assignment_cabin_idx ON passenger_cabin_assignment(cabin_id);
CREATE UNIQUE INDEX passenger_cabin_assignment_one_active_idx
    ON passenger_cabin_assignment(passenger_id) WHERE ended_at IS NULL;
CREATE INDEX passenger_cabin_assignment_current_occupants_idx
    ON passenger_cabin_assignment(cabin_id, passenger_id) WHERE ended_at IS NULL;
