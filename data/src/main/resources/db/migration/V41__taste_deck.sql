ALTER TABLE public.personal_decks ADD COLUMN training boolean NOT NULL DEFAULT false;

-- Account lock serializes first opens from different devices. A catalog read never starts training.
DROP FUNCTION public.personal_window(bigint);
CREATE FUNCTION public.personal_window(viewer bigint, open_deck boolean)
RETURNS TABLE(starts timestamptz, members bigint[], paid boolean, refresh_at timestamptz, onboarding boolean)
LANGUAGE plpgsql AS $$
DECLARE
    deck public.personal_decks%ROWTYPE;
    instant timestamptz;
BEGIN
    SELECT a.premium INTO STRICT paid FROM public.accounts a WHERE a.id=viewer FOR UPDATE;
    onboarding := false;
    instant := clock_timestamp();
    SELECT d.* INTO deck FROM public.personal_decks d
    WHERE d.account_id=viewer AND d.catalog=current_schema() AND d.premium=paid;

    IF cardinality(deck.members)>0 AND deck.refresh_at IS NULL THEN
        IF NOT public.personal_cards_left(viewer,deck.members,paid) THEN
            IF paid THEN
                -- No cooldown for premium: drop the finished deck so it is rebuilt below.
                deck.members := '{}';
            ELSE
                deck.refresh_at := instant + interval '5 minutes';
                UPDATE public.personal_decks d SET refresh_at=deck.refresh_at
                WHERE d.account_id=viewer AND d.catalog=current_schema() AND d.premium=paid;
            END IF;
        END IF;
    END IF;

    IF NOT paid AND deck.refresh_at > instant THEN
        members := '{}';
        starts := deck.starts;
        refresh_at := deck.refresh_at;
    ELSIF cardinality(deck.members)>0 AND deck.refresh_at IS NULL THEN
        starts := deck.starts;
        members := deck.members;
        onboarding := deck.training;
    ELSE
        onboarding := NOT EXISTS (SELECT FROM film_library WHERE account_id=viewer AND positive);
        IF onboarding THEN
            IF NOT open_deck THEN
                members := '{}';
                starts := 'epoch';
                IF NOT EXISTS (SELECT FROM recommendation_pool(viewer)) THEN
                    onboarding := false;
                END IF;
                RETURN NEXT;
                RETURN;
            END IF;
            members := ARRAY(SELECT film_id FROM recommendation_pool(viewer) ORDER BY random() LIMIT 10);
            onboarding := cardinality(members)>0;
        ELSE
            members := ARRAY(SELECT film_id FROM recommendation_pool(viewer) WHERE score>0
                             ORDER BY score DESC,film_id LIMIT CASE WHEN paid THEN 25 ELSE 10 END);
        END IF;
        starts := CASE WHEN cardinality(members)>0 THEN instant ELSE timestamptz 'epoch' END;
        refresh_at := NULL;
        IF cardinality(members)>0 OR deck.account_id IS NOT NULL THEN
            INSERT INTO public.personal_decks(account_id,catalog,premium,starts,members,refresh_at,training)
            VALUES(viewer,current_schema(),paid,starts,members,NULL,onboarding)
            ON CONFLICT ON CONSTRAINT personal_decks_pkey DO UPDATE
            SET starts=excluded.starts,members=excluded.members,refresh_at=NULL,training=excluded.training;
        END IF;
    END IF;
    RETURN NEXT;
END $$;


-- Keep the one-argument contract for the previous application image.
CREATE FUNCTION public.personal_window(viewer bigint)
RETURNS TABLE(starts timestamptz, members bigint[], paid boolean, refresh_at timestamptz)
LANGUAGE sql AS $$
    SELECT starts,members,paid,refresh_at FROM public.personal_window(viewer,false)
$$;