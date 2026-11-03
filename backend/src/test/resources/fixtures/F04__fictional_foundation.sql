-- Run in one transaction. Never include this file in runtime resources.
LOCK TABLE voyage_ship, voyage_voyage, voyage_cabin, passenger_booking_group,
    passenger_passenger, passenger_cabin_assignment IN EXCLUSIVE MODE;

DO $$
DECLARE
    ship uuid := uuidv7();
    first_voyage uuid := uuidv7();
    next_voyage uuid := uuidv7();
    first_group uuid := uuidv7();
    next_group uuid := uuidv7();
    ada uuid := uuidv7();
    ben uuid := uuidv7();
    cy uuid := uuidv7();
    dee uuid := uuidv7();
    eli uuid := uuidv7();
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
        (first_voyage, ship, 'Fictional November voyage', '2026-11-03', '2026-11-07', 'ACTIVE', 'Asia/Kuala_Lumpur'),
        (next_voyage, ship, 'Fictional December voyage', '2026-12-01', '2026-12-05', 'PLANNED', 'Asia/Singapore');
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
        (eli, next_group, 'Eli', 'Fictional', '2015-05-05', true, false);
    INSERT INTO passenger_cabin_assignment (passenger_id, cabin_id, assigned_at, ended_at) VALUES
        (ada, cabin_c, '2026-11-03 08:00:00+08', '2026-11-03 09:00:00+08'),
        (ada, cabin_a, '2026-11-03 09:00:00+08', NULL),
        (ben, cabin_a, '2026-11-03 08:00:00+08', NULL),
        (cy, cabin_b, '2026-11-03 08:00:00+08', NULL),
        (dee, cabin_a, '2026-12-01 08:00:00+08', NULL);
END $$;
