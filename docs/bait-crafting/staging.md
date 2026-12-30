# Закрытый тест Bait & Crafting на HDC

Запуск через личный чат с [@PoGoVoteBot](https://t.me/PoGoVoteBot).
При `/start` бот убирает старую клавиатуру в личном чате тестера. Команды `/start`, `/startapp` и кнопка меню ведут на
`https://riverking-test.tg-games.com/app`. Кнопку профиля Main Mini App
настраивает владелец через BotFather отдельно.

Тестовый проект Compose `riverking-bait-test` хранит данные в собственных томах.
Список участников основан на числовых Telegram ID. Никнейм не даёт доступа.
При создании профиля начисляется 100 000 монет. Повторный вход сохраняет баланс.
Все обычные локации открыты с нулевым весом. Для событий действуют условия события.
Доступны покупки за монеты. Игровых ботов в проекте нет.

## Добавить или удалить тестера

На HDC откройте каталог `D:\Apps\RiverKing\deploy\bait-test`. В локальном файле
`.env` измените только строку `BAIT_TESTER_IDS`. Укажите ID через запятую,
без @ и пробелов. Затем в PowerShell из этого каталога выполните

```powershell
docker compose up -d --no-deps --force-recreate app
```

Во время перезапуска вход кратковременно недоступен. При исключении ID перестают
работать и ранее выданные сессии. Сохранённый профиль остаётся в тестовой БД.
Не публикуйте `.env`, `config.properties` и `tunnel.token`.

## Автоловля

У новых тестеров нет подписки. На этом стенде призы с автоловлей пропускаются.
Для отдельного теста автоловли после согласования можно выдать доступ на сутки
уже вошедшему игроку штатным полем подписки. В PowerShell запустите

```powershell
docker compose exec postgres psql -U bait_test -d riverking_bait_test
```

В psql выполните

```sql
\\prompt 'Telegram ID ' tester
UPDATE users SET auto_fish_until = now() + interval '1 day'
WHERE tg_id = :'tester'::bigint RETURNING auto_fish_until;
```

Чтобы убрать доступ, задайте `auto_fish_until = NULL`. Перед отключением
остановите активную автоловлю командой `/stop_autocast`.

## Обновление стенда

[compose.yaml](compose.yaml) использует локальный образ из `TEST_RUNTIME_IMAGE`
как среду запуска. Файл `riverking-all.jar` из `./gradlew :jar` монтируется
отдельно. Сохраните предыдущую сборку для отката, перенесите новую в каталог
стенда и пересоздайте только приложение. Не подменяйте работающий JAR на месте.
Для проверки из внутренней сети выполните

```powershell
docker compose exec -T postgres wget -qO- http://app:5005/health
docker compose --profile public ps
```

Внешний туннель выделен только этому проекту. Разрешены `/app` и ресурсы,
`/bot`, `/api/auth/telegram` и игровые маршруты из списка разрешённых.
Все остальные пути возвращают 404. Webhook использует отдельный секрет,
Telegram Mini App проверяет подпись до сверки ID. При остановке используйте
`docker compose --profile public stop`. Не удаляйте тома.
