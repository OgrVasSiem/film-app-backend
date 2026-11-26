CREATE OR REPLACE VIEW incomplete_pack_films AS
SELECT pf.pack_id, f.id AS film_id, f.title
FROM pack_films pf JOIN films f ON f.id = pf.film_id
WHERE nullif(trim(f.title), '') IS NULL OR f.release_year IS NULL
   OR nullif(trim(f.description), '') IS NULL
   OR coalesce(f.poster_url, '') !~ '^/api/v1/posters/[0-9a-f]{64}\.jpg$';
