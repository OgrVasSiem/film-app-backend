CREATE TABLE account_subscriptions (
    purchase_id text PRIMARY KEY,
    account_id bigint NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    product_id text NOT NULL,
    status text NOT NULL CHECK (status IN ('ACTIVE', 'CANCELLED', 'EXPIRED')),
    expiration_date timestamptz NOT NULL,
    sandbox boolean NOT NULL DEFAULT false,
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX account_subscriptions_account_idx ON account_subscriptions(account_id);
CREATE INDEX account_subscriptions_expiry_idx ON account_subscriptions(status, expiration_date);

-- accounts.premium is derived from subscriptions, never set by hand in code.
-- CANCELLED keeps access until the paid period ends; EXPIRED never grants it.
CREATE FUNCTION refresh_account_premium() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE target bigint := coalesce(NEW.account_id, OLD.account_id);
BEGIN
    UPDATE accounts SET premium = EXISTS(
        SELECT 1 FROM account_subscriptions
        WHERE account_id = target AND status IN ('ACTIVE', 'CANCELLED') AND expiration_date > now()
    ) WHERE id = target;
    RETURN NULL;
END $$;
CREATE TRIGGER subscription_premium AFTER INSERT OR UPDATE OR DELETE ON account_subscriptions
FOR EACH ROW EXECUTE FUNCTION refresh_account_premium();
