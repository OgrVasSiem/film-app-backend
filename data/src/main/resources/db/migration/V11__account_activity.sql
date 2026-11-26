CREATE TABLE account_activity_days (
    account_id bigint NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    activity_day date NOT NULL,
    PRIMARY KEY (account_id, activity_day)
);
CREATE FUNCTION record_decision_day() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO account_activity_days VALUES (NEW.account_id,(now() AT TIME ZONE 'UTC')::date)
    ON CONFLICT DO NOTHING;
    RETURN NEW;
END $$;
CREATE TRIGGER record_activity AFTER INSERT OR UPDATE OF status ON film_library
FOR EACH ROW EXECUTE FUNCTION record_decision_day();

CREATE FUNCTION account_streak(viewer bigint) RETURNS integer LANGUAGE sql STABLE AS $$
    WITH days AS (
        SELECT activity_day, max(activity_day) OVER () AS latest,
               row_number() OVER (ORDER BY activity_day DESC)::integer - 1 AS distance
        FROM account_activity_days WHERE account_id=viewer
    )
    SELECT count(*)::integer FROM days
    WHERE latest >= (now() AT TIME ZONE 'UTC')::date - 1 AND latest - activity_day = distance
$$;
