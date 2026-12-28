CREATE FUNCTION public.viewer_status(viewer bigint, target bigint, provider bigint)
RETURNS text LANGUAGE sql STABLE SET search_path TO public,public AS $$
    SELECT l.status FROM film_library l JOIN films f ON f.id=l.film_id
    WHERE l.account_id=viewer AND (l.film_id=target OR f.poiskkino_id=provider)
    ORDER BY l.updated_at DESC,l.film_id LIMIT 1
$$;

CREATE OR REPLACE FUNCTION public.change_decision(viewer bigint, target bigint, decision text) RETURNS boolean
LANGUAGE plpgsql SET search_path TO public,public AS $$
DECLARE previous film_library%ROWTYPE;
BEGIN
 PERFORM 1 FROM accounts WHERE id=viewer FOR UPDATE;
 SELECT l.* INTO previous FROM film_library l JOIN films chosen ON chosen.id=l.film_id
 JOIN films requested ON requested.id=target
 WHERE l.account_id=viewer AND (chosen.id=target OR chosen.poiskkino_id=requested.poiskkino_id)
 ORDER BY l.updated_at DESC,l.film_id LIMIT 1;
 IF decision IS NULL THEN
   DELETE FROM film_library l USING films chosen,films requested WHERE requested.id=target AND chosen.id=l.film_id
    AND account_id=viewer AND (chosen.id=target OR chosen.poiskkino_id=requested.poiskkino_id);
   RETURN true;
 END IF;
 IF previous.film_id IS NULL AND NOT EXISTS (
   SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id JOIN accounts a ON a.id=viewer
   WHERE pf.film_id=target AND (NOT p.premium OR a.premium)
 ) AND NOT EXISTS (
   SELECT FROM public.joint_match_history
   WHERE account_id=viewer AND content_type='films' AND film_id=target
 ) THEN RETURN false; END IF;
 INSERT INTO film_library(account_id,film_id,status,positive)
 VALUES(viewer,coalesce(previous.film_id,target),decision,
        decision='WILL_WATCH' OR (decision='WATCHED' AND coalesce(previous.positive,false)))
 ON CONFLICT(account_id,film_id) DO UPDATE SET status=excluded.status,positive=excluded.positive,updated_at=clock_timestamp()
 WHERE film_library.status IS DISTINCT FROM excluded.status;
 RETURN true;
END $$;

CREATE FUNCTION series.viewer_status(viewer bigint, target bigint, provider bigint)
RETURNS text LANGUAGE sql STABLE SET search_path TO series,public AS $$
    SELECT l.status FROM film_library l JOIN films f ON f.id=l.film_id
    WHERE l.account_id=viewer AND (l.film_id=target OR f.poiskkino_id=provider)
    ORDER BY l.updated_at DESC,l.film_id LIMIT 1
$$;

CREATE OR REPLACE FUNCTION series.change_decision(viewer bigint, target bigint, decision text) RETURNS boolean
LANGUAGE plpgsql SET search_path TO series,public AS $$
DECLARE previous film_library%ROWTYPE;
BEGIN
 PERFORM 1 FROM accounts WHERE id=viewer FOR UPDATE;
 SELECT l.* INTO previous FROM film_library l JOIN films chosen ON chosen.id=l.film_id
 JOIN films requested ON requested.id=target
 WHERE l.account_id=viewer AND (chosen.id=target OR chosen.poiskkino_id=requested.poiskkino_id)
 ORDER BY l.updated_at DESC,l.film_id LIMIT 1;
 IF decision IS NULL THEN
   DELETE FROM film_library l USING films chosen,films requested WHERE requested.id=target AND chosen.id=l.film_id
    AND account_id=viewer AND (chosen.id=target OR chosen.poiskkino_id=requested.poiskkino_id);
   RETURN true;
 END IF;
 IF previous.film_id IS NULL AND NOT EXISTS (
   SELECT 1 FROM pack_films pf JOIN visible_film_packs p ON p.id=pf.pack_id JOIN accounts a ON a.id=viewer
   WHERE pf.film_id=target AND (NOT p.premium OR a.premium)
 ) AND NOT EXISTS (
   SELECT FROM public.joint_match_history
   WHERE account_id=viewer AND content_type='series' AND film_id=target
 ) THEN RETURN false; END IF;
 INSERT INTO film_library(account_id,film_id,status,positive)
 VALUES(viewer,coalesce(previous.film_id,target),decision,
        decision='WILL_WATCH' OR (decision='WATCHED' AND coalesce(previous.positive,false)))
 ON CONFLICT(account_id,film_id) DO UPDATE SET status=excluded.status,positive=excluded.positive,updated_at=clock_timestamp()
 WHERE film_library.status IS DISTINCT FROM excluded.status;
 RETURN true;
END $$;


CREATE FUNCTION public.remove_joint_match(viewer bigint, kind text, target bigint, group_key text)
RETURNS void LANGUAGE plpgsql AS $$
DECLARE latest timestamptz;
BEGIN
    PERFORM FROM public.joint_match_history
    WHERE account_id=viewer AND content_type=kind AND film_id=target FOR UPDATE;
    IF NOT FOUND THEN RETURN; END IF;
    DELETE FROM public.joint_match_groups g
    WHERE account_id=viewer AND content_type=kind AND film_id=target
      AND (group_key IS NULL OR md5(jsonb_build_array(g.account_id,g.partners,g.local_name)::text)=group_key);
    IF NOT FOUND AND group_key IS NOT NULL THEN RETURN; END IF;
    SELECT max(matched_at) INTO latest FROM public.joint_match_groups
    WHERE account_id=viewer AND content_type=kind AND film_id=target;
    IF latest IS NULL THEN
        DELETE FROM public.joint_match_history WHERE account_id=viewer AND content_type=kind AND film_id=target;
    ELSE
        UPDATE public.joint_match_history SET matched_at=latest WHERE account_id=viewer AND content_type=kind AND film_id=target;
    END IF;
END $$;
