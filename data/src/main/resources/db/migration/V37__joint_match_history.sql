CREATE TABLE public.joint_match_history (
    account_id bigint NOT NULL REFERENCES public.accounts(id) ON DELETE CASCADE,
    content_type text NOT NULL CHECK (content_type IN ('films','series')),
    film_id bigint NOT NULL,
    matched_at timestamptz NOT NULL,
    PRIMARY KEY (account_id,content_type,film_id)
);
CREATE INDEX joint_match_history_recent ON public.joint_match_history
    (account_id,content_type,matched_at DESC,film_id);

-- A match becomes final at the later of the two positive votes in the same round.
INSERT INTO public.joint_match_history(account_id,content_type,film_id,matched_at)
SELECT member.account_id,r.content_type,h.film_id,max(greatest(h.created_at,g.created_at))
FROM public.joint_rooms r
JOIN public.joint_decisions h ON h.room_id=r.id AND h.account_id=r.creator_id
JOIN public.joint_decisions g ON g.room_id=r.id AND g.account_id=r.guest_id
    AND g.round=h.round AND g.film_id=h.film_id
CROSS JOIN LATERAL (VALUES (r.creator_id),(r.guest_id)) member(account_id)
WHERE h.decision='WILL_WATCH' AND g.decision='WILL_WATCH'
GROUP BY member.account_id,r.content_type,h.film_id;
