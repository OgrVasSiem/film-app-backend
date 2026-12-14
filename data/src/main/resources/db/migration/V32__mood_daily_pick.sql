-- «Что смотрим вечером?»: подбор одиночной рекомендации по настроению.
-- Настроение фиксируется на сутки отдельно для каждого (account, day, mood); mood='' — прежнее поведение.
ALTER TABLE public.daily_recommendations ADD COLUMN mood text NOT NULL DEFAULT '';
ALTER TABLE public.daily_recommendations ADD COLUMN because_film_id bigint;
ALTER TABLE public.daily_recommendations DROP CONSTRAINT daily_recommendations_pkey;
ALTER TABLE public.daily_recommendations ADD PRIMARY KEY (account_id, day, mood);
ALTER TABLE series.daily_recommendations ADD COLUMN mood text NOT NULL DEFAULT '';
ALTER TABLE series.daily_recommendations ADD COLUMN because_film_id bigint;
ALTER TABLE series.daily_recommendations DROP CONSTRAINT daily_recommendations_pkey;
ALTER TABLE series.daily_recommendations ADD PRIMARY KEY (account_id, day, mood);

-- Жанры настроений (нормализованные нижнерегистровые жанры провайдера). Пустой список = любое настроение.
CREATE FUNCTION public.mood_genres(m text) RETURNS text[] LANGUAGE sql IMMUTABLE AS $$
    SELECT CASE m
        WHEN 'GRIPPING' THEN ARRAY['боевик','триллер','приключения','детектив','криминал']
        WHEN 'COZY' THEN ARRAY['семейный','мелодрама','комедия','фэнтези']
        WHEN 'FUNNY' THEN ARRAY['комедия']
        WHEN 'EMOTIONAL' THEN ARRAY['драма','мелодрама','военный','биография']
        WHEN 'DARK' THEN ARRAY['ужасы','триллер','нуар','детектив']
        WHEN 'SMART' THEN ARRAY['фантастика','детектив','документальный','драма','биография']
        WHEN 'EPIC' THEN ARRAY['фантастика','фэнтези','боевик','приключения','военный','история']
        ELSE ARRAY[]::text[] END
$$;

DROP FUNCTION public.daily_pick(bigint);
CREATE FUNCTION public.daily_pick(viewer bigint, m text DEFAULT '')
RETURNS SETOF public.daily_recommendations
LANGUAGE plpgsql SET search_path TO public AS $$
DECLARE
    today date := public.catalog_today();
    picked bigint;
    src text;
    because bigint;
    picked_genres text[];
BEGIN
    -- Serialize selection with change_decision and concurrent GETs for this account.
    PERFORM 1 FROM public.accounts WHERE id=viewer FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;

    RETURN QUERY SELECT * FROM daily_recommendations d WHERE d.account_id=viewer AND d.day=today AND d.mood=m;
    IF FOUND THEN RETURN; END IF;

    SELECT p.film_id, CASE WHEN p.score>0 THEN 'PERSONALIZED' ELSE 'DISCOVERY' END
    INTO picked, src
    FROM recommendation_pool(viewer) p JOIN films f ON f.id=p.film_id
    WHERE m='' OR EXISTS(SELECT 1 FROM unnest(normalized_genres(f.genres)) g WHERE g=ANY(public.mood_genres(m)))
    ORDER BY p.score DESC, p.film_id LIMIT 1;

    IF picked IS NULL THEN RETURN; END IF;

    IF src='PERSONALIZED' THEN
        SELECT normalized_genres(f2.genres) INTO picked_genres FROM films f2 WHERE f2.id=picked;
        -- «Потому что вы посмотрели …»: позитивная карточка с наибольшим жанровым пересечением.
        SELECT l.film_id INTO because
        FROM film_library l JOIN films lf ON lf.id=l.film_id
        WHERE l.account_id=viewer AND l.positive AND lf.id<>picked
        ORDER BY (SELECT count(*) FROM unnest(normalized_genres(lf.genres)) g
                  WHERE g=ANY(picked_genres) AND (m='' OR g=ANY(public.mood_genres(m)))) DESC,
                 l.updated_at DESC, l.film_id
        LIMIT 1;
    END IF;

    RETURN QUERY
        INSERT INTO daily_recommendations(account_id,day,film_id,source,mood,because_film_id)
        VALUES(viewer,today,picked,src,m,because)
        ON CONFLICT (account_id,day,mood) DO NOTHING
        RETURNING *;
    IF NOT FOUND THEN
        RETURN QUERY SELECT * FROM daily_recommendations d WHERE d.account_id=viewer AND d.day=today AND d.mood=m;
    END IF;
END $$;

DROP FUNCTION series.daily_pick(bigint);
CREATE FUNCTION series.daily_pick(viewer bigint, m text DEFAULT '')
RETURNS SETOF series.daily_recommendations
LANGUAGE plpgsql SET search_path TO series,public AS $$
DECLARE
    today date := public.catalog_today();
    picked bigint;
    src text;
    because bigint;
    picked_genres text[];
BEGIN
    PERFORM 1 FROM public.accounts WHERE id=viewer FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;

    RETURN QUERY SELECT * FROM daily_recommendations d WHERE d.account_id=viewer AND d.day=today AND d.mood=m;
    IF FOUND THEN RETURN; END IF;

    SELECT p.film_id, CASE WHEN p.score>0 THEN 'PERSONALIZED' ELSE 'DISCOVERY' END
    INTO picked, src
    FROM recommendation_pool(viewer) p JOIN films f ON f.id=p.film_id
    WHERE m='' OR EXISTS(SELECT 1 FROM unnest(normalized_genres(f.genres)) g WHERE g=ANY(public.mood_genres(m)))
    ORDER BY p.score DESC, p.film_id LIMIT 1;

    IF picked IS NULL THEN RETURN; END IF;

    IF src='PERSONALIZED' THEN
        SELECT normalized_genres(f2.genres) INTO picked_genres FROM films f2 WHERE f2.id=picked;
        SELECT l.film_id INTO because
        FROM film_library l JOIN films lf ON lf.id=l.film_id
        WHERE l.account_id=viewer AND l.positive AND lf.id<>picked
        ORDER BY (SELECT count(*) FROM unnest(normalized_genres(lf.genres)) g
                  WHERE g=ANY(picked_genres) AND (m='' OR g=ANY(public.mood_genres(m)))) DESC,
                 l.updated_at DESC, l.film_id
        LIMIT 1;
    END IF;

    RETURN QUERY
        INSERT INTO daily_recommendations(account_id,day,film_id,source,mood,because_film_id)
        VALUES(viewer,today,picked,src,m,because)
        ON CONFLICT (account_id,day,mood) DO NOTHING
        RETURNING *;
    IF NOT FOUND THEN
        RETURN QUERY SELECT * FROM daily_recommendations d WHERE d.account_id=viewer AND d.day=today AND d.mood=m;
    END IF;
END $$;
