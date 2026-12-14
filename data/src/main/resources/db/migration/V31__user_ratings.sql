-- Пользовательские оценки фильмов (1–5) отдельно от внешнего рейтинга Кинопоиска.
-- Агрегаты кешируются на карточке триггером, чтобы списки не джойнили таблицу оценок.

CREATE TABLE public.film_ratings (
    account_id bigint NOT NULL REFERENCES public.accounts(id) ON DELETE CASCADE,
    film_id bigint NOT NULL REFERENCES public.films(id) ON DELETE CASCADE,
    rating smallint NOT NULL CHECK (rating BETWEEN 1 AND 5),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (account_id, film_id)
);
CREATE INDEX film_ratings_film_idx ON public.film_ratings(film_id);

CREATE TABLE series.film_ratings (
    account_id bigint NOT NULL REFERENCES public.accounts(id) ON DELETE CASCADE,
    film_id bigint NOT NULL REFERENCES series.films(id) ON DELETE CASCADE,
    rating smallint NOT NULL CHECK (rating BETWEEN 1 AND 5),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (account_id, film_id)
);
CREATE INDEX film_ratings_film_idx ON series.film_ratings(film_id);

ALTER TABLE public.films ADD COLUMN user_rating_avg double precision,
    ADD COLUMN user_rating_count integer NOT NULL DEFAULT 0;
ALTER TABLE series.films ADD COLUMN user_rating_avg double precision,
    ADD COLUMN user_rating_count integer NOT NULL DEFAULT 0;

CREATE FUNCTION public.refresh_film_rating() RETURNS trigger LANGUAGE plpgsql
SET search_path TO public AS $$
DECLARE target bigint := coalesce(NEW.film_id, OLD.film_id);
BEGIN
    UPDATE films SET
        user_rating_avg=(SELECT round(avg(rating)::numeric,2)::double precision FROM film_ratings WHERE film_id=target),
        user_rating_count=(SELECT count(*)::integer FROM film_ratings WHERE film_id=target)
    WHERE id=target;
    RETURN NULL;
END $$;
CREATE TRIGGER film_rating_agg AFTER INSERT OR UPDATE OR DELETE ON public.film_ratings
FOR EACH ROW EXECUTE FUNCTION public.refresh_film_rating();

CREATE FUNCTION series.refresh_film_rating() RETURNS trigger LANGUAGE plpgsql
SET search_path TO series,public AS $$
DECLARE target bigint := coalesce(NEW.film_id, OLD.film_id);
BEGIN
    UPDATE films SET
        user_rating_avg=(SELECT round(avg(rating)::numeric,2)::double precision FROM film_ratings WHERE film_id=target),
        user_rating_count=(SELECT count(*)::integer FROM film_ratings WHERE film_id=target)
    WHERE id=target;
    RETURN NULL;
END $$;
CREATE TRIGGER film_rating_agg AFTER INSERT OR UPDATE OR DELETE ON series.film_ratings
FOR EACH ROW EXECUTE FUNCTION series.refresh_film_rating();
