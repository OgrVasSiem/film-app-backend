# Android: персональные рекомендации Film App

Все маршруты используют общий base URL /api/v1/ и Authorization: Bearer <token>. Источник данных — локальная PostgreSQL. Запросы чтения не меняют решения.

## Каталог
GET packs/catalog по-прежнему отдаёт packs, covers, ETag и поддерживает If-None-Match / 304. Добавь в локальную модель новое поле:
```json
{"recommendations":{"deckState":"READY","availableCount":7}}
```
Это фрагмент ответа. Вынеси обычные паки в раздел «Рекомендации приложения». Системную колоду «Для вас» отображай отдельно во всех состояниях. availableCount — количество доступных уникальных фильмов с положительной оценкой. Не присваивай системной колоде ID редакторского пака.

## Recommendations API
GET recommendations/deck?limit=10 — первая страница. Ответ нового пользователя:
```json
{"state":"NEEDS_SELECTION","items":[],"nextCursor":null}
```
NEEDS_SELECTION — нет положительных решений. NEEDS_GENRES — выбор есть, но его фильмы пока без пригодных жанров. READY — есть подходящие карточки. EXHAUSTED — интересы есть, подходящие фильмы закончились. items содержит обычные Film. Передавай nextCursor как есть через query-параметр cursor. Предел страницы 1–30. При 409 DECK_CHANGED сбрось курсор и старый буфер, начни с первой страницы. При смене аккаунта очищай персональный кеш.

GET recommendations/film возвращает объект с film и source. PERSONALIZED — лучший жанровый кандидат, DISCOVERY — доступный фильм без решения, EXHAUSTED — все доступные фильмы обработаны:
```json
{"film":null,"source":"EXHAUSTED"}
```
Равные оценки разрешаются по возрастанию локального ID. Показ карточки не является действием. «Посмотреть» отправляет PUT library/{filmId} с {"status":"WILL_WATCH"}, «Не буду смотреть» — WONT_WATCH. Дождись успешного ответа и обнови карточку, колоду, библиотеку и каталог. Для «Уже смотрел» используй WATCHED. DELETE library/{filmId} отменяет решение. После WILL_WATCH → WATCHED интерес сохраняется. После WONT_WATCH или сброса положительный вклад удаляется.

## Library API
GET library/overview: sections содержит WILL_WATCH, WATCHED, WONT_WATCH. У каждого раздела есть totalCount и items длиной до пяти. Пример для нового аккаунта:
```json
{"sections":{"WILL_WATCH":{"totalCount":0,"items":[]},"WATCHED":{"totalCount":0,"items":[]},"WONT_WATCH":{"totalCount":0,"items":[]}}}
```
GET library/page?status=WILL_WATCH&limit=10 возвращает {"items":[],"nextCursor":null} для пустого раздела. Передавай строку курсора через query-параметр cursor без самостоятельного разбора. Порядок — время изменения решения по убыванию, при равенстве ID по возрастанию. После редактирования или отмены обновляй начало списка. Старый GET library?status=… также доступен.

OpenAPI: docs/api/services/recommendations.json, packs.json и library.json. Некорректные параметры возвращают 400, отсутствующая или просроченная авторизация — 401.
