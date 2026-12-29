-- One rewarded-ad revive per run in every game; higher-lower and timeline gain revive.
ALTER TABLE public.movie_quizzes ADD COLUMN revived boolean NOT NULL DEFAULT false;
ALTER TABLE public.poster_game ADD COLUMN revived boolean NOT NULL DEFAULT false;
ALTER TABLE public.higher_lower_game ADD COLUMN revived boolean NOT NULL DEFAULT false;
ALTER TABLE public.timeline_game ADD COLUMN revived boolean NOT NULL DEFAULT false;

ALTER TABLE public.game_revives DROP CONSTRAINT game_revives_game_check;
ALTER TABLE public.game_revives ADD CONSTRAINT game_revives_game_check
    CHECK (game IN ('HINTS','POSTER','HIGHER_LOWER','TIMELINE'));
