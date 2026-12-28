-- Lives for hints and poster; a rewarded ad can restore one life after game over.
ALTER TABLE public.movie_quizzes ADD COLUMN lives integer NOT NULL DEFAULT 3 CHECK (lives BETWEEN 0 AND 3);
ALTER TABLE public.movie_quizzes ADD COLUMN solved integer NOT NULL DEFAULT 0 CHECK (solved >= 0);
ALTER TABLE public.movie_quizzes ADD COLUMN round_ms bigint NOT NULL DEFAULT 30000 CHECK (round_ms >= 10000);
ALTER TABLE public.movie_quizzes ADD COLUMN outcome text NOT NULL DEFAULT 'PLAYING'
    CHECK (outcome IN ('PLAYING','CORRECT','WRONG','TIMEOUT'));
UPDATE public.movie_quizzes SET outcome = CASE
    WHEN selected IS NOT NULL AND selected = correct THEN 'CORRECT'
    WHEN selected IS NOT NULL THEN 'WRONG'
    WHEN deadline_ms <= floor(extract(epoch FROM clock_timestamp())*1000) THEN 'TIMEOUT'
    ELSE 'PLAYING' END;

ALTER TABLE public.poster_game ADD COLUMN lives integer NOT NULL DEFAULT 3 CHECK (lives BETWEEN 0 AND 3);
ALTER TABLE public.poster_game DROP CONSTRAINT poster_game_outcome_check;
ALTER TABLE public.poster_game ADD CONSTRAINT poster_game_outcome_check
    CHECK (outcome IN ('PLAYING','CORRECT','WRONG','TIMEOUT','VOID','FINISHED'));

-- One rewarded-ad event can restore a life only once across all games.
CREATE TABLE public.game_revives (
    event_id uuid PRIMARY KEY,
    account_id bigint NOT NULL REFERENCES public.accounts(id) ON DELETE CASCADE,
    game text NOT NULL CHECK (game IN ('HINTS','POSTER')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
