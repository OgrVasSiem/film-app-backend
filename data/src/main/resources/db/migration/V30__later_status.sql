-- «Решить позже» (свайп вверх): новый статус решения LATER.
-- Карточка с LATER считается разобранной (не выдаётся повторно) и ждёт решения в библиотеке;
-- позитивным сигналом для рекомендаций не является.
ALTER TABLE public.film_library DROP CONSTRAINT film_library_status_check;
ALTER TABLE public.film_library ADD CONSTRAINT film_library_status_check
    CHECK (status IN ('WILL_WATCH', 'WONT_WATCH', 'WATCHED', 'LATER'));
ALTER TABLE series.film_library DROP CONSTRAINT film_library_status_check;
ALTER TABLE series.film_library ADD CONSTRAINT film_library_status_check
    CHECK (status IN ('WILL_WATCH', 'WONT_WATCH', 'WATCHED', 'LATER'));
