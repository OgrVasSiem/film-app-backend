UPDATE public.media_assets SET path=replace(path,'/api/v1/','/api/') WHERE path LIKE '/api/v1/%';
UPDATE public.films SET poster_url=replace(poster_url,'/api/v1/','/api/') WHERE poster_url LIKE '/api/v1/%';
CREATE TABLE public.deck_schedule (
 kind text NOT NULL CHECK(kind IN ('HOLIDAY','MONTH')),
 starts date NOT NULL CHECK(kind <> 'MONTH' OR extract(day from starts)=1),
 pack_id bigint NOT NULL REFERENCES public.film_packs(id) ON DELETE CASCADE,
 PRIMARY KEY(kind,starts)
);
UPDATE series.films SET poster_url=replace(poster_url,'/api/v1/','/api/') WHERE poster_url LIKE '/api/v1/%';
CREATE TABLE series.deck_schedule (
 kind text NOT NULL CHECK(kind IN ('HOLIDAY','MONTH')),
 starts date NOT NULL CHECK(kind <> 'MONTH' OR extract(day from starts)=1),
 pack_id bigint NOT NULL REFERENCES series.film_packs(id) ON DELETE CASCADE,
 PRIMARY KEY(kind,starts)
);
CREATE OR REPLACE VIEW public.incomplete_pack_films AS
SELECT pf.pack_id, f.id AS film_id, f.title
FROM public.pack_films pf
JOIN public.films f ON f.id=pf.film_id
JOIN public.film_packs p ON p.id=pf.pack_id
WHERE nullif(trim(f.title),'') IS NULL OR f.release_year IS NULL OR nullif(trim(f.description),'') IS NULL
   OR coalesce(f.poster_url,'') !~ '^/api/posters/[0-9a-f]{64}\.jpg$'
   OR NOT EXISTS (SELECT 1 FROM public.media_assets m WHERE m.path=f.poster_url)
   OR NOT EXISTS (SELECT 1 FROM public.media_assets m WHERE m.path='/api/pack-covers/' || p.cover_file);

CREATE OR REPLACE VIEW series.incomplete_pack_films AS
SELECT pf.pack_id, f.id AS film_id, f.title
FROM series.pack_films pf
JOIN series.films f ON f.id=pf.film_id
JOIN series.film_packs p ON p.id=pf.pack_id
WHERE nullif(trim(f.title),'') IS NULL OR f.release_year IS NULL OR nullif(trim(f.description),'') IS NULL
   OR coalesce(f.poster_url,'') !~ '^/api/posters/[0-9a-f]{64}\.jpg$'
   OR NOT EXISTS (SELECT 1 FROM public.media_assets m WHERE m.path=f.poster_url)
   OR NOT EXISTS (SELECT 1 FROM public.media_assets m WHERE m.path='/api/pack-covers/' || p.cover_file);

CREATE FUNCTION public.active_deck(requested_kind text, today date)
RETURNS SETOF public.deck_schedule LANGUAGE sql STABLE AS $func$
 SELECT * FROM public.deck_schedule WHERE kind=requested_kind
 AND ((kind='HOLIDAY' AND starts>=today) OR (kind='MONTH' AND starts=date_trunc('month',today)::date))
 ORDER BY starts LIMIT 1
$func$;

CREATE FUNCTION series.active_deck(requested_kind text, today date)
RETURNS SETOF series.deck_schedule LANGUAGE sql STABLE AS $func$
 SELECT * FROM series.deck_schedule WHERE kind=requested_kind
 AND ((kind='HOLIDAY' AND starts>=today) OR (kind='MONTH' AND starts=date_trunc('month',today)::date))
 ORDER BY starts LIMIT 1
$func$;
