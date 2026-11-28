# Фаза 1 — Домен событий (v2)

Ветка: `feat/phase1-events` (база — `deb530d` «feat: update v2», Фаза 0 параллельно идёт в main другим чатом).
Коммиты: `2caeaad` фундамент → `9080047` CRUD → `2a0fa9e` правки экземпляров → merge `f84ad4c`.

Реализовано: миграция V20 (`events` + `event_exceptions`), сущности, рекуррентное ядро (чистые классы без Spring), чтение occurrences, CRUD мастеров, поштучные правки/отмена/восстановление, разрез серии «это и все последующие». Без тестов и запуска — по договорённости, проверяем вместе в конце фазы.

---

## 1. Что через что реализовано (слои и классы)

```
EventController ──────► EventService ────► EventRepository ───► events (таблица)
   "  /occurrences      "        │
EventEditController ──► EventEditService ─► EventExceptionRepository ─► event_exceptions
                                  │
OccurrenceService (чтение) ◄──────┤
                                  ▼
        Рекуррентное ядро (без БД и Spring — чистые функции):
        RruleCodec        сборка/разбор RRULE-строк ("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO")
        RecurrenceExpander   какие даты — экземпляры серии; разворот в диапазон
        OccurrenceValues     эффективные значения экземпляра (наследование NULL-полей)
```

**Ключевое проектное решение:** паттерн повторения хранится канонической RRULE-строкой RFC 5545 (поле `events.rrule`) — так v2 готова к iCal-импорту/экспорту (Фаза 5) без конверсии, а «чёт/нечёт» — это просто `FREQ=WEEKLY;INTERVAL=2;BYDAY=...`. Модель исключений — как RECURRENCE-ID в RFC 5545: `event_exceptions.occurrence_date` хранит **оригинальную** дату экземпляра и никогда не меняется, даже если экземпляр перенесён (`start_date` внутри исключения).

### Роли классов

| Класс | Ответственность |
|---|---|
| `RruleCodec` | Сборка RRULE из структурных параметров (4 типа) и разбор обратно. `CUSTOM` (импорт) не разбирается структурно |
| `RecurrenceExpander` | `matches(event, date)` — принадлежность даты серии; `expand(event, from, to)` — даты экземпляров в диапазоне (прямым прыжком к началу диапазона, без итерации всей истории). Сетка `INTERVAL=N` якорится к ISO-неделе `start_date` мастера |
| `OccurrenceValues` | Слияние мастера и исключения в эффективные значения экземпляра; вычисляет статус (NORMAL/MODIFIED/MOVED/CANCELLED) и changedFields; `redundant()` — совпало ли исключение с мастером настолько, что строку можно удалить |
| `OccurrenceService` | Чтение: `range(scheduleId, from, to)` — все экземпляры всех событий расписания в диапазоне (пачечная загрузка исключений, без N+1; перенесённые «в диапазон» исключения достаются отдельным запросом `findMovedIntoRange`); `todayOccurrences` — в TZ расписания |
| `EventService` | CRUD мастеров: создание (валидация all-day/времён/TZ/паттерна, сборка rrule), список, получение, PATCH всей серии (changes-семантика, пересборка rrule, NONE↔серия), удаление; делегирует чтение occurrences в OccurrenceService |
| `EventEditService` | Экземпляры: правка THIS_OCCURRENCE (upsert исключения, автоудаление при redundant), отмена, восстановление; THIS_AND_FUTURE — правка мастера (первый экземпляр) или транзакционный разрез серии с переносом исключений |

### Как взаимодействуют (пример: запрос occurrences)

`EventEditController/EventController` → проверка членства (`MembershipRepository`) → `EventRepository.findOverlapping` (кандидаты-мастера по индексу `schedule_id, start_date`) → для каждого `RecurrenceExpander.expand` (даты-экземпляры в окне) → `OccurrenceValues.of` (мастер + `EventException`, если есть) → `Occurrence` (ответ). Все изменения мастеров/исключений заканчиваются `ScheduleRepository.bumpVersion` — версия расписания растёт (готовность к Фазе 2 sync и Фазе 4 уведомлениям).

---

## 2. Инварианты домена (проверяйте на них)

1. **`end_date` инклюзивен**; длительность (`end_date − start_date` мастера) наследуется всеми экземплярами серии.
2. **All-day**: `start_time/end_time/tz_id` обязаны быть null (CHECK-констрейнт в БД); timed-событие — все три not null. `tz_id` по умолчанию берётся из расписания.
3. **`occurrence_date` исключения неизменяем** и всегда указывает на оригинальную дату экземпляра — это якорь (recurrence-id), даже после переноса.
4. **`start_date` серии — всегда валидный экземпляр** (для `DAYS_EVERY_N_WEEKS` его день недели входит в `weekdays`, для `WEEKDAYS` — Пн–Пт). Разрез серии стартует хвост с реального экземпляра → сетка чёт/нечёт сохраняется автоматически.
5. **`series_end_date`** может быть null (бесконечная серия); у NONE — всегда null.
6. Серия → NONE удаляет все её исключения (CHECK БД: у NONE нет rrule).

---

## 3. Эндпоинты

Все — под JWT (`Authorization: Bearer …`). Права: мутации и создание — админ расписания (403 `ADMIN_REQUIRED`), чтение — любой активный участник, не-участник получает 404 `SCHEDULE_NOT_FOUND` (существование не раскрывается).

### CRUD мастеров (`EventController`)

| Метод | Путь | Действие |
|---|---|---|
| POST | `/schedules/{id}/events` | Создать событие/серию (201) |
| GET | `/schedules/{id}/events` | Список мастеров |
| GET | `/events/{eventId}` | Мастер по id |
| PATCH | `/events/{eventId}` | Изменить всю серию (changes-семантика) |
| DELETE | `/events/{eventId}` | Удалить серию целиком (204) |
| GET | `/schedules/{id}/occurrences?from&to` | Экземпляры в диапазоне (дефолт: сегодня в TZ расписания … +1 месяц) |
| GET | `/schedules/{id}/today` | Экземпляры на сегодня |

**CreateEventRequest** (POST):
```json
{
  "title": "Матанализ",
  "allDay": false,
  "startDate": "2026-11-30", "startTime": "10:00",
  "endDate":   "2026-11-30", "endTime":   "11:30",
  "tzId": "Europe/Moscow",          // опционально для timed (дефолт — TZ расписания); запрещено при allDay
  "location": "ауд. 305", "color": "#FF5733", "description": "…",
  "recurrenceKind": "DAYS_EVERY_N_WEEKS",   // NONE | DAILY | WEEKDAYS | EVERY_N_DAYS | DAYS_EVERY_N_WEEKS
  "intervalWeeks": 2,                      // для EVERY_N_DAYS — intervalDays
  "weekdays": ["MONDAY"],                   // для DAYS_EVERY_N_WEEKS (EnumSet)
  "seriesEndDate": "2027-01-31"             // только для серий; null = бесконечная
}
```
`CUSTOM` через API создать нельзя — 400 `INVALID_RECURRENCE` (зарезервирован для iCal-импорта).

**changes-семантика** (PATCH и occurrence-edit): ключ отсутствует = не менять; `null` = очистить (nullable-поля); значение = установить. Пустая карта — 400 `EMPTY_CHANGES`, неизвестный ключ — 400 `UNKNOWN_FIELD`. Ключи PATCH: `title, description, location, color, startDate, startTime, endDate, endTime, tzId, seriesEndDate, recurrenceKind, intervalDays, intervalWeeks, weekdays`. `allDay` менять нельзя — 400 `ALL_DAY_IMMUTABLE`.

**EventResponse** содержит всё, включая `rrule` (строку) и `seriesEndDate`.

### Экземпляры серий (`EventEditController`)

| Метод | Путь | Действие |
|---|---|---|
| POST | `/events/{eventId}/occurrences/{date}/edit` | Правка экземпляра или хвоста серии |
| POST | `/events/{eventId}/occurrences/{date}/cancel` | Отмена одного экземпляра (идемпотентна) |
| DELETE | `/events/{eventId}/occurrences/{date}/exception` | Снять правку/отмену, вернуть мастер (204, идемпотентен) |

`{date}` — `yyyy-MM-dd` и обязан быть экземпляром серии (404 `OCCURRENCE_NOT_FOUND`), иначе 400 `INVALID_DATE`. У NONE-события экземплярные операции запрещены — 409 `NOT_A_SERIES`.

**OccurrenceEditRequest**:
```json
{ "scope": "THIS_OCCURRENCE",        // или THIS_AND_FUTURE
  "changes": { "location": "ауд. 412", "startTime": "12:00" } }
```
Допустимые ключи: `title, startDate, startTime, endDate, endTime, location, color` (+ `seriesEndDate` только для THIS_AND_FUTURE на первом экземпляре).

**Ответ edit** — `OccurrenceEditResponse`:
- `EXCEPTION_APPLIED` (+eventId) — создано/обновлено исключение;
- `EXCEPTION_REMOVED` — после правки исключение совпало с мастером, строка удалена (статус экземпляра → NORMAL);
- `SERIES_UPDATED` (+eventId) — THIS_AND_FUTURE на первом экземпляре: правка мастера на месте;
- `SERIES_SPLIT` (+headEventId, +tailEventId) — серия разрезана.

**Ответ cancel** — `{"status":"CANCELLED","eventId":…,"occurrenceDate":"…"}`.

### Коды ошибок (полный список)

- **400**: `INVALID_RECURRENCE`, `START_DATE_NOT_MATCH_PATTERN`, `SERIES_END_BEFORE_START`, `ALL_DAY_FIELDS_FORBIDDEN`, `TIME_FIELDS_REQUIRED`, `INVALID_DATE_RANGE`, `INVALID_TIME_RANGE`, `INVALID_TIMEZONE`, `INVALID_DATE`, `INVALID_SCOPE`, `EMPTY_CHANGES`, `UNKNOWN_FIELD`, `INVALID_FIELD_VALUE` (в сообщении — имя поля), `NEW_DATE_NOT_MATCH_PATTERN` (перенос WEEKDAYS-серии на выходные), `INVALID_RANGE`
- **403**: `ADMIN_REQUIRED`
- **404**: `EVENT_NOT_FOUND`, `SCHEDULE_NOT_FOUND`, `OCCURRENCE_NOT_FOUND`
- **409**: `NOT_A_SERIES`, `CANCELLED_OCCURRENCE_CANNOT_EDIT`, `CANCELLED_OCCURRENCE_CANNOT_START_SERIES`

---

## 4. Как запустить (dev)

```bash
docker compose up -d postgres      # PG на 127.0.0.1:5433, БД parity/parity
./gradlew bootRun --args='--spring.profiles.active=dev'   # порт 8081
```

Миграции накатываются Flyway-ом при старте (V1–V10 + V20).

---

## 5. Кейсы применения для тестирования

Ниже — сценарии в порядке возрастания сложности. Даты подобраны под календарь: **28.11.2026 — суббота**, 30.11.2026 — понедельник, 14.12.2026 — понедельник через 2 недели. Базовая подготовка для всех кейсов:

```bash
# 1) регистрация и вход
curl -s -X POST localhost:8081/auth/register -H 'Content-Type: application/json' \
  -d '{"username":"tester","password":"secret123"}'
TOKEN=$(curl -s -X POST localhost:8081/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"tester","password":"secret123"}' | jq -r .accessToken)
AUTH="Authorization: Bearer $TOKEN"

# 2) расписание (создатель становится админом)
SCHED=$(curl -s -X POST localhost:8081/schedules -H "$AUTH" -H 'Content-Type: application/json' \
  -d '{"title":"Учебная","password":"group-pass","timezone":"Europe/Moscow"}' | jq -r .id)
```

### Кейс 1 — одиночное и all-day событие, чтение
1. Создать одиночное: `recurrenceKind: "NONE"`, 1 декабря 10:00–11:30 → 201, в ответе `rrule: null`.
2. Создать all-day: `allDay: true`, даты 5–6 декабря, БЕЗ startTime/endTime/tzId → 201. Попытка с `startTime` → 400 `ALL_DAY_FIELDS_FORBIDDEN`.
3. `GET /schedules/$SCHED/today` (сегодня, 28.11 — выходной: пусто) и `GET /schedules/$SCHED/occurrences?from=2026-12-01&to=2026-12-06`: ожидаются оба события, all-day приходит с `startTime/endTime = null`.
4. `POST` с `endDate < startDate` → 400 `INVALID_DATE_RANGE`; с `endTime <= startTime` в один день → 400.

### Кейс 2 — четыре типа повторений и сетка чёт/нечет
1. `DAILY` с 30.11, `seriesEndDate` 2026-12-04 → occurrences за 30.11–04.12: 5 штук.
2. `EVERY_N_DAYS, intervalDays: 3`, старт 30.11 → 30.11, 03.12, 06.12 …
3. `WEEKDAYS` со стартом 28.11 (суббота) → 400 `START_DATE_NOT_MATCH_PATTERN`.
4. **Чёт/нечет**: `DAYS_EVERY_N_WEEKS, intervalWeeks: 2, weekdays: ["MONDAY"]`, старт 30.11, бесконечная (`seriesEndDate` не передавать) → occurrences за декабрь: 30.11, 14.12, 28.12 — и **не** 7.12/21.12. В ответе `rrule: "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO"`.
5. `intervalWeeks: 0` → 400 `INVALID_RECURRENCE`; `weekdays: []` → 400.
6. Граница серии: occurrences с `from=2027-01-01` — пусто для серии с `seriesEndDate: 2026-12-31`.

### Кейс 3 — поштучная правка (THIS_OCCURRENCE)
На серии «пн раз в 2 недели» с 30.11:
1. `POST /events/{id}/occurrences/2026-12-14/edit`, scope THIS_OCCURRENCE, `changes: {"startTime":"12:00","location":"ауд. 412"}` → `EXCEPTION_APPLIED`.
2. `GET …/occurrences?from=2026-12-14&to=2026-12-14`: экземпляр 14.12 — `status: "MODIFIED"`, `changedFields: ["START","LOCATION"]` (или в порядке вычисления), время 12:00, ауд. 412; **28.12 остался 10:00**.
3. Ещё правка: `changes: {"startTime":"10:00","location":null}` — вернула исходные значения → `EXCEPTION_REMOVED` (строка удалена, статус NORMAL). Проверьте `GET` — поле location снова из мастера.
4. Перенос: `changes: {"startDate":"2026-12-15","startTime":"09:00"}` → экземпляр появляется 15.12 (вторник) со статусом `MOVED`; в выдаче 14.12 его больше нет. `GET /events/{id}` — мастер не изменился.
5. Отмена: `POST …/2026-12-28/cancel` → `CANCELLED`; occurrences за конец декабря — 28.12 отсутствует. Повторный cancel — тоже 200 (идемпотентно).
6. `DELETE …/2026-12-28/exception` → 204; 28.12 снова в выдаче со статусом NORMAL. Повторный DELETE — тоже 204.
7. Правка отменённого: `POST …/2026-12-28/edit` → 409 `CANCELLED_OCCURRENCE_CANNOT_EDIT` (сначала DELETE exception).

### Кейс 4 — «это и все последующие» (разрез серии) — центральный кейс
Серия «пн раз в 2 недели» с 30.11 по 31.01, поверх: правка 14.12 (12:00) и отмена 28.12 (из кейса 3 сбросьте edit-правку, cancel оставьте).

1. `POST /events/{id}/occurrences/2026-12-14/edit`, scope **THIS_AND_FUTURE**, `changes: {"startTime":"14:00","location":"корпус Б"}` → ответ `SERIES_SPLIT`, запомните `headEventId` (= старый id) и `tailEventId`.
2. Проверки после разреза:
   - `GET /events/{headId}`: `seriesEndDate: 2026-12-13` (день до точки разреза).
   - `GET /events/{tailId}`: `startDate: 2026-12-14`, `startTime: 14:00`, `rrule` тот же (`FREQ=WEEKLY;INTERVAL=2;BYDAY=MO`), `seriesEndDate: 2027-01-31` — унаследован от старой головы, **сетка чётности сохранена** (следующие: 28.12, 11.01, 25.01).
   - **Перенос исключений**: правка от 14.12 «слита» в хвост (на хвосте нет исключения на 14.12), а отмена 28.12 переехала на хвост — `GET occurrences?from=2026-12-20&to=2027-01-05`: 28.12 отсутствует. Это то место, где чаще всего теряют данные — проверяйте явно.
   - Полный `GET /schedules/$SCHED/occurrences?from=2026-11-30&to=2027-01-31`: до 14.12 — старые времена, с 14.12 — 14:00/корпус Б, кроме отменённого 28.12.
3. Разрез на **первом** экземпляре: у хвоста возьмите `tailId`, повторите edit THIS_AND_FUTURE с `startDate` = первому экземпляру хвоста → ответ `SERIES_UPDATED` (мастер правится на месте, новый id не создаётся).
4. THIS_AND_FUTURE по отменённой дате (сначала отмените какой-нибудь экземпляр) → 409 `CANCELLED_OCCURRENCE_CANNOT_START_SERIES`.

### Кейс 5 — правка всей серии (PATCH)
1. `PATCH /events/{tailId}` с `changes: {"color":"#00FF00","title":"Матанализ 2"}` → вся серия перекрашена, occurrences показывают новый title/color везде, включая экземпляры с исключениями (исключения наследуют поля, которые не переопределяли).
2. `changes: {"recurrenceKind":"DAYS_EVERY_N_WEEKS","intervalWeeks":1,"weekdays":["MONDAY","THURSDAY"]}` на серии, чей startDate — понедельник → rrule пересобран, появляются четверги. Если бы startDate был не из множества — 400 `START_DATE_NOT_MATCH_PATTERN`.
3. Серия → NONE: `changes: {"recurrenceKind":"NONE"}` → `rrule/seriesEndDate = null`, все исключения удалены (occurrences показывают единственный экземпляр на startDate, статусы NORMAL).
4. NONE → серия обратно — работает от текущего startDate.
5. `changes: {"allDay":true}` → 400 `ALL_DAY_IMMUTABLE`; `changes: {}` → 400 `EMPTY_CHANGES`; `changes: {"foo":1}` → 400 `UNKNOWN_FIELD`.

### Кейс 6 — права и маскировка
1. Второй пользователь: `join` по коду+паролю → `GET occurrences` работает (участник), `POST events` → 403 `ADMIN_REQUIRED`, `POST …/cancel` → 403.
2. Третий пользователь НЕ вступает: `GET /events/{id}` → 404 `SCHEDULE_NOT_FOUND` (не 403 — существование не раскрываем).
3. Удаление серии (`DELETE /events/{id}`) — 204; повторный GET → 404 `EVENT_NOT_FOUND`.

### Кейс 7 — граничные даты-времена (быстрая проверка варьирования)
1. Многодневное событие: 30.11 10:00 → 2.12 09:00 (правильный интервал) → occurrences за окно 1–2.12 показывает экземпляр с корректными endDate/endTime (наследование длительности работает).
2. `endTime` раньше `startTime` при одной дате → 400; правка экземпляра на `startDate == endDate, endTime < startTime` → 400 `INVALID_TIME_RANGE`.
3. Невалидные `{date}` в пути (`2026-13-40`) → 400 `INVALID_DATE`; несуществующий экземпляр (`/occurrences/2026-12-15/edit` на понедельничной серии) → 404 `OCCURRENCE_NOT_FOUND`.
4. `from > to` у occurrences → 400 `INVALID_RANGE`.

---

## 6. Что дальше (по плану Фазы 1 → 2)

- Перенумерация V20 → очередную свободную после merge с Фазой 0 (у неё свои V5–V10) — при merge в main.
- `first_start/last_end` индексные колонки для больших расписаний — пока обходимся `findOverlapping` (достаточно для MVP-объёмов).
- `CUSTOM`-тип (структурно нередактируемый) — активируется в Фазе 5 (iCal-импорт).
- Тесты: юнит на `RecurrenceExpander`/`OccurrenceValues` (чёт/нечёт, DST-переходы 31.10/30.10, redundant-логика) и интеграционные на разрез серии — когда скажете «пора».
