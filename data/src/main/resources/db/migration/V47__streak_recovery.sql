CREATE TABLE public.streak_rewards (
    account_id bigint REFERENCES public.accounts ON DELETE CASCADE,
    gap_day date NOT NULL,
    reward_id uuid NOT NULL UNIQUE DEFAULT gen_random_uuid(),
    expires_at timestamptz NOT NULL,
    confirmed_at timestamptz,
    PRIMARY KEY(account_id,gap_day)
);

-- Recovery bridges the streak only. Actual activity, weekly history and totalDays stay factual.
CREATE VIEW public.streak_calendar AS
    SELECT account_id,activity_day FROM public.account_activity_days
    UNION
    SELECT account_id,gap_day FROM public.streak_rewards WHERE confirmed_at IS NOT NULL;

CREATE FUNCTION public.run_ending(viewer bigint, last_day date) RETURNS integer LANGUAGE sql STABLE AS $$
    SELECT count(*)::integer FROM (
        SELECT activity_day,row_number() OVER (ORDER BY activity_day DESC) AS n
        FROM public.streak_calendar WHERE account_id=viewer AND activity_day<=last_day
    ) days WHERE last_day-activity_day=n-1
$$;

CREATE OR REPLACE FUNCTION public.account_streak(viewer bigint) RETURNS integer LANGUAGE sql STABLE AS $$
    SELECT public.run_ending(viewer, CASE WHEN EXISTS (
        SELECT FROM public.account_activity_days WHERE account_id=viewer AND activity_day=public.catalog_today()
    ) THEN public.catalog_today() ELSE public.catalog_today()-1 END)
$$;

CREATE FUNCTION public.streak_info(viewer bigint)
RETURNS TABLE(today date, zone text, days integer, active boolean, week text[], restored text[],
              lost integer, gap date, deadline timestamptz)
LANGUAGE sql STABLE AS $$
    WITH calendar AS (
        SELECT public.catalog_today() AS d,
               coalesce(nullif(current_setting('film.catalog_zone',true),''),'Europe/Moscow') AS tz
    ), eligible AS (
        SELECT *, CASE WHEN EXISTS (SELECT FROM public.streak_calendar
                    WHERE account_id=viewer AND activity_day=d-1)
                   THEN 0 ELSE public.run_ending(viewer,d-2) END AS previous
        FROM calendar
    )
    SELECT d,tz,public.account_streak(viewer),
        EXISTS (SELECT FROM public.account_activity_days WHERE account_id=viewer AND activity_day=d),
        public.account_active_week(viewer,d),
        ARRAY(SELECT gap_day::text FROM public.streak_rewards WHERE account_id=viewer AND confirmed_at IS NOT NULL
              AND gap_day>=date_trunc('week',d::timestamp)::date AND gap_day<=d ORDER BY gap_day),
        previous, CASE WHEN previous>0 THEN d-1 END,
        CASE WHEN previous>0 THEN (d+1)::timestamp AT TIME ZONE tz END
    FROM eligible
$$;

CREATE FUNCTION public.issue_recovery(viewer bigint, missed date) RETURNS uuid LANGUAGE plpgsql AS $$
DECLARE ticket uuid;
BEGIN
    PERFORM FROM public.accounts WHERE id=viewer FOR UPDATE;
    INSERT INTO public.streak_rewards(account_id,gap_day,expires_at)
    SELECT viewer,gap,deadline FROM public.streak_info(viewer) WHERE gap=missed AND deadline>clock_timestamp()
    ON CONFLICT(account_id,gap_day) DO UPDATE SET expires_at=public.streak_rewards.expires_at
    RETURNING reward_id INTO ticket;
    RETURN ticket;
END $$;

CREATE FUNCTION public.confirm_recovery(viewer bigint, ticket uuid) RETURNS text LANGUAGE plpgsql AS $$
DECLARE reward public.streak_rewards%ROWTYPE;
BEGIN
    SELECT * INTO reward FROM public.streak_rewards
    WHERE account_id=viewer AND reward_id=ticket FOR UPDATE;
    IF NOT FOUND THEN RETURN 'NOT_FOUND'; END IF;
    IF reward.confirmed_at IS NOT NULL THEN RETURN 'OK'; END IF;
    IF clock_timestamp()>=reward.expires_at OR reward.gap_day<>public.catalog_today()-1 THEN
        RETURN 'REWARD_EXPIRED';
    END IF;
    UPDATE public.streak_rewards SET confirmed_at=clock_timestamp() WHERE reward_id=ticket;
    RETURN 'OK';
END $$;
