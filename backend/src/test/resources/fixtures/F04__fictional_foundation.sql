-- Run in one transaction. Never include this file in runtime resources.
LOCK TABLE voyage_ship, voyage_voyage, voyage_cabin, passenger_booking_group,
    passenger_passenger, passenger_cabin_assignment IN EXCLUSIVE MODE;

DO $$
DECLARE
    ship uuid := uuidv7();
    first_voyage uuid := uuidv7();
    next_voyage uuid := uuidv7();
    past_voyage uuid := uuidv7();
    first_group uuid := uuidv7();
    next_group uuid := uuidv7();
    ada uuid := uuidv7();
    ben uuid := uuidv7();
    cy uuid := uuidv7();
    dee uuid := uuidv7();
    eli uuid := uuidv7();
    faye uuid := uuidv7();
    gus uuid := uuidv7();
    active_timezone text := 'Asia/Kuala_Lumpur';
    planned_timezone text := 'Asia/Singapore';
    active_start date := (transaction_timestamp() AT TIME ZONE active_timezone)::date - 1;
    planned_start date := (transaction_timestamp() AT TIME ZONE planned_timezone)::date + 25;
    -- R-01 Amendment 4: a completed voyage with no booking groups, for read-only dining sessions.
    completed_start date := (transaction_timestamp() AT TIME ZONE active_timezone)::date - 35;
    cabin_a uuid := uuidv7();
    cabin_b uuid := uuidv7();
    cabin_c uuid := uuidv7();
BEGIN
    IF EXISTS (SELECT 1 FROM voyage_ship)
        OR EXISTS (SELECT 1 FROM voyage_voyage)
        OR EXISTS (SELECT 1 FROM voyage_cabin)
        OR EXISTS (SELECT 1 FROM passenger_booking_group)
        OR EXISTS (SELECT 1 FROM passenger_passenger)
        OR EXISTS (SELECT 1 FROM passenger_cabin_assignment) THEN
        RAISE EXCEPTION 'F-04 fixtures require an empty foundation dataset';
    END IF;

    INSERT INTO voyage_ship (id, name) VALUES (ship, 'Fictional Demonstrator');
    INSERT INTO voyage_voyage (id, ship_id, name, start_date, end_date, status, ship_timezone) VALUES
        (first_voyage, ship, 'Fictional November voyage', active_start, active_start + 4, 'ACTIVE', active_timezone),
        (next_voyage, ship, 'Fictional December voyage', planned_start, planned_start + 4, 'PLANNED', planned_timezone),
        (past_voyage, ship, 'Fictional October voyage', completed_start, completed_start + 4, 'COMPLETED', active_timezone);
    INSERT INTO voyage_cabin (id, ship_id, label) VALUES
        (cabin_a, ship, 'DEMO-101'), (cabin_b, ship, 'DEMO-102'), (cabin_c, ship, 'DEMO-103');
    INSERT INTO passenger_booking_group (id, voyage_id, booking_reference, primary_passenger_id) VALUES
        (first_group, first_voyage, 'FICTIONAL-NOV-001', ada),
        (next_group, next_voyage, 'FICTIONAL-DEC-001', dee);
    INSERT INTO passenger_passenger
        (id, booking_group_id, given_name, surname, birth_date, participation_active, onboard) VALUES
        (ada, first_group, 'Ada', 'Fictional', '1990-01-01', true, true),
        (ben, first_group, 'Ben', 'Fictional', '1992-02-02', true, false),
        (cy, first_group, 'Cy', 'Fictional', '2016-03-03', false, false),
        (dee, next_group, 'Dee', 'Fictional', '1985-04-04', true, true),
        (eli, next_group, 'Eli', 'Fictional', '2015-05-05', true, false),
        (faye, first_group, 'Faye', 'Fictional', '1988-06-06', true, true),
        (gus, first_group, 'Gus', 'Fictional', (active_start - interval '10 years')::date, true, true);
    INSERT INTO passenger_cabin_assignment (passenger_id, cabin_id, assigned_at, ended_at) VALUES
        (ada, cabin_c, (active_start + time '08:00') AT TIME ZONE active_timezone, (active_start + time '09:00') AT TIME ZONE active_timezone),
        (ada, cabin_a, (active_start + time '09:00') AT TIME ZONE active_timezone, NULL),
        (ben, cabin_a, (active_start + time '08:00') AT TIME ZONE active_timezone, NULL),
        (cy, cabin_b, (active_start + time '08:00') AT TIME ZONE active_timezone, NULL),
        (dee, cabin_a, (planned_start + time '08:00') AT TIME ZONE planned_timezone, NULL),
        (faye, cabin_b, (active_start + time '08:00') AT TIME ZONE active_timezone, NULL),
        (gus, cabin_b, (active_start + time '08:00') AT TIME ZONE active_timezone, NULL);
END $$;
