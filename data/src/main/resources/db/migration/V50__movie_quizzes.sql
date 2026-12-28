CREATE TABLE public.movie_quizzes (
    account_id bigint REFERENCES public.accounts(id) ON DELETE CASCADE,
    game text CHECK (game IN ('HINTS','SPRINT')),
    round_id uuid NOT NULL,
    deadline_ms bigint NOT NULL,
    question_type text NOT NULL,
    prompt text NOT NULL,
    hints text[] NOT NULL,
    choices text[] NOT NULL,
    correct integer NOT NULL CHECK(correct>=0 AND correct<cardinality(choices)),
    selected integer CHECK(selected>=0 AND selected<cardinality(choices)),
    earned integer NOT NULL,
    score bigint NOT NULL,
    best bigint NOT NULL CHECK(best>=score),
    seen bigint[] NOT NULL,
    PRIMARY KEY(account_id,game),
    CHECK(cardinality(choices)=CASE game WHEN 'HINTS' THEN 6 ELSE 4 END)
);