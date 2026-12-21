CREATE TABLE public.evening_moods (
    mood text PRIMARY KEY CHECK (mood IN ('GRIPPING','COZY','FUNNY','EMOTIONAL','DARK','SMART','EPIC')),
    genre_weights jsonb NOT NULL CHECK (jsonb_typeof(genre_weights)='object'
        AND NOT jsonb_path_exists(genre_weights, '$.* ? (@.type() != "number" || @ < -1 || @ > 1)')),
    keywords text[] NOT NULL
);

INSERT INTO public.evening_moods VALUES
('GRIPPING','{"боевик":1,"триллер":1,"детектив":0.9,"криминал":0.7,"приключения":0.5,"мелодрама":-0.35,"детский":-0.5}',ARRAY['погон','заложник','расслед','опасност']),
('COZY','{"семейный":1,"мультфильм":0.9,"мелодрама":0.9,"комедия":0.45,"фэнтези":0.4,"ужасы":-1,"криминал":-0.7,"триллер":-0.8}',ARRAY['рождеств','домой','дружб','новогод']),
('FUNNY','{"комедия":1,"семейный":0.35,"мультфильм":0.35,"ужасы":-0.65,"трагедия":-0.8,"военный":-0.65}',ARRAY['смешн','забавн','нелеп','курьёз']),
('EMOTIONAL','{"драма":1,"мелодрама":1,"биография":0.6,"военный":0.4,"семейный":0.3,"боевик":-0.45,"ужасы":-0.5}',ARRAY['потер','любов','разлук','судьб']),
('DARK','{"ужасы":1,"нуар":1,"фильм-нуар":1,"триллер":0.85,"детектив":0.5,"криминал":0.45,"семейный":-1,"комедия":-0.5}',ARRAY['кошмар','мрачн','призрак','убийц']),
('SMART','{"фантастика":0.85,"детектив":1,"документальный":1,"биография":0.7,"драма":0.35,"история":0.4,"боевик":-0.35,"детский":-0.4}',ARRAY['загадк','парадокс','эксперимент','учёный','головолом']),
('EPIC','{"фэнтези":1,"приключения":1,"фантастика":1,"боевик":0.5,"история":0.5,"военный":0.5,"мелодрама":-0.65,"комедия":-0.45}',ARRAY['импери','битв','вселенн','королевств','сражен']);

-- Keep the identity even if the catalog entry is subsequently removed.
ALTER TABLE public.daily_recommendations ADD COLUMN provider_id bigint;
ALTER TABLE series.daily_recommendations ADD COLUMN provider_id bigint;
UPDATE public.daily_recommendations d SET provider_id=f.poiskkino_id FROM public.films f WHERE d.film_id=f.id;
UPDATE series.daily_recommendations d SET provider_id=f.poiskkino_id FROM series.films f WHERE d.film_id=f.id;
CREATE TABLE public.evening_batches (
    account_id bigint REFERENCES public.accounts(id) ON DELETE CASCADE,
    catalog name NOT NULL,
    day date NOT NULL,
    PRIMARY KEY(account_id,catalog,day)
);

-- A decision can come from a different pack containing a duplicate provider card.
CREATE OR REPLACE FUNCTION public.decide_and_complete_daily_pick(viewer bigint,target bigint,decision text)
RETURNS boolean LANGUAGE plpgsql SET search_path TO public,public AS $$
BEGIN
    IF NOT change_decision(viewer,target,decision) THEN RETURN false; END IF;
    UPDATE daily_recommendations SET completed=true
    WHERE account_id=viewer AND day=public.catalog_today() AND NOT completed
      AND (film_id=target OR provider_id=(SELECT poiskkino_id FROM films WHERE id=target));
    RETURN true;
END $$;
CREATE OR REPLACE FUNCTION series.decide_and_complete_daily_pick(viewer bigint,target bigint,decision text)
RETURNS boolean LANGUAGE plpgsql SET search_path TO series,public AS $$
BEGIN
    IF NOT change_decision(viewer,target,decision) THEN RETURN false; END IF;
    UPDATE daily_recommendations SET completed=true
    WHERE account_id=viewer AND day=public.catalog_today() AND NOT completed
      AND (film_id=target OR provider_id=(SELECT poiskkino_id FROM films WHERE id=target));
    RETURN true;
END $$;
