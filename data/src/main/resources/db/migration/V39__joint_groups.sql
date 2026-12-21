ALTER TABLE joint_rooms ADD COLUMN capacity integer NOT NULL DEFAULT 2 CHECK(capacity BETWEEN 2 AND 8),
    ADD COLUMN local_name text, ADD COLUMN last_activity timestamptz;
CREATE TABLE joint_guests (
    account_id bigint PRIMARY KEY REFERENCES accounts ON DELETE CASCADE,
    room_id bigint NOT NULL REFERENCES joint_rooms ON DELETE CASCADE,
    seen timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX joint_guests_room ON joint_guests(room_id);
CREATE FUNCTION close_company_on_delete() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM joint_rooms WHERE id=(SELECT room_id FROM joint_guests WHERE account_id=OLD.id);
    RETURN OLD;
END $$;
CREATE TRIGGER close_company BEFORE DELETE ON accounts FOR EACH ROW EXECUTE FUNCTION close_company_on_delete();

-- Keep V37 for flat history. A title can also appear in several distinct groups.
CREATE TABLE joint_match_groups (
    account_id bigint REFERENCES accounts ON DELETE CASCADE,
    content_type text NOT NULL, film_id bigint NOT NULL, partners bigint[] NOT NULL,
    local_name text NOT NULL DEFAULT '', matched_at timestamptz NOT NULL,
    PRIMARY KEY(account_id,content_type,film_id,partners,local_name)
);
INSERT INTO joint_match_groups(account_id,content_type,film_id,partners,matched_at)
SELECT a.account_id,r.content_type,a.film_id,ARRAY[b.account_id],max(greatest(a.created_at,b.created_at))
FROM joint_decisions a JOIN joint_decisions b USING(room_id,round,film_id)
JOIN joint_rooms r ON r.id=a.room_id
WHERE a.account_id<>b.account_id AND a.decision='WILL_WATCH' AND b.decision='WILL_WATCH'
GROUP BY a.account_id,r.content_type,a.film_id,b.account_id;
INSERT INTO joint_match_groups(account_id,content_type,film_id,partners,matched_at)
SELECT h.account_id,h.content_type,h.film_id,'{}',h.matched_at FROM joint_match_history h
WHERE NOT EXISTS (SELECT FROM joint_match_groups g WHERE (g.account_id,g.content_type,g.film_id)=(h.account_id,h.content_type,h.film_id));

-- Preserve unused rewarded credits when switching from three free rounds to one.
ALTER TABLE joint_sessions_used ADD COLUMN legacy_credit integer NOT NULL DEFAULT 0;
UPDATE joint_sessions_used SET legacy_credit=least(used-1,2) WHERE day=catalog_today() AND used>1;

CREATE OR REPLACE FUNCTION public.joint_remove_card() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE affected bigint;
BEGIN
    FOR affected IN SELECT r.id FROM public.joint_rooms r JOIN public.joint_decks d
        ON d.room_id=r.id AND d.round=r.round
        WHERE r.content_type=TG_ARGV[0] AND OLD.id=ANY(d.members) ORDER BY r.id FOR UPDATE OF r
    LOOP
        UPDATE public.joint_decks SET members=array_remove(members,OLD.id) WHERE room_id=affected;
        DELETE FROM public.joint_decisions WHERE room_id=affected AND film_id=OLD.id;
        UPDATE public.joint_rooms r SET version=version+1,
            status=CASE WHEN r.capacity*cardinality(d.members)=(SELECT count(*) FROM public.joint_decisions v
                WHERE v.room_id=r.id AND v.round=r.round) THEN 'COMPLETED' ELSE r.status END
        FROM public.joint_decks d WHERE r.id=affected AND d.room_id=r.id AND d.round=r.round;
    END LOOP;
    RETURN OLD;
END $$;
