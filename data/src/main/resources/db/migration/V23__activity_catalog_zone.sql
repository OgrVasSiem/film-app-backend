-- Activity days and streaks previously used UTC while the catalog day uses film.catalog_zone;
-- align them so evening activity in the catalog timezone counts for the correct day.
CREATE OR REPLACE FUNCTION record_decision_day() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO account_activity_days VALUES (NEW.account_id, public.catalog_today())
    ON CONFLICT DO NOTHING;
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION account_streak(viewer bigint) RETURNS integer LANGUAGE sql STABLE AS $$
    WITH days AS (
        SELECT activity_day, max(activity_day) OVER () AS latest,
               row_number() OVER (ORDER BY activity_day DESC)::integer - 1 AS distance
        FROM account_activity_days WHERE account_id=viewer
    )
    SELECT count(*)::integer FROM days
    WHERE latest >= public.catalog_today() - 1 AND latest - activity_day = distance
$$;
