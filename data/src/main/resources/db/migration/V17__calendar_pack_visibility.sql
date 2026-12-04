CREATE FUNCTION public.catalog_today() RETURNS date LANGUAGE sql STABLE AS $$
 SELECT (now() AT TIME ZONE coalesce(nullif(current_setting('film.catalog_zone',true),''),'Europe/Moscow'))::date
$$;

CREATE INDEX ON public.deck_schedule(pack_id);

CREATE VIEW public.ready_packs AS
 SELECT p.* FROM public.film_packs p
 WHERE EXISTS (SELECT 1 FROM public.pack_films pf WHERE pf.pack_id=p.id)
 AND NOT EXISTS (SELECT 1 FROM public.incomplete_pack_films i WHERE i.pack_id=p.id);

CREATE VIEW public.editorial_packs AS
 SELECT p.* FROM public.ready_packs p WHERE p.is_published
 AND NOT EXISTS (SELECT 1 FROM public.deck_schedule d WHERE d.pack_id=p.id);

-- The same visibility gate is used for card details and recording a first decision.
CREATE OR REPLACE VIEW public.visible_film_packs AS
 SELECT p.* FROM public.ready_packs p
 WHERE (p.is_published AND NOT EXISTS (SELECT 1 FROM public.deck_schedule d WHERE d.pack_id=p.id))
 OR p.id IN (SELECT pack_id FROM public.active_deck('MONTH',public.catalog_today())
             UNION ALL SELECT pack_id FROM public.active_deck('HOLIDAY',public.catalog_today()));

CREATE INDEX ON series.deck_schedule(pack_id);

CREATE VIEW series.ready_packs AS
 SELECT p.* FROM series.film_packs p
 WHERE EXISTS (SELECT 1 FROM series.pack_films pf WHERE pf.pack_id=p.id)
 AND NOT EXISTS (SELECT 1 FROM series.incomplete_pack_films i WHERE i.pack_id=p.id);

CREATE VIEW series.editorial_packs AS
 SELECT p.* FROM series.ready_packs p WHERE p.is_published
 AND NOT EXISTS (SELECT 1 FROM series.deck_schedule d WHERE d.pack_id=p.id);

-- The same visibility gate is used for card details and recording a first decision.
CREATE OR REPLACE VIEW series.visible_film_packs AS
 SELECT p.* FROM series.ready_packs p
 WHERE (p.is_published AND NOT EXISTS (SELECT 1 FROM series.deck_schedule d WHERE d.pack_id=p.id))
 OR p.id IN (SELECT pack_id FROM series.active_deck('MONTH',public.catalog_today())
             UNION ALL SELECT pack_id FROM series.active_deck('HOLIDAY',public.catalog_today()));
