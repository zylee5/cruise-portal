-- SEC-07: block status transitions out of ACTIVE on dining_reservation_attendee once a dining_entry exists.
CREATE FUNCTION guard_entered_dining_attendee() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status = 'ACTIVE' AND NEW.status <> 'ACTIVE'
            AND EXISTS (SELECT 1 FROM dining_entry WHERE attendee_id = OLD.id) THEN
        RAISE EXCEPTION 'Cannot change attendee status after dining entry is recorded';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER dining_reservation_attendee_entry_guard
    BEFORE UPDATE ON dining_reservation_attendee
    FOR EACH ROW
    EXECUTE FUNCTION guard_entered_dining_attendee();
