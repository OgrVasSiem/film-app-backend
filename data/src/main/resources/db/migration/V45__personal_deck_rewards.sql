CREATE TABLE public.personal_deck_rewards (
    account_id bigint NOT NULL REFERENCES public.accounts(id) ON DELETE CASCADE,
    event_id uuid NOT NULL,
    PRIMARY KEY (account_id, event_id)
);