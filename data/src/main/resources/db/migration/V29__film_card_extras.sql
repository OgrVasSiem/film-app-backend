-- Card extras: production countries, age rating and "where to watch online" (jsonb list of
-- {name, url, logo} from the provider; NULL when unknown).
ALTER TABLE public.films
    ADD COLUMN countries text[] NOT NULL DEFAULT '{}' CHECK (array_position(countries, NULL) IS NULL),
    ADD COLUMN age_rating text,
    ADD COLUMN watch_online jsonb;
ALTER TABLE series.films
    ADD COLUMN countries text[] NOT NULL DEFAULT '{}' CHECK (array_position(countries, NULL) IS NULL),
    ADD COLUMN age_rating text,
    ADD COLUMN watch_online jsonb;
