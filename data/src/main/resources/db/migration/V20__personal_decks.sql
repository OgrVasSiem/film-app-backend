CREATE TABLE public.personal_decks (
    account_id bigint NOT NULL REFERENCES public.accounts(id) ON DELETE CASCADE,
    catalog name NOT NULL,
    premium boolean NOT NULL,
    starts timestamptz NOT NULL,
    members bigint[] NOT NULL,
    PRIMARY KEY (account_id, catalog, premium)
);

-- The calling connection selects the film or series schema.
CREATE FUNCTION public.personal_window(viewer bigint)
RETURNS TABLE(starts timestamptz, members bigint[], paid boolean)
LANGUAGE plpgsql AS $$
DECLARE
    previous public.personal_decks%ROWTYPE;
    bucket timestamptz;
BEGIN
    SELECT a.premium INTO STRICT paid FROM public.accounts a WHERE a.id=viewer FOR UPDATE;
    bucket := date_bin(interval '5 minutes', clock_timestamp(), timestamptz '2000-01-01 UTC');
    SELECT d.* INTO previous FROM public.personal_decks d
    WHERE d.account_id=viewer AND d.catalog=current_schema() AND d.premium=paid;
    starts := bucket;
    IF previous.starts = bucket THEN
        members := previous.members;
    ELSE
        members := ARRAY(
            SELECT film_id FROM recommendation_pool(viewer) WHERE score>0
            ORDER BY coalesce(film_id=ANY(previous.members),false), score DESC,
                     md5(film_id::text || extract(epoch from bucket)::text), film_id
            LIMIT CASE WHEN paid THEN 25 ELSE 10 END
        );
        IF cardinality(members)>0 OR previous.account_id IS NOT NULL THEN
            INSERT INTO public.personal_decks VALUES(viewer,current_schema(),paid,bucket,members)
            ON CONFLICT ON CONSTRAINT personal_decks_pkey DO UPDATE
            SET starts=excluded.starts,members=excluded.members;
        END IF;
    END IF;
    RETURN NEXT;
END $$;
