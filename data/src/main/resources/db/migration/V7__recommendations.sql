ALTER TABLE film_library ADD COLUMN positive BOOLEAN NOT NULL DEFAULT false;
-- Keep the most recent current decision for previously imported aliases.
WITH ranked AS (
 SELECT l.account_id,l.film_id,row_number() OVER (
 PARTITION BY l.account_id, f.poiskkino_id ORDER BY l.updated_at DESC,l.film_id) AS n
 FROM film_library l JOIN films f ON f.id=l.film_id WHERE f.poiskkino_id IS NOT NULL
)
DELETE FROM film_library l USING ranked r WHERE r.n>1 AND l.account_id=r.account_id AND l.film_id=r.film_id;
UPDATE film_library SET positive=true WHERE status='WILL_WATCH';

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

CREATE FUNCTION normalized_genres(names text[]) RETURNS text[] LANGUAGE sql IMMUTABLE AS $$
 SELECT ARRAY(SELECT DISTINCT lower(trim(g)) FROM unnest(names) g WHERE trim(g)<>'' ORDER BY 1)
$$;

CREATE FUNCTION recommendation_pool(viewer bigint)
RETURNS TABLE(film_id bigint, score numeric) LANGUAGE sql STABLE AS $$
 WITH votes AS (
   SELECT DISTINCT ON (f.poiskkino_id, CASE WHEN f.poiskkino_id IS NULL THEN f.id END)
     normalized_genres(f.genres) genres FROM film_library l JOIN films f ON f.id=l.film_id
   WHERE l.account_id=viewer AND l.positive ORDER BY f.poiskkino_id,
     CASE WHEN f.poiskkino_id IS NULL THEN f.id END,l.updated_at DESC,f.id
 ), weights AS (
   SELECT g,sum(1::numeric/cardinality(v.genres)) weight FROM votes v,unnest(v.genres) g GROUP BY g
 ), candidates AS (
   SELECT DISTINCT ON (f.poiskkino_id, CASE WHEN f.poiskkino_id IS NULL THEN f.id END)
      f.id,normalized_genres(f.genres) genres
   FROM films f WHERE NOT film_is_decided(viewer,f) AND EXISTS(
      SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
      JOIN accounts a ON a.id=viewer WHERE pf.film_id=f.id AND (NOT p.premium OR a.premium))
   ORDER BY f.poiskkino_id,CASE WHEN f.poiskkino_id IS NULL THEN f.id END,f.id
 )
 SELECT c.id,coalesce((SELECT sum(w.weight) FROM unnest(c.genres) AS candidate_genre(name) JOIN weights w ON w.g=candidate_genre.name)
                      /nullif(cardinality(c.genres),0),0) FROM candidates c
$$;
