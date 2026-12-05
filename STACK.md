# Parity Backend — стек и архитектура

> Backend универсального календаря с групповыми расписаниями (оффлайн-first).
> Продуктовая спека: [../PROJECT.md](../PROJECT.md) · Статус фаз: [../PROGRESS.md](../PROGRESS.md) · Контракт событий: [PHASE1.md](PHASE1.md)
> Состояние: **серверная часть завершена** — 191 тест, `./gradlew check` зелёный.

---

## 1. Технологический стек

| Компонент | Версия | Для чего |
|---|---|---|
| Java | 21 (toolchain) | язык/рантайм |
| Spring Boot | 4.1.1 | каркас приложения |
| — spring-boot-starter-webmvc | | REST API (Tomcat, порт 8081) |
| — spring-boot-starter-data-jpa | | ORM (Hibernate 7), репозитории |
| — spring-boot-starter-security | | JWT-фильтр, пароли BCrypt |
| — spring-boot-starter-validation | | валидация DTO (`@Valid`) |
| — spring-boot-starter-flyway | | миграции БД |
| flyway-database-postgresql | | поддержка PG в Flyway |
| PostgreSQL | 17 | БД (единственная, Redis не используется) |
| ical4j | 4.1.0 | только **парсинг импорта** iCal; экспорт генерируется вручную |
| JaCoCo | плагин Gradle | гейт покрытия в `./gradlew check` |
| JUnit 5 + AssertJ | Boot-стартеры тестов | тесты |

Сборка: Gradle Kotlin DSL (`build.gradle.kts`). JSON — Jackson (tools.jackson, входит в Boot 4).
**Чего нет:** Docker обязателен не является (dev-БД — локальный PG), никаких ORM-магии сверх JPA, Lombok не используется (явные геттеры/сеттеры).

## 2. Запуск

```bash
# БД: локальный PostgreSQL 17 на порту 5433 (dev) — база parity/parity/parity
# (альтернатива: docker-compose.yml — postgres:17-alpine на 5433)
./gradlew bootRun          # сервер на http://127.0.0.1:8081, профиль dev
./gradlew check            # все тесты (БД parity_test на том же порту) + гейт покрытия
```

Профили: `dev` (application-dev.yml: локальная БД, SQL-логи), `prod` (env-переменные), `test` (application-test.yml: parity_test).

## 3. Структура кода (`src/main/java/com/parity/`)

| Пакет | Ответственность |
|---|---|
| `api/` | REST-контроллеры + DTO-records. Единый формат ошибок `{"code","message"}` через `ApiExceptionHandler` |
| `domain/` | JPA-сущности + enums. Здесь же sync-механика: `SyncStamps` (интерфейс), `SyncStampListener` (проставляет uid/change_seq на каждой записи), `SyncSequenceHolder` |
| `repository/` | Spring Data JPA (включая pull-запросы `findSyncWindow`, pessimistic-локи) |
| `security/` | `JwtService` (HS256 вручную), `JwtAuthenticationFilter` (личность = `sub`/user id), `SecurityConfig` |
| `service/` | Бизнес-логика фаз 0/1/4: auth+guest, расписания/роли, события, уведомления |
| `service/sync/` | Фаза 2: `SyncPushService`, `SyncPullService`, `SyncService`, `SyncMergeRules`, `SyncStateRepository` |
| `service/ical/` | Фаза 5: `ICalImportMapper` (ical4j), `ICalRuleResolver`, `ICalImportService`; экспорт — `service/ICalExportService` |
| `service/exception/` | `ApiException(status, code, message)` |

## 4. Фазы — что построено и где лежит

### Фаза 0 — auth, гость, роли
- `AuthService`: регистрация/логин/refresh-ротация (SHA-256 хэши, `replacedByTokenHash`)/logout
- Гость: `POST /auth/guest` — полноценная учётка (`is_anonymous`) + дефолт «Моё расписание»; регистрация = **upgrade той же строки**; `DELETE /me/wipe`
- `GuestCleanupJob` — TTL-чистка неактивных гостей (90 дней, cron)
- Роли `OWNER|ADMIN|MEMBER` (partial unique «ровно один OWNER»), расписания `PERSONAL|GROUP`, конверсия личное↔групповое, инвайты (ссылка / код+пароль, `role_granted`, expiry 30 дней)

### Фаза 1 — домен событий (контракт: PHASE1.md)
- `Event`/`EventException`: wall-clock + `tz_id` (UTC запрещён), all-day = `LocalDate`, DTEND эксклюзивен, `recurrence_id` неизменяем
- `RruleCodec` — 5 типов повторений ↔ raw RRULE RFC 5545; `RecurrenceExpander` — ленивое разворачивание; `OccurrenceService` — сетка occurrences
- `EventService` (CRUD мастера), `EventEditService`: THIS_OCCURRENCE (правка/отмена/восстановление) и THIS_AND_FUTURE (**разрез серии** транзакционно: UNTIL-обрезка + новый мастер + перенос exceptions + snap anchor)

### Фаза 2 — синхронизация (§9)
- V21: `uid uuid` (клиентский UUIDv7), `version` (= `@Version`), `change_seq` (sequence, штампуется listener'ом на каждой записи — и REST, и sync), `deleted_at` (tombstone), `updated_by`; `sync_state(device_id, user_id, last_op_id, pull_cursor)`
- `POST /v1/sync`: push (advisory lock per-user, opId-идемпотентность, батч ≤50 атомарен) + pull (`REPEATABLE READ`, boundary по change_seq, видимость по membership/owner, tombstones) в одном ответе; pull считается после коммита push
- `GET /v1/sync/bootstrap` — полный снапшот; unknown/чужой device или курсор «впереди» → 410 `CURSOR_INVALIDATED`
- Конфликты (`SyncMergeRules`, чистые функции): события per-field merge, расписания LWW, membership — только серверные команды, tombstone сильнее edit

### Фаза 4 — уведомления (сервер)
- `EventChangeRecorder`: diff jsonb по белому списку полей в той же транзакции правки; `edit_batch_id` для дайджеста
- `DigestWorker` (@Scheduled): окно ~7 мин / порог 10 изменений; схлопывание правок одного события (RESCHEDULED > CANCELLED > UPDATED > CREATED); автор пропускается; `notificationEnabled=false` → только лента; кап пушей в час
- `push_tokens`: `PUT/GET/DELETE /me/push-tokens` (token уникален = upsert)
- Лента: `GET /me/notifications`, `POST {id}/read`, `POST read-all`
- `PushSender` — интерфейс доставки wake-hint `{schedule_id, change_seq}`; реализация сейчас — **лог** (`LogPushSender`), каскад FCM→HMS→RuStore подключается новой реализацией при наличии ключей

### Фаза 5 — iCal
- Экспорт `GET /schedules/{id}/events.ics`: генерация RFC 5545 вручную (X-WR-CALNAME/X-WR-TIMEZONE/COLOR+X-APPLE, RRULE из raw, исключения как `RECURRENCE-ID` + `STATUS:CANCELLED`, экранирование, CRLF)
- Импорт `POST .../ical/preview` → `.../ical/confirm` (multipart, admin-only, stateless): ical4j-парсинг, группировка UID+RECURRENCE-ID, TZID-резолюция, per-event SKIPPED с причинами; confirm атомарен, повторный импорт = skip по uid
- `CUSTOM`: нераспознанные правила хранятся как raw-RRULE и считаются точно; структурное редактирование запрещено (`ICalRuleResolver` — незнакомые ключи RRULE = CUSTOM)

## 5. Модель данных (Flyway V1–V23)

| Миграции | Таблицы |
|---|---|
| V1–V7 | `users`, `schedules`, `memberships`, `invites`, `refresh_tokens`, `outbox_events` (не пишется, история), `notifications` |
| V20 | `events`, `event_exceptions` |
| V21 | sync-колонки (uid/version/change_seq/deleted_at/updated_by) на 6 синхронизируемых таблиц + `sync_state` |
| V22–V23 | `event_change`, `push_tokens`, rework `notifications`, `processed_at` |

Нумерация V8–V19 пропущена (исторически: после v1-пивота нумерация начата с V20). `ddl-auto: validate` — сущности обязаны точно совпадать со схемой.

## 6. Реестр эндпоинтов

**Auth/профиль:** `POST /auth/guest` · `POST /auth/register` (с JWT = upgrade) · `POST /auth/login` · `POST /auth/refresh` · `POST /auth/logout` · `GET/PATCH /me` · `DELETE /me/wipe`

**Расписания:** `POST /schedules` · `GET/PATCH/DELETE /schedules/{id}` · `GET /me/schedules` · `POST /schedules/{id}/leave` · `POST /schedules/{id}/owner` (transfer) · `GET /schedules/{id}/members` · `POST members/{mid}/promote` · `POST members/{mid}/demote` · `DELETE members/{mid}`

**Инвайты/вход:** `POST/GET /schedules/{id}/invites` · `DELETE .../invites/{id}` · `GET /invites/info?token=` · `POST /invites/{token}/accept` · `POST /schedules/join` (код+пароль)

**События (PHASE1.md):** `POST /schedules/{id}/events` · `GET /schedules/{id}/events` · `GET/PATCH/DELETE /events/{id}` · `GET /schedules/{id}/occurrences?from&to` · `GET /schedules/{id}/today` · `POST /events/{id}/occurrences/{date}/edit` (scope THIS_OCCURRENCE/THIS_AND_FUTURE) · `POST .../cancel` · `POST .../restore`

**Sync:** `POST /v1/sync` · `GET /v1/sync/bootstrap?deviceId=`

**Уведомления:** `PUT/GET/DELETE /me/push-tokens` · `GET /me/notifications` · `POST /me/notifications/{id}/read` · `POST /me/notifications/read-all`

**iCal:** `GET /schedules/{id}/events.ics` · `POST /schedules/{id}/ical/preview` · `POST /schedules/{id}/ical/confirm`

Ошибки всегда `{"code","message"}`; не-участник → 404 `SCHEDULE_NOT_FOUND` (существование не раскрывается).

## 7. Тесты (191)

| Уровень | Что покрывает |
|---|---|
| Юнит | `JwtService`, `TokenHasher`, `SyncMergeRules` (конфликтные правила), `RruleCodec`/`OccurrenceValues`/`RecurrenceExpander` (движок повторений), `ICalImportMapper` (16: TZID/DURATION/SKIPPED/экранирование) |
| Интеграционные (`*IT`, реальный PG `parity_test`) | `GuestLifecycleIT` (гость/upgrade/wipe/TTL), `ScheduleAccessRolesIT`, `ScheduleConversionIT`, `InviteFlowIT`, `SecurityEdgeIT`, события Фазы 1 (`integration/`, 7 классов), `SyncPushIT`/`SyncPullIT`/`SyncConflictsIT`, `NotificationsIT`, `ICalRoundTripIT` |

Гейт в `./gradlew check`: `service`+`security` ≥85% строк, `service` ≥75% веток.

## 8. Известные ограничения / заглушки (не баги — осознанный MVP)

1. **Push** — `LogPushSender` (лог вместо каскада FCM→HMS→RuStore); интерфейс готов, ключи провайдеров не подключены
2. `updated_by` проставляется только в push-пути sync (актор из REST-правок придет с event_change-лентой)
3. Cross-user инверсия change_seq↔commit при параллельных пачах **разных** пользователей (lock per-user); одна строка защищена `@Version`
4. `memberships.status=PENDING` заложен, заявки в группу — post-MVP
5. Дублирование access-логики в `ICalExportService` (не трогали `ScheduleService` в 5a) — кандидат на рефактор
6. Чёт/нечёт (DAYS_EVERY_N_WEEKS) якорится на `startDate` серии; split сохраняет сетку
7. `Notification`/`event_change` не синхронизируются на клиент (лента device-local, §12)
