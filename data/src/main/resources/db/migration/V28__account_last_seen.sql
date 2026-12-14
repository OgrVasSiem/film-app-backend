-- Inactive-account cleanup: when the account last used the app.
-- Existing rows start their 21-day grace period at deploy time; new accounts get creation time.
ALTER TABLE public.accounts ADD COLUMN last_seen_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX accounts_last_seen_idx ON public.accounts (last_seen_at);
