CREATE TABLE public.timeline_game (
    account_id bigint PRIMARY KEY REFERENCES public.accounts(id) ON DELETE CASCADE,
    round_id uuid NOT NULL,
    titles text[] NOT NULL,
    paths text[] NOT NULL,
    years integer[] NOT NULL,
    cursor_index integer NOT NULL CHECK (cursor_index >= 2 AND cursor_index < cardinality(years)),
    selected_gap integer CHECK (selected_gap BETWEEN 0 AND cursor_index),
    mistakes integer NOT NULL CHECK (mistakes BETWEEN 0 AND 3),
    best integer NOT NULL CHECK (best >= 0),
    CHECK (cardinality(titles) = cardinality(years) AND cardinality(paths) = cardinality(years))
);
