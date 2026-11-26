CREATE FUNCTION clear_user_decisions(viewer bigint) RETURNS boolean LANGUAGE plpgsql AS $$
BEGIN
    PERFORM 1 FROM accounts WHERE id=viewer FOR UPDATE;
    IF NOT FOUND THEN RETURN false; END IF;
    DELETE FROM film_library WHERE account_id=viewer;
    RETURN true;
END $$;
