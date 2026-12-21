ALTER TABLE public.accounts ADD COLUMN avatar_id text NOT NULL DEFAULT 'dino-1';
UPDATE public.accounts SET avatar_id='dino-'||(1+id%6);
CREATE FUNCTION public.cleanup_avatar() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.avatar_id LIKE 'photo-%' AND (TG_OP='DELETE' OR OLD.avatar_id IS DISTINCT FROM NEW.avatar_id) THEN
        DELETE FROM public.media_assets WHERE path='/api/avatars/'||OLD.avatar_id;
    END IF;
    RETURN NULL;
END $$;
CREATE TRIGGER cleanup_avatar AFTER UPDATE OF avatar_id OR DELETE ON public.accounts
    FOR EACH ROW EXECUTE FUNCTION public.cleanup_avatar();

CREATE TABLE public.catalog_artwork_setup (catalog text PRIMARY KEY);

ALTER TABLE public.film_packs ADD COLUMN is_author boolean NOT NULL DEFAULT true;
CREATE TABLE public.pack_likes (
    pack_id bigint REFERENCES public.film_packs ON DELETE CASCADE,
    account_id bigint REFERENCES public.accounts ON DELETE CASCADE,
    PRIMARY KEY(pack_id,account_id)
);
CREATE INDEX ON public.pack_likes(account_id);
CREATE OR REPLACE VIEW public.joint_editor AS
    SELECT e.*,p.joint_only AS "jointOnly",p.is_author AS "isAuthor"
    FROM public.editor_packs e JOIN public.film_packs p USING(id);

ALTER TABLE series.film_packs ADD COLUMN is_author boolean NOT NULL DEFAULT true;
CREATE TABLE series.pack_likes (
    pack_id bigint REFERENCES series.film_packs ON DELETE CASCADE,
    account_id bigint REFERENCES public.accounts ON DELETE CASCADE,
    PRIMARY KEY(pack_id,account_id)
);
CREATE INDEX ON series.pack_likes(account_id);
CREATE OR REPLACE VIEW series.joint_editor AS
    SELECT e.*,p.joint_only AS "jointOnly",p.is_author AS "isAuthor"
    FROM series.editor_packs e JOIN series.film_packs p USING(id);

