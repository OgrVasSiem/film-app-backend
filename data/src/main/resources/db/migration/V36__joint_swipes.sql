ALTER TABLE public.film_packs ADD COLUMN joint_only boolean NOT NULL DEFAULT false;
CREATE VIEW public.joint_packs AS
 SELECT p.* FROM public.film_packs p WHERE p.is_published
 AND NOT EXISTS (SELECT 1 FROM public.deck_schedule d WHERE d.pack_id=p.id)
 AND EXISTS (SELECT 1 FROM public.pack_films pf WHERE pf.pack_id=p.id)
 AND NOT EXISTS (SELECT 1 FROM public.incomplete_pack_films i WHERE i.pack_id=p.id);

CREATE OR REPLACE VIEW public.ready_packs AS
 SELECT p.* FROM public.film_packs p WHERE NOT p.joint_only
 AND EXISTS (SELECT 1 FROM public.pack_films pf WHERE pf.pack_id=p.id)
 AND NOT EXISTS (SELECT 1 FROM public.incomplete_pack_films i WHERE i.pack_id=p.id);

CREATE VIEW public.joint_editor AS
 SELECT e.*,p.joint_only AS "jointOnly" FROM public.editor_packs e JOIN public.film_packs p USING(id);

ALTER TABLE series.film_packs ADD COLUMN joint_only boolean NOT NULL DEFAULT false;
CREATE VIEW series.joint_packs AS
 SELECT p.* FROM series.film_packs p WHERE p.is_published
 AND NOT EXISTS (SELECT 1 FROM series.deck_schedule d WHERE d.pack_id=p.id)
 AND EXISTS (SELECT 1 FROM series.pack_films pf WHERE pf.pack_id=p.id)
 AND NOT EXISTS (SELECT 1 FROM series.incomplete_pack_films i WHERE i.pack_id=p.id);

CREATE OR REPLACE VIEW series.ready_packs AS
 SELECT p.* FROM series.film_packs p WHERE NOT p.joint_only
 AND EXISTS (SELECT 1 FROM series.pack_films pf WHERE pf.pack_id=p.id)
 AND NOT EXISTS (SELECT 1 FROM series.incomplete_pack_films i WHERE i.pack_id=p.id);

CREATE VIEW series.joint_editor AS
 SELECT e.*,p.joint_only AS "jointOnly" FROM series.editor_packs e JOIN series.film_packs p USING(id);

CREATE TABLE joint_rooms (
 id bigserial PRIMARY KEY, code text UNIQUE NOT NULL,
 creator_id bigint NOT NULL UNIQUE REFERENCES accounts ON DELETE CASCADE,
 guest_id bigint UNIQUE REFERENCES accounts ON DELETE CASCADE,
 mode text NOT NULL DEFAULT 'SWIPES', content_type text NOT NULL CHECK(content_type IN ('films','series')),
 pack_id bigint, status text NOT NULL DEFAULT 'WAITING', created_at timestamptz NOT NULL DEFAULT now(),
 host_seen timestamptz NOT NULL DEFAULT now(), guest_seen timestamptz,
 version bigint NOT NULL DEFAULT 1, round int NOT NULL DEFAULT 0,
 CHECK(creator_id<>guest_id)
);
CREATE TABLE joint_decks (
 id bigserial PRIMARY KEY, room_id bigint NOT NULL REFERENCES joint_rooms ON DELETE CASCADE,
 members bigint[] NOT NULL, seed text NOT NULL, round int NOT NULL,
 started_at timestamptz NOT NULL DEFAULT now(), UNIQUE(room_id,round)
);
CREATE TABLE joint_decisions (
 room_id bigint NOT NULL, round int NOT NULL, account_id bigint NOT NULL,
 film_id bigint NOT NULL, decision text NOT NULL CHECK(decision IN ('WILL_WATCH','WONT_WATCH')),
 created_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(room_id,round,account_id,film_id),
 FOREIGN KEY(room_id,round) REFERENCES joint_decks(room_id,round) ON DELETE CASCADE
);
CREATE TABLE joint_sessions_used (
 account_id bigint REFERENCES accounts ON DELETE CASCADE, day date NOT NULL,
 used int NOT NULL DEFAULT 0, extra int NOT NULL DEFAULT 0, PRIMARY KEY(account_id,day)
);
CREATE TABLE joint_rewards (
 account_id bigint REFERENCES accounts ON DELETE CASCADE, event_id uuid NOT NULL,
 created_at timestamptz NOT NULL DEFAULT now(), PRIMARY KEY(account_id,event_id)
);
-- Do not strand a round if an editor deletes a card during play.
CREATE FUNCTION public.joint_remove_card() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE affected bigint;
BEGIN
    FOR affected IN SELECT r.id FROM public.joint_rooms r JOIN public.joint_decks d
        ON d.room_id=r.id AND d.round=r.round
        WHERE r.content_type=TG_ARGV[0] AND OLD.id=ANY(d.members) ORDER BY r.id FOR UPDATE OF r
    LOOP
        UPDATE public.joint_decks SET members=array_remove(members,OLD.id) WHERE room_id=affected;
        DELETE FROM public.joint_decisions WHERE room_id=affected AND film_id=OLD.id;
        UPDATE public.joint_rooms r SET version=version+1,
            status=CASE WHEN 2*cardinality(d.members)=(SELECT count(*) FROM public.joint_decisions v
                WHERE v.room_id=r.id AND v.round=r.round) THEN 'COMPLETED' ELSE r.status END
        FROM public.joint_decks d WHERE r.id=affected AND d.room_id=r.id AND d.round=r.round;
    END LOOP;
    RETURN OLD;
END $$;
CREATE TRIGGER joint_remove AFTER DELETE ON public.films FOR EACH ROW EXECUTE FUNCTION public.joint_remove_card('films');
CREATE TRIGGER joint_remove AFTER DELETE ON series.films FOR EACH ROW EXECUTE FUNCTION public.joint_remove_card('series');

