
-- Keep the pin if the card is deleted, so completion survives catalogue changes.
CREATE TABLE public.daily_recommendations (
    account_id bigint NOT NULL REFERENCES public.accounts(id) ON DELETE CASCADE,
    day date NOT NULL,
    film_id bigint NOT NULL,
    source text NOT NULL CHECK (source IN ('PERSONALIZED','DISCOVERY')),
    completed boolean NOT NULL DEFAULT false,
    PRIMARY KEY (account_id,day)
);

CREATE FUNCTION public.daily_pick(viewer bigint)
RETURNS SETOF public.daily_recommendations
LANGUAGE plpgsql SET search_path TO public,public AS $$
DECLARE today date := public.catalog_today();
BEGIN
    -- Serialize selection with change_decision and concurrent GETs for this account.
    PERFORM 1 FROM public.accounts WHERE id=viewer FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;

    RETURN QUERY SELECT * FROM daily_recommendations WHERE account_id=viewer AND day=today;
    IF FOUND THEN RETURN; END IF;

    RETURN QUERY
        INSERT INTO daily_recommendations(account_id,day,film_id,source)
        SELECT viewer,today,p.film_id,CASE WHEN p.score>0 THEN 'PERSONALIZED' ELSE 'DISCOVERY' END
        FROM recommendation_pool(viewer) p ORDER BY p.score DESC,p.film_id LIMIT 1
        RETURNING *;
END $$;

CREATE FUNCTION public.decide_and_complete_daily_pick(viewer bigint,target bigint,decision text)
RETURNS boolean LANGUAGE plpgsql SET search_path TO public,public AS $$
BEGIN
    IF NOT change_decision(viewer,target,decision) THEN RETURN false; END IF;
    UPDATE daily_recommendations SET completed=true
    WHERE account_id=viewer AND day=public.catalog_today() AND film_id=target AND NOT completed;
    RETURN true;
END $$;

-- Keep the pin if the card is deleted, so completion survives catalogue changes.
CREATE TABLE series.daily_recommendations (
    account_id bigint NOT NULL REFERENCES public.accounts(id) ON DELETE CASCADE,
    day date NOT NULL,
    film_id bigint NOT NULL,
    source text NOT NULL CHECK (source IN ('PERSONALIZED','DISCOVERY')),
    completed boolean NOT NULL DEFAULT false,
    PRIMARY KEY (account_id,day)
);

CREATE FUNCTION series.daily_pick(viewer bigint)
RETURNS SETOF series.daily_recommendations
LANGUAGE plpgsql SET search_path TO series,public AS $$
DECLARE today date := public.catalog_today();
BEGIN
    -- Serialize selection with change_decision and concurrent GETs for this account.
    PERFORM 1 FROM public.accounts WHERE id=viewer FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;

    RETURN QUERY SELECT * FROM daily_recommendations WHERE account_id=viewer AND day=today;
    IF FOUND THEN RETURN; END IF;

    RETURN QUERY
        INSERT INTO daily_recommendations(account_id,day,film_id,source)
        SELECT viewer,today,p.film_id,CASE WHEN p.score>0 THEN 'PERSONALIZED' ELSE 'DISCOVERY' END
        FROM recommendation_pool(viewer) p ORDER BY p.score DESC,p.film_id LIMIT 1
        RETURNING *;
END $$;

CREATE FUNCTION series.decide_and_complete_daily_pick(viewer bigint,target bigint,decision text)
RETURNS boolean LANGUAGE plpgsql SET search_path TO series,public AS $$
BEGIN
    IF NOT change_decision(viewer,target,decision) THEN RETURN false; END IF;
    UPDATE daily_recommendations SET completed=true
    WHERE account_id=viewer AND day=public.catalog_today() AND film_id=target AND NOT completed;
    RETURN true;
END $$;
