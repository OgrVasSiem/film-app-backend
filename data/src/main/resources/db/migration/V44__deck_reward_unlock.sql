-- Колоды «Для вас» больше не ждут по таймеру: следующая колода free-аккаунта открывается
-- за rewarded-рекламу (ad_unlock), premium пополняется мгновенно до исчерпания кандидатов.
-- refresh_at и триггеры finish/reopen_personal_deck остаются только для отката на прошлый образ.
ALTER TABLE public.personal_decks ADD COLUMN ad_unlock boolean NOT NULL DEFAULT false;
