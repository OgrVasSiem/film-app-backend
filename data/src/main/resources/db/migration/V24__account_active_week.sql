-- Activity days of the current catalog week (Mon-Sun) for the profile week strip.
-- The reference defaults to the catalog day; tests pass explicit dates to pin week boundaries.
CREATE FUNCTION account_active_week(viewer bigint, reference date DEFAULT public.catalog_today()) RETURNS text[] LANGUAGE sql STABLE AS $$
    SELECT coalesce(array_agg(activity_day::text ORDER BY activity_day), ARRAY[]::text[])
    FROM account_activity_days
    WHERE account_id = viewer
      AND activity_day >= date_trunc('week', reference::timestamp)::date
      AND activity_day < date_trunc('week', reference::timestamp)::date + 7
$$;
