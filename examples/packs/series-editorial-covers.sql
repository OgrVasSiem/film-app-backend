-- Apply after loading the six series cover JPEGs into public.media_assets.
BEGIN;
LOCK TABLE series.pack_films IN SHARE MODE;
DO $$ DECLARE affected integer; BEGIN
WITH editorial(id,title,description,cover,members) AS (VALUES
(1, 'Петли времени', 'В Виндене исчезает мальчик, учитель попадает в Америку шестидесятых, а Доктор открывает двери ТАРДИС. У каждого свой способ добраться до прошлого.', 'series-time-rift.jpg', ARRAY[1032606,891337,252089]::bigint[]),
(2, 'Порталы, тайны и стихии', 'Диппер и Мэйбл разгадывают тайны лесного городка, Рик и Морти спорят на ходу между вселенными, а Аанг учится владеть четырьмя стихиями.', 'series-other-worlds.jpg', ARRAY[591929,685246,401152]::bigint[]),
(3, 'От Бейкер-стрит до Фарго', 'Лондонские улики Шерлока, давнее убийство в Луизиане и преступления на заснеженном Среднем Западе. Три места, где расследование ведут по-своему.', 'series-case-files.jpg', ARRAY[502838,681831,767379]::bigint[]),
(4, 'Вдали от спасения', 'После крушения самолёта, в арктических льдах и на Земле после ядерной катастрофы люди ищут укрытие и решают, кому можно доверять.', 'series-stranded.jpg', ARRAY[104122,738318,733493]::bigint[]),
(5, 'У каждого есть слабое место', 'Хакер Эллиот ищет уязвимости в людях и системах. Патрик Джейн выводит подозреваемых из равновесия, а Кэл Лайтман замечает ложь по мимолётному выражению лица.', 'series-tell.jpg', ARRAY[859908,412344,428930]::bigint[]),
(6, 'Цена ещё одного дня', 'Рик Граймс ведёт группу выживших, Уолтер Уайт переступает закон ради семьи, а Джоэл сопровождает Элли через заражённую страну. Кого они готовы защитить и какой ценой?', 'series-breaking-point.jpg', ARRAY[508161,404900,839458]::bigint[])
)
UPDATE series.film_packs p SET title=e.title, description=e.description, cover_file=e.cover
FROM editorial e WHERE p.id=e.id AND e.members=(
 SELECT array_agg(f.poiskkino_id ORDER BY pf.position, f.id) FROM series.pack_films pf JOIN series.films f ON f.id=pf.film_id WHERE pf.pack_id=p.id
);
GET DIAGNOSTICS affected = ROW_COUNT;
IF affected <> 6 THEN RAISE EXCEPTION 'Unexpected series pack contents'; END IF; END $$;
COMMIT;