# Лабораторный проект

[![labs](https://github.com/utsx/abds/actions/workflows/energosbyt.lab.yml/badge.svg)](https://github.com/utsx/abds/actions/workflows/energosbyt.lab.yml)

Backend-сервис вымышленной ЖКХ-компании для практики по курсу «Архитектура систем обработки больших данных».

## С чего начать

1. **‼️ Настройте репозиторий** — проведите обязательную настройку контрибьюторов и защиты ветки (см. ниже)
2. **[Лабораторные работы](https://github.com/sitnikovik/abds/tree/master/lab)** — технические задания для каждой лабораторной работы
3. **[CONTRIBUTING.md](CONTRIBUTING.md)** — требования к структуре проекта, процесс разработки и проверки
4. **[Документация курса](https://github.com/sitnikovik/abds)** — методические материалы и дополнительные ресурсы

> [!IMPORTANT]
> Поменяйте `{your_username}` и `{your_repo}` в badge на ваши имя пользователя и название репозитория.

## Настройка репозитория

### Защита основной ветки

После создания репозитория из шаблона **обязательно настройте правила защиты для ветки `main`**:

1. Откройте **Settings** → **Branches** → **Add classic branch protection rule**
2. В поле **Branch name pattern** укажите: `main`
3. Включите следующие опции:
   - **Require a pull request before merging**
     - Require approvals: **1**: требует минимум одного одобрения перед слиянием
   - ***Require status checks to pass before merging***
     - Выберите *"autograder"*: проверит все лабораторные работы автоматически
     - ***Require branches to be up to date before merging*** (рекомендуется):
     требует, чтобы ветка PR была синхронизирована с последними изменениями из основной ветки перед слиянием
   - ***Do not allow bypassing the above settings***: запрещает обход настроек защиты ветки
4. Нажмите **Create** или **Save changes**

> ⚠️ **Важно:** Без этих настроек автоматические проверки не будут блокировать PR с ошибками.

### Добавление коллабораторов

Чтобы преподаватели могли проводить код-ревью:

1. Откройте **Settings** → **Collaborators**
2. Нажмите **Add people**
3. Добавьте всех кто есть в списке ревьюеров в файле [CODEOWNERS](CODEOWNERS)
4. Выберите роль: **Write** (или выше), иначе ревьюер не сможет одобрить PR

## Помощь

Возникли вопросы? → [@sitnikovik](https://t.me/sitnikovik)

## Ключи ClickHouse

| Таблица | Ключ сортировки | Причина |
| --- | --- | --- |
| `dim_realty`, `dim_gauges`, `dim_users` | `id` | Поиск по идентификатору. Версии собственника с одним ID замещаются. |
| `dim_tariffs` | `(id, valid_from)` | Сохраняет отдельные периоды одного тарифа. |
| `fact_gauge_bindings` | `(realty_id, gauge_id)` | Поиск установок объекта и схлопывание записей с одинаковыми ключом и версией. |
| `fact_meter_readings` | `(realty_id, reading_date)` | Запросы по объекту и периоду. Корректировка за дату замещает старую версию. |
| `fact_invoice` | `(realty_id, created_at)` | Выборка счетов объекта от новых к старым. |

Используется одна партиция на таблицу. У лабораторного набора ограниченный
трёхлетний период, а исправления и аннулирования должны попадать в одну партицию
с исходной строкой. `FINAL` даёт актуальный результат сразу после записи.
Для `DateTime` приложение выбирает версию с шагом не менее секунды относительно
предыдущей. Изменения сериализуются в одном экземпляре учебного сервиса.

## Ручная проверка

Запросы SQL ниже можно выполнить после `make setup` через
`./scripts/clickhouse.sh`. Для запросов HTTP используйте коллекцию Postman
или `curl`.

1. **SCD 1 и 3.** Через `PATCH /users/1` измените ФИО и дважды смените телефон.
   Актуальное ФИО, последний и предыдущий телефоны возвращает `GET /users/1`.
   ```sql
   SELECT id, fio, phone, phone_prev FROM dim_users FINAL WHERE id = 1;
   ```
2. **SCD 2.** Сравните `GET /tariffs?date=2026-06-30` и
   `GET /tariffs?date=2026-07-01`. На границе действует новая версия.
   ```sql
   SELECT id, valid_from, valid_to, price_day_kwph, price_night_kwph
   FROM dim_tariffs FINAL WHERE id = 1 ORDER BY valid_from;
   ```
   Сопоставьте суммы счетов с версией тарифа на дату каждого счёта.
   ```sql
   SELECT i.created_at, i.price,
          toUInt64(i.day_kw) * t.price_day_kwph + toUInt64(i.night_kw) * t.price_night_kwph AS expected
   FROM fact_invoice AS i
   INNER JOIN (SELECT * FROM dim_tariffs FINAL) AS t ON i.tariff_id = t.id
   WHERE i.realty_id = 1 AND i.created_at >= t.valid_from AND i.created_at < t.valid_to
   ORDER BY i.created_at;
   ```
3. **Корректировка показания.** Отправьте два показания за 2026-10-01 через
   `POST /realty/1/readings`. Запрос ниже и API вернут одно последнее значение.
   ```sql
   SELECT reading_date, day_kw, night_kw, created_at
   FROM fact_meter_readings FINAL WHERE realty_id = 1 AND reading_date = '2026-10-01';
   ```
4. **Замена счётчика.** Выполните `POST /realty/1/gauges` с `{"gauge_id": 2}`.
   SQL покажет новую активную установку с версией 2.
   ```sql
   SELECT realty_id, gauge_id, sign, version
   FROM fact_gauge_bindings FINAL WHERE realty_id = 1;
   ```
5. **Удаление ошибочной строки.** Сначала вставьте тестовую строку за дату
   за пределами сгенерированного периода. Затем удалите её и проверьте нулевой результат.
   ```sql
   INSERT INTO fact_meter_readings VALUES
       (1, 1, 1, 1, '2026-11-01', 999999, 300, '2026-11-01 12:00:00');
   ALTER TABLE fact_meter_readings DELETE
       WHERE realty_id = 1 AND reading_date = '2026-11-01' AND day_kw = 999999
       SETTINGS mutations_sync = 1;
   SELECT count() FROM fact_meter_readings FINAL
       WHERE realty_id = 1 AND reading_date = '2026-11-01';
   ```

## Схема и проверка лабораторной № 2

Объекты шардируются по `(id - 1) % 3`, чтобы лежать рядом со своими фактами. Остальные справочники шардируются по `id`. Тарифы с одним идентификатором остаются
на одном шарде независимо от даты начала версии. Все факты шардируются по
`(realty_id - 1) % 3`, что совпадает с маршрутизацией Kafka. Ключи сортировки
таблиц первой работы сохранены. Платежи сортируются по
`(realty_id, created_at, invoice_deadline)` для выдачи по объекту и времени.
Используется одна партиция на таблицу для ограниченного трёхлетнего датасета.

Перед заменой снимка `make load` проверяет типы и число строк всех CSV.
Продюсер записывает месяц показаний, платежи по его счетам и отметку
в `streamer_progress` одной транзакцией Kafka. При повторном запуске он
продолжает со следующего месяца. Платежи за октябрь 2026 года приходятся
на ноябрь. Для перехода со старого потока без отметок и полного повторного
прогона выполните `make teardown`, затем `make setup`.

После `make run` и `make setup` отправьте контрольное показание:

```sh
printf '%s\n' '{"realty_id":1,"user_id":1,"tariff_id":1,"gauge_id":1,"reading_date":"2026-10-01","day_kw":1250,"night_kw":300,"created_at":"2026-10-01 20:00:00"}' |
  docker compose exec -T energosbyt_kafka kafka-console-producer --bootstrap-server localhost:9092 --topic gauges_shard1
```

Этот запрос показывает размещение показания на двух репликах первого шарда:

```sql
SELECT hostName(), count()
FROM clusterAllReplicas('energosbyt', energosbyt.fact_meter_readings)
WHERE realty_id = 1 AND reading_date = '2026-10-01'
GROUP BY hostName();
```

Остановите `energosbyt_ch2` через `docker compose stop`, отправьте то же
показание с `day_kw = 1251` и `created_at = 2026-10-01 21:00:00`.
Выполните `docker compose start energosbyt_ch2` и повторите запрос.
Реплика должна догнать первую. Через `FINAL` и API должна быть видна только
актуальная версия:

```sh
curl -fsS 'http://localhost:18090/realty/1/readings?date_from=2026-10-01&date_to=2026-10-01'
```

Запустите `make streamer-start`. После полного прогона следующий запрос
должен вернуть 36 месяцев, а сумма платежей должна быть положительной и меньше
суммы счетов. Те же данные показывает Grafana на порту 3000.

```sql
SELECT toStartOfMonth(reading_date) AS month, sum(toUInt64(day_kw) + night_kw)
FROM energosbyt.fact_meter_readings_dist FINAL GROUP BY month ORDER BY month;

SELECT
    (SELECT sum(price) FROM energosbyt.fact_payments_dist) AS paid,
    (SELECT sum(price) FROM energosbyt.fact_invoice_dist) AS charged;
```

В локальном прогоне поток загрузил 1 096 000 показаний за 36 месяцев.
Число строк совпало на обеих репликах каждого шарда. Во время остановки
второй реплики новая версия показания была видна на первой. После
`SYSTEM SYNC REPLICA fact_meter_readings` вторая реплика и HTTP API вернули
одно показание со значением 1251. Отставание всех шести групп Kafka
после остановки продюсера было нулевым. Сумма оплат составила
4 053 469 000 копеек при начисленных 4 502 080 000 копеек.
