ALTER TABLE public.personal_decks ADD COLUMN refresh_at timestamptz;

-- Resolve film tables using the catalog schema of the caller.
CREATE FUNCTION public.personal_cards_left(viewer bigint, ids bigint[], paid boolean)
RETURNS boolean LANGUAGE sql STABLE AS $$
    SELECT EXISTS (
        SELECT 1 FROM films f WHERE f.id=ANY(ids) AND NOT film_is_decided(viewer,f)
          AND EXISTS (SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id
                      WHERE pf.film_id=f.id AND (NOT p.premium OR paid))
    )
$$;

CREATE FUNCTION public.finish_personal_deck() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE public.personal_decks d SET refresh_at=clock_timestamp()+interval '5 minutes'
    WHERE d.account_id=NEW.account_id AND d.catalog=TG_TABLE_SCHEMA AND d.refresh_at IS NULL
      AND cardinality(d.members)>0 AND NOT public.personal_cards_left(d.account_id,d.members,d.premium);
    RETURN NEW;
END $$;
CREATE TRIGGER finish_personal_deck AFTER INSERT OR UPDATE ON public.film_library
FOR EACH ROW EXECUTE FUNCTION public.finish_personal_deck();
CREATE TRIGGER finish_personal_deck AFTER INSERT OR UPDATE ON series.film_library
FOR EACH ROW EXECUTE FUNCTION public.finish_personal_deck();

DROP FUNCTION public.personal_window(bigint);
CREATE FUNCTION public.personal_window(viewer bigint)
RETURNS TABLE(starts timestamptz, members bigint[], paid boolean, refresh_at timestamptz)
LANGUAGE plpgsql AS $$
DECLARE
    deck public.personal_decks%ROWTYPE;
    instant timestamptz;
BEGIN
    SELECT a.premium INTO STRICT paid FROM public.accounts a WHERE a.id=viewer FOR UPDATE;
    instant := clock_timestamp();
    SELECT d.* INTO deck FROM public.personal_decks d
    WHERE d.account_id=viewer AND d.catalog=current_schema() AND d.premium=paid;

    IF cardinality(deck.members)>0 AND deck.refresh_at IS NULL THEN
        IF NOT public.personal_cards_left(viewer,deck.members,paid) THEN
            -- Also handle cards withdrawn from the catalog and pre-migration decks.
            deck.refresh_at := instant + interval '5 minutes';
            UPDATE public.personal_decks d SET refresh_at=deck.refresh_at
            WHERE d.account_id=viewer AND d.catalog=current_schema() AND d.premium=paid;
        END IF;
    END IF;

    IF deck.refresh_at > instant THEN
        members := '{}';
        starts := deck.starts;
        refresh_at := deck.refresh_at;
    ELSIF cardinality(deck.members)>0 AND deck.refresh_at IS NULL THEN
        starts := deck.starts;
        members := deck.members;
    ELSE
        members := ARRAY(SELECT film_id FROM recommendation_pool(viewer) WHERE score>0
                         ORDER BY score DESC,film_id LIMIT CASE WHEN paid THEN 25 ELSE 10 END);
        starts := CASE WHEN cardinality(members)>0 THEN instant ELSE timestamptz 'epoch' END;
        IF cardinality(members)>0 OR deck.account_id IS NOT NULL THEN
            INSERT INTO public.personal_decks(account_id,catalog,premium,starts,members,refresh_at)
            VALUES(viewer,current_schema(),paid,starts,members,NULL)
            ON CONFLICT ON CONSTRAINT personal_decks_pkey DO UPDATE
            SET starts=excluded.starts,members=excluded.members,refresh_at=NULL;
        END IF;
    END IF;
    RETURN NEXT;
END $$;
