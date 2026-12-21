-- Deck composition moved to the application: the taste ranker shared with the evening pick
-- (EveningRanker/TasteDeck) builds "Для вас" members in Kotlin, including the training deck.
-- personal_window(bigint,boolean) is no longer called. The one-argument version is restored
-- as a standalone V26 body so the previously released image (35be7ac) still works on rollback.
DROP FUNCTION public.personal_window(bigint);
DROP FUNCTION public.personal_window(bigint, boolean);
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
    ELSE
        members := ARRAY(SELECT film_id FROM recommendation_pool(viewer) WHERE score>0
                         ORDER BY score DESC,film_id LIMIT CASE WHEN paid THEN 25 ELSE 10 END);
        starts := CASE WHEN cardinality(members)>0 THEN instant ELSE timestamptz 'epoch' END;
        refresh_at := NULL;
        IF cardinality(members)>0 OR deck.account_id IS NOT NULL THEN
            INSERT INTO public.personal_decks(account_id,catalog,premium,starts,members,refresh_at)
            VALUES(viewer,current_schema(),paid,starts,members,NULL)
            ON CONFLICT ON CONSTRAINT personal_decks_pkey DO UPDATE
            SET starts=excluded.starts,members=excluded.members,refresh_at=NULL;
        END IF;
    END IF;
    RETURN NEXT;
END $$;
