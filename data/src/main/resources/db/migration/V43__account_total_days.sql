-- Суммарный счётчик дней активности: сколько всего дней записано, независимо от
-- непрерывности текущей серии (account_streak).
CREATE FUNCTION public.account_total_days(viewer bigint) RETURNS integer LANGUAGE sql STABLE AS $$
    SELECT count(*)::integer FROM public.account_activity_days WHERE account_id=viewer
$$;
