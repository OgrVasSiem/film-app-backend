
CREATE VIEW public.editor_packs AS
SELECT p.id, p.title, p.description, p.premium, p.cover_file AS "coverFile", p.is_published AS published,
 coalesce((SELECT jsonb_agg(jsonb_build_object('id',f.id,'title',f.title,'year',f.release_year,'imported',f.poiskkino_id IS NOT NULL) ORDER BY pf.position,f.id)
 FROM public.pack_films pf JOIN public.films f ON f.id=pf.film_id WHERE pf.pack_id=p.id),'[]'::jsonb) AS items
FROM public.film_packs p;

CREATE VIEW series.editor_packs AS
SELECT p.id, p.title, p.description, p.premium, p.cover_file AS "coverFile", p.is_published AS published,
 coalesce((SELECT jsonb_agg(jsonb_build_object('id',f.id,'title',f.title,'year',f.release_year,'imported',f.poiskkino_id IS NOT NULL) ORDER BY pf.position,f.id)
 FROM series.pack_films pf JOIN series.films f ON f.id=pf.film_id WHERE pf.pack_id=p.id),'[]'::jsonb) AS items
FROM series.film_packs p;
