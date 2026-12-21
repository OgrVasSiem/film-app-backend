ALTER TABLE public.film_ratings DROP CONSTRAINT film_ratings_rating_check;
ALTER TABLE public.film_ratings ADD CONSTRAINT film_ratings_rating_check CHECK (rating BETWEEN 1 AND 10);
-- The V31 aggregate trigger recalculates the average without touching external KP ratings.
UPDATE public.film_ratings SET rating = rating * 2;

ALTER TABLE series.film_ratings DROP CONSTRAINT film_ratings_rating_check;
ALTER TABLE series.film_ratings ADD CONSTRAINT film_ratings_rating_check CHECK (rating BETWEEN 1 AND 10);
-- The V31 aggregate trigger recalculates the average without touching external KP ratings.
UPDATE series.film_ratings SET rating = rating * 2;
