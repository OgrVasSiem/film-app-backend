-- Sprint is removed and hints now offers four choices; old rounds no longer fit the format.
DELETE FROM public.movie_quizzes;
ALTER TABLE public.movie_quizzes DROP CONSTRAINT movie_quizzes_game_check;
ALTER TABLE public.movie_quizzes ADD CONSTRAINT movie_quizzes_game_check CHECK (game IN ('HINTS'));
ALTER TABLE public.movie_quizzes DROP CONSTRAINT movie_quizzes_check3;
ALTER TABLE public.movie_quizzes ADD CONSTRAINT movie_quizzes_choices_check CHECK (cardinality(choices) = 4);

ALTER TABLE public.higher_lower_game ADD COLUMN lives integer NOT NULL DEFAULT 3 CHECK (lives BETWEEN 0 AND 3);
