-- Snapshot both displayed ratings so a provider refresh cannot change the answer.
CREATE TABLE public.higher_lower_game (
    account_id bigint PRIMARY KEY REFERENCES public.accounts(id) ON DELETE CASCADE,
    round_id uuid NOT NULL,
    left_key bigint NOT NULL, left_title text NOT NULL, left_year integer, left_path text NOT NULL,
    left_tenths integer NOT NULL CHECK(left_tenths BETWEEN 1 AND 100),
    right_key bigint NOT NULL, right_title text NOT NULL, right_year integer, right_path text NOT NULL,
    right_tenths integer NOT NULL CHECK(right_tenths BETWEEN 1 AND 100),
    choice text CHECK(choice IN ('HIGHER','LOWER')),
    score bigint NOT NULL CHECK(score>=0),
    best bigint NOT NULL CHECK(best>=score),
    seen bigint[] NOT NULL,
    CHECK(left_key<>right_key AND left_tenths<>right_tenths)
);
