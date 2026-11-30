CREATE OR REPLACE VIEW public.incomplete_pack_films AS
SELECT pf.pack_id, f.id AS film_id, f.title
FROM public.pack_films pf
JOIN public.films f ON f.id=pf.film_id
JOIN public.film_packs p ON p.id=pf.pack_id
WHERE nullif(trim(f.title),'') IS NULL OR f.release_year IS NULL OR nullif(trim(f.description),'') IS NULL
   OR coalesce(f.poster_url,'') !~ '^/api/v1/posters/[0-9a-f]{64}\.jpg$'
   OR NOT EXISTS (SELECT 1 FROM public.media_assets m WHERE m.path=f.poster_url)
   OR NOT EXISTS (SELECT 1 FROM public.media_assets m WHERE m.path='/api/v1/pack-covers/' || p.cover_file);

CREATE OR REPLACE VIEW series.incomplete_pack_films AS
SELECT pf.pack_id, f.id AS film_id, f.title
FROM series.pack_films pf
JOIN series.films f ON f.id=pf.film_id
JOIN series.film_packs p ON p.id=pf.pack_id
WHERE nullif(trim(f.title),'') IS NULL OR f.release_year IS NULL OR nullif(trim(f.description),'') IS NULL
   OR coalesce(f.poster_url,'') !~ '^/api/v1/posters/[0-9a-f]{64}\.jpg$'
   OR NOT EXISTS (SELECT 1 FROM public.media_assets m WHERE m.path=f.poster_url)
   OR NOT EXISTS (SELECT 1 FROM public.media_assets m WHERE m.path='/api/v1/pack-covers/' || p.cover_file);
