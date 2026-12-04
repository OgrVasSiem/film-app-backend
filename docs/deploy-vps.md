# Выкладка Film App на VPS

Используй Docker Compose 2.24.4 или новее, Nginx на VPS и домен с TLS-сертификатом. Публичный Nginx обслуживает /api/. Бэкенд и Swagger слушают только loopback, PostgreSQL доступен внутри Compose. Для входа и создания аккаунта действуют лимиты по IP и на весь сервер.

## Подготовка

На VPS в Праге `compose.vps.yaml` задаёт `POISKKINO_REGION=EU`. При импорте бэкенд обращается к `https://eu-api.poiskkino.dev/`. Для сервера в России укажи `POISKKINO_REGION=RU` в `.env.vps`. Мобильные запросы в обоих случаях читают каталог из PostgreSQL.

1. Скопируй проект и создай .env.vps на основе .env.example. Выставь права 600. Задай PUBLIC_BASE_URL равным HTTPS-адресу домена без /api. Задай новый пароль БД и новый CATALOG_ADMIN_KEY. Ключ ПоискКино нужен для импорта.
2. Для переноса действующего каталога сделай полный pg_dump после остановки изменений. В дамп входят аккаунты, решения, постеры, обложки, квота импорта и история миграций. Восстанавливай в пустую базу перед запуском backend. Храни копии вне репозитория.
3. Укажи домен и пути к сертификату в deploy/nginx/film.conf.example и подключи файл в Nginx. Проверь конфигурацию через nginx -t и перезагрузи Nginx. Открой на VPS порты 80 и 443, сохрани доступ по SSH.

Для экспорта с текущей машины из корня проекта выполни эти команды. Вторая команда копирует бинарный файл без преобразования PowerShell.

```sh
docker compose --env-file .env.docker exec -T db sh -ec 'pg_dump -Fc -U "$POSTGRES_USER" "$POSTGRES_DB" -f /tmp/film-app.dump'
docker compose --env-file .env.docker cp db:/tmp/film-app.dump ./film-app.dump
```

## Запуск

```sh
docker compose --env-file .env.vps -f compose.yaml -f compose.vps.yaml config --quiet
docker compose --env-file .env.vps -f compose.yaml -f compose.vps.yaml up -d --build --wait
curl -fsS http://127.0.0.1:8081/health/ready
```

Если переносишь каталог, запусти сначала только db и дождись состояния healthy. Пример восстановления полного дампа PostgreSQL в формате custom:

```sh
docker compose --env-file .env.vps -f compose.yaml -f compose.vps.yaml up -d --wait db
docker compose --env-file .env.vps -f compose.yaml -f compose.vps.yaml exec -T db \
  sh -ec 'pg_restore --exit-on-error --no-owner --no-privileges -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < film.dump
```

Открой Swagger с рабочего компьютера через ssh -N -L 8082:127.0.0.1:8082 user@vps. Для Android укажи https://домен/api/. На восстановленной копии с фильмами и сериалами можно запустить node scripts/smoke.mjs http://localhost:8081. Скрипт создаёт и удаляет свои тестовые аккаунты.

Перед переключением Android проверь HTTPS с телефона, доступ контейнера к ПоискКино и выдачу обложек и постеров. Доступ к админке проверь через SSH-туннель. Для покупки Premium отдельным этапом потребуется подключить платёжную интеграцию и проверку покупки на сервере. Сейчас Premium работает как право аккаунта.
