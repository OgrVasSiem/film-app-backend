-- One current round per account. Poster bytes remain in media_assets.
CREATE TABLE public.poster_game (
    account_id bigint PRIMARY KEY REFERENCES public.accounts(id) ON DELETE CASCADE,
    round_id uuid NOT NULL,
    poster_path text NOT NULL,
    choices text[] NOT NULL CHECK (cardinality(choices)=4),
    correct smallint NOT NULL CHECK (correct BETWEEN 0 AND 3),
    started_ms bigint NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('PLAYING','CORRECT','WRONG','TIMEOUT')),
    selected smallint CHECK (selected BETWEEN 0 AND 3),
    awarded smallint NOT NULL DEFAULT 0,
    score bigint NOT NULL DEFAULT 0,
    best bigint NOT NULL DEFAULT 0,
    solved integer NOT NULL DEFAULT 0,
    seen bigint[] NOT NULL
);