-- Run in one transaction against the local fixtures.
LOCK TABLE dining_session IN SHARE ROW EXCLUSIVE MODE;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM dining_session) THEN
        RAISE EXCEPTION 'Dining sessions already exist';
    END IF;
    IF (SELECT count(*) FROM voyage_voyage WHERE status = 'ACTIVE') <> 1
        OR (SELECT count(*) FROM restaurant WHERE lower(name) IN ('fictional coral dining','fictional harbor grill')) <> 2 THEN
        RAISE EXCEPTION 'Load the fictional voyage and the demo restaurants first';
    END IF;

    WITH added AS (
    INSERT INTO dining_session (restaurant_id, voyage_id, session_date, meal_period, local_start, local_end, timezone, seats, admission_type)
    SELECT r.id, v.id, v.start_date + days.offset_days, meal.period, meal.starts, meal.ends,
        v.ship_timezone, r.default_seats, r.default_admission_type
    FROM voyage_voyage v
    CROSS JOIN LATERAL generate_series(0, v.end_date - v.start_date) AS days(offset_days)
    CROSS JOIN restaurant r
    CROSS JOIN (VALUES ('BREAKFAST', time '07:00', time '09:00'),
        ('LUNCH', time '12:00', time '14:00'), ('DINNER', time '18:00', time '20:00')) AS meal(period, starts, ends)
    -- Amendment 4: Coral Dining also has past sessions on the completed voyage. Harbor Grill has none there.
    WHERE (v.status = 'ACTIVE' AND (lower(r.name) = 'fictional coral dining'
        OR (lower(r.name) = 'fictional harbor grill' AND meal.period = 'DINNER')))
        OR (v.status = 'COMPLETED' AND lower(r.name) = 'fictional coral dining')
    RETURNING *
    )
    INSERT INTO dining_session_version(session_id,revision,snapshot,deleted)
    SELECT id,revision,to_jsonb(added),false FROM added;
END $$;
