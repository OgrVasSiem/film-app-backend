ALTER TABLE public.films ADD COLUMN rating_kp double precision, ADD COLUMN votes_kp bigint,
 ADD COLUMN premiere_world date, ADD COLUMN provider_status text, ADD COLUMN metadata_checked_at timestamptz;
CREATE OR REPLACE FUNCTION recommendation_pool(viewer bigint)
RETURNS TABLE(film_id bigint, score numeric) LANGUAGE sql STABLE AS $$
 WITH votes AS (
   SELECT DISTINCT ON (f.poiskkino_id, CASE WHEN f.poiskkino_id IS NULL THEN f.id END)
     normalized_genres(f.genres) genres, f.release_year FROM film_library l JOIN films f ON f.id=l.film_id
   WHERE l.account_id=viewer AND l.positive ORDER BY f.poiskkino_id,
     CASE WHEN f.poiskkino_id IS NULL THEN f.id END,l.updated_at DESC,f.id
 ), weights AS (
   SELECT g,sum(1::numeric/cardinality(v.genres)) weight FROM votes v,unnest(v.genres) g GROUP BY g
 ), candidates AS (
   SELECT DISTINCT ON (f.poiskkino_id, CASE WHEN f.poiskkino_id IS NULL THEN f.id END)
      f.id,f.release_year,normalized_genres(f.genres) genres
   FROM films f WHERE NOT film_is_decided(viewer,f) AND EXISTS(
      SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
      JOIN accounts a ON a.id=viewer WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium))
   ORDER BY f.poiskkino_id,CASE WHEN f.poiskkino_id IS NULL THEN f.id END,f.id
 )
 SELECT c.id,coalesce((SELECT sum(w.weight) FROM unnest(c.genres) AS candidate_genre(name) JOIN weights w ON w.g=candidate_genre.name)
                      /nullif(cardinality(c.genres),0),0) * (1 + 0.15 * coalesce((SELECT avg(1::numeric/(1+abs(c.release_year-v.release_year))) FROM votes v),0)) FROM candidates c
$$;

CREATE SCHEMA series;
SET LOCAL search_path TO series, public;
CREATE TABLE films (LIKE public.films INCLUDING ALL);
ALTER TABLE films ADD COLUMN content_type text GENERATED ALWAYS AS ('series'::text) STORED;
ALTER TABLE public.films ADD COLUMN content_type text GENERATED ALWAYS AS ('films'::text) STORED;
CREATE TABLE film_packs (LIKE public.film_packs INCLUDING ALL);
CREATE TABLE pack_films (
    pack_id BIGINT NOT NULL REFERENCES film_packs(id) ON DELETE CASCADE,
    film_id BIGINT NOT NULL REFERENCES films(id) ON DELETE CASCADE,
    position INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (pack_id, film_id)
);
CREATE INDEX pack_films_film_idx ON pack_films (film_id);

CREATE TABLE film_library (
    account_id BIGINT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    film_id BIGINT NOT NULL REFERENCES films(id) ON DELETE CASCADE,
    status TEXT NOT NULL CHECK (status IN ('WILL_WATCH', 'WONT_WATCH', 'WATCHED')),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (account_id, film_id)
);
CREATE INDEX film_library_status_idx ON film_library (account_id, status, updated_at DESC);
ALTER TABLE film_library ADD COLUMN positive BOOLEAN NOT NULL DEFAULT false;
CREATE VIEW incomplete_pack_films AS
SELECT pf.pack_id, f.id AS film_id, f.title
FROM pack_films pf JOIN films f ON f.id = pf.film_id
WHERE nullif(trim(f.title), '') IS NULL OR f.release_year IS NULL
   OR nullif(trim(f.description), '') IS NULL
   OR coalesce(f.poster_url, '') !~ '^/api/v1/posters/[0-9a-f]{64}\.jpg$';
CREATE VIEW visible_film_packs AS
SELECT p.* FROM film_packs p WHERE p.is_published
AND EXISTS (SELECT 1 FROM pack_films pf WHERE pf.pack_id = p.id)
AND NOT EXISTS (SELECT 1 FROM incomplete_pack_films i WHERE i.pack_id = p.id);

CREATE FUNCTION film_is_decided(viewer BIGINT, candidate films) RETURNS BOOLEAN
LANGUAGE SQL STABLE AS $$
    SELECT EXISTS (
        SELECT 1 FROM film_library l JOIN films chosen ON chosen.id=l.film_id
        WHERE l.account_id=viewer AND
          (chosen.id=candidate.id OR chosen.poiskkino_id=candidate.poiskkino_id)
    )
$$;
CREATE FUNCTION change_decision(viewer bigint, target bigint, decision text) RETURNS boolean
LANGUAGE plpgsql AS $$
DECLARE previous film_library%ROWTYPE;
BEGIN
 PERFORM 1 FROM accounts WHERE id=viewer FOR UPDATE;
 SELECT l.* INTO previous FROM film_library l JOIN films chosen ON chosen.id=l.film_id
 JOIN films requested ON requested.id=target
 WHERE l.account_id=viewer AND (chosen.id=target OR chosen.poiskkino_id=requested.poiskkino_id)
 ORDER BY l.updated_at DESC,l.film_id LIMIT 1;
 IF decision IS NULL THEN
   DELETE FROM film_library l USING films chosen,films requested WHERE requested.id=target AND chosen.id=l.film_id
    AND account_id=viewer AND (chosen.id=target OR chosen.poiskkino_id=requested.poiskkino_id);
   RETURN true;
 END IF;
 IF previous.film_id IS NULL AND NOT EXISTS (
   SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id JOIN accounts a ON a.id=viewer
   WHERE pf.film_id=target AND (NOT p.premium OR a.premium)
 ) THEN RETURN false; END IF;
 INSERT INTO film_library(account_id,film_id,status,positive)
 VALUES(viewer,coalesce(previous.film_id,target),decision,
        decision='WILL_WATCH' OR (decision='WATCHED' AND coalesce(previous.positive,false)))
 ON CONFLICT(account_id,film_id) DO UPDATE SET status=excluded.status,positive=excluded.positive,updated_at=clock_timestamp()
 WHERE film_library.status IS DISTINCT FROM excluded.status;
 RETURN true;
END $$;

CREATE FUNCTION recommendation_pool(viewer bigint)
RETURNS TABLE(film_id bigint, score numeric) LANGUAGE sql STABLE AS $$
 WITH votes AS (
   SELECT DISTINCT ON (f.poiskkino_id, CASE WHEN f.poiskkino_id IS NULL THEN f.id END)
     normalized_genres(f.genres) genres, f.release_year FROM film_library l JOIN films f ON f.id=l.film_id
   WHERE l.account_id=viewer AND l.positive ORDER BY f.poiskkino_id,
     CASE WHEN f.poiskkino_id IS NULL THEN f.id END,l.updated_at DESC,f.id
 ), weights AS (
   SELECT g,sum(1::numeric/cardinality(v.genres)) weight FROM votes v,unnest(v.genres) g GROUP BY g
 ), candidates AS (
   SELECT DISTINCT ON (f.poiskkino_id, CASE WHEN f.poiskkino_id IS NULL THEN f.id END)
      f.id,f.release_year,normalized_genres(f.genres) genres
   FROM films f WHERE NOT film_is_decided(viewer,f) AND EXISTS(
      SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
      JOIN accounts a ON a.id=viewer WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium))
   ORDER BY f.poiskkino_id,CASE WHEN f.poiskkino_id IS NULL THEN f.id END,f.id
 )
 SELECT c.id,coalesce((SELECT sum(w.weight) FROM unnest(c.genres) AS candidate_genre(name) JOIN weights w ON w.g=candidate_genre.name)
                      /nullif(cardinality(c.genres),0),0) * (1 + 0.15 * coalesce((SELECT avg(1::numeric/(1+abs(c.release_year-v.release_year))) FROM votes v),0)) FROM candidates c
$$;

ALTER FUNCTION series.change_decision(bigint,bigint,text) SET search_path TO series,public;
ALTER FUNCTION series.recommendation_pool(bigint) SET search_path TO series,public;
ALTER FUNCTION series.film_is_decided(bigint,series.films) SET search_path TO series,public;
CREATE TRIGGER record_activity AFTER INSERT OR UPDATE OF status ON series.film_library FOR EACH ROW EXECUTE FUNCTION public.record_decision_day();
SET LOCAL search_path TO public;
CREATE TABLE catalog_periods (
 content_type text NOT NULL, kind text NOT NULL, premium boolean NOT NULL, starts date NOT NULL,
 members bigint[] NOT NULL, PRIMARY KEY(content_type,kind,premium,starts)
);
CREATE OR REPLACE FUNCTION clear_user_decisions(viewer bigint) RETURNS boolean LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM accounts WHERE id=viewer FOR UPDATE;
    IF NOT FOUND THEN RETURN false; END IF;
    DELETE FROM series.film_library WHERE account_id=viewer;
    DELETE FROM public.film_library WHERE account_id=viewer;
    RETURN true;
END $$;
