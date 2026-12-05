# PROJECT_MAP — карта проекта Parity (backend)

> **Документ-навигатор**: позволяет осознать проект целиком, пройти его модулями, поднять в IDEA, протестировать API через Postman и перерисовать архитектуру на A4.
> Соседние документы: [README.md](README.md) (витрина), [PHASE1.md](PHASE1.md) (контракт событий), [../PROGRESS.md](../PROGRESS.md) (статус фаз), [../PROJECT.md](../PROJECT.md) (продуктовая спека).

## Содержание

| Раздел | Тема | Время |
|---|---|---|
| [0. Введение](#0-введение-и-как-пользоваться-этим-документом) | как читать документ | 5 мин |
| [Заход 0 — Скелет](#заход-0--скелет-стек-конфиги-запуск-дерево) | стек, конфиги, запуск, дерево | 40–60 мин |
| [Заход 1 — Доменная модель и sync-механика](#заход-1--доменная-модель-и-sync-механика) | @Entity, uid/change_seq | 1 ч |
| [Заход 2 — Рекуррентное ядро (RRULE)](#заход-2--рекуррентное-ядро-rrule) | 5 типов, исключения, разрез | 1–1.5 ч |
| [Заход 3 — Синхронизация](#заход-3--синхронизация-pushpulltombstonesmerge) | push/pull/tombstones/merge | 1 ч |
| [Заход 4 — Безопасность и auth](#заход-4--безопасность-и-auth) | JWT, гость, права | 40 мин |
| [Заход 5 — API и Postman](#заход-5--api-и-postman) | все эндпоинты + коллекция | 1–1.5 ч |
| [Заход 6 — Сценарии e2e и план изучения](#заход-6--сценарии-end-to-end-и-план-изучения) | сквозные сценарии, IDEA, чек-листы | 1–2 ч |
| [Заход 7 — Диаграмма «на бумагу» + индекс](#заход-7--диаграмма-на-бумагу--индекс) | A4-схема, индекс | 20 мин |
| [Что осталось непокрытым](#что-осталось-непокрытым) | честный список дыр | — |

---

## 0. Введение и как пользоваться этим документом

**Parity** — backend универсального календаря: личные и групповые расписания, повторения по RRULE (RFC 5545), поштучная правка серий, гостевой режим, оффлайн-first синхронизация за один round-trip, дайджест-уведомления, импорт/экспорт iCal. Серверная часть завершена (191 тест зелёный); дальше — клиенты (Android KMP, iOS, веб).

Документ читается **по заходам** (один заход ≈ один вечер или его часть), от скелета к сценарием. Порядок рекомендованный: 0 → 1 → 4 → 2 → 3 → 5 → 6 → 7. Каждая таблица проверена по коду; то, чего я не видел или что неоднозначно, помечено **⚠️ требует уточнения** — не игнорируй эти метки.

Список заходов:
1. **Заход 0** — скелет: стек, конфиги, миграции, дерево, запуск (~40–60 мин)
2. **Заход 1** — доменная модель и sync-механика (~1 ч)
3. **Заход 2** — рекуррентное ядро RRULE (~1–1.5 ч)
4. **Заход 3** — синхронизация: push/pull/tombstones/merge (~1 ч)
5. **Заход 4** — безопасность и auth (~40 мин)
6. **Заход 5** — API и Postman (~1–1.5 ч)
7. **Заход 6** — сценарии end-to-end и план изучения (~1–2 ч)
8. **Заход 7** — диаграмма «на бумагу» + индекс (~20 мин)

⚠️ **Требует уточнения (не видел / не открывал в этой ревизии):**
- `HELP.md` — сгенерированная Spring Initializr заглушка, содержимое не проверял
- `LICENSE` — тип лицензии (в README указан MIT-бейдж) ⚠️
- `service/ical/ICalImportMapper.java` (635 строк) — видел публичный API и классификацию, не валидировал каждую ветку парсинга
- `service/sync/SyncPushService.java` (644 строки) — видел контракт/ключевые ветки, не построчно
- `application-prod.yml` **не переопределяет `app.jwt.secret`** — в проде используется dev-секрет из `application.yml`; для реального деплоя это надо чинить ⚠️

---

## Заход 0 — Скелет: стек, конфиги, запуск, дерево

### Что за продукт (1 абзац)

Backend «Parity» — REST-сервер расписаний на Spring Boot. Клиенты (Android/iOS/web) держат локальную БД как источник правды на устройстве и синхронизируются с сервером одним вызовом `POST /v1/sync` (push своих изменений + pull чужих). Сервер хранит повторения как raw RRULE-строки RFC 5545, разворачивает их лениво, поддерживает поштучную правку серий и «это и все последующие» (разрез серии). Групповые расписания с ролями OWNER/ADMIN/MEMBER, гостевой режим с полноценной гостевой учёткой, дайджест-уведомления об изменениях, импорт/экспорт iCal.

### Стек

| Компонент | Версия | Зачем |
|---|---|---|
| Java | 21 (Gradle toolchain) | язык/рантайм |
| Spring Boot | 4.1.1 | каркас: Web MVC (порт 8081), Data JPA (Hibernate 7), Security, Validation, Flyway |
| PostgreSQL | 17 | единственная БД |
| ical4j | 4.1.0 | **только парсинг импорта** .ics; экспорт генерируется вручную (`ICalExportService`) |
| Jackson (tools.jackson) | входит в Boot 4 | JSON REST + jsonb-поля (`diff`, `payload`) |
| JaCoCo | плагин | гейт покрытия в `./gradlew check` |
| JUnit 5 + AssertJ | Boot-стартеры | тесты |

### `build.gradle.kts` — зависимости

| Зависимость | Назначение | Где используется |
|---|---|---|
| `spring-boot-starter-webmvc` | REST/Tomcat | все контроллеры `api/` |
| `spring-boot-starter-data-jpa` | ORM + репозитории | `domain/`, `repository/` |
| `spring-boot-starter-security` | JWT-фильтр, BCrypt | `security/` |
| `spring-boot-starter-validation` | `@Valid`, `@NotBlank` и т.п. | DTO в `api/*Dtos.java` |
| `spring-boot-starter-flyway` + `flyway-database-postgresql` | миграции схемы | `db/migration/` |
| `org.mnode.ical4j:ical4j:4.1.0` | парсинг импорта | `service/ical/ICalImportMapper` |
| `org.postgresql:postgresql` (runtimeOnly) | JDBC-драйвер | Spring DataSource |
| `*-test` стартеры + `junit-platform-launcher` | тесты | `src/test/` |
| плагин `jacoco` | отчёт + гейт ≥85% line (service/security), ≥75% branch (service) | `./gradlew check` |

### Конфигурация по профилям

Активный профиль: `dev` (`application.yml: spring.profiles.active`).

| Параметр | dev | prod | test | Кто читает |
|---|---|---|---|---|
| `server.port` | 8081 | 8081 | random (Spring Boot test) | Tomcat |
| `spring.datasource.url` | `127.0.0.1:5433/parity` | `${DB_URL}` | `127.0.0.1:5433/parity_test` | Hibernate + `JdbcTemplate` (sync, дайджест) |
| credentials | parity/parity | `${DB_USER}` / `${DB_PASSWORD}` | parity/parity | — |
| `spring.jpa.hibernate.ddl-auto` | `validate` | `validate` | `validate` | Hibernate (схема — только Flyway; расхождение = падение старта) |
| `spring.jpa.open-in-view` | false | false | false | — (осознанно: ленивые ленивости не тянутся в контроллеры) |
| `app.jwt.secret` | dev-заглушка | ⚠️ **не переопределён** — унаследует dev-секрет | тестовый | `JwtService` |
| `app.jwt.access-expiration-seconds` | 900 | 900 | 900 | `JwtService` |
| `app.jwt.refresh-expiration-seconds` | 1209600 (14 дней) | 1209600 | 1209600 | `JwtService` |
| `app.guest.ttl-days` / `cleanup-cron` | 90 / `0 0 4 * * *` | те же | те же | `GuestCleanupJob` |
| `app.notif.digest-window-seconds` / `digest-poll-seconds` / `max-push-per-hour` | 420 / 60 / 10 | те же | те же | `DigestWorker` |
| `logging.level.org.hibernate.SQL` | debug | — | warn | логи |

### `docker-compose.yml`

Поднимает **только PostgreSQL**: образ `postgres:17-alpine`, контейнер `parity-postgres`, БД/юзер/пароль = `parity/parity/parity`, порт `5433:5432`, volume `parity_pgdata`, healthcheck `pg_isready`. Redis отсутствует (убран при пивоте v1→v2). Текущий dev может работать и без docker — локальный Homebrew PG 17 на том же порту.

### Flyway-миграции (`src/main/resources/db/migration/`)

| Файл | Что делает |
|---|---|
| `V1__create_users` | `users` (username unique, password_hash, created/updated) |
| `V2__create_schedules` | `schedules` v2: `kind PERSONAL\|GROUP`, `name`, `color`, `guest_access_enabled`, `owner_user_id` (CHECK: personal⇒owner задан, group⇒owner null), `timezone`, `version` |
| `V3__create_memberships` | `memberships`: `role OWNER\|ADMIN\|MEMBER`, `status ACTIVE\|PENDING`, soft-leave `left_at`; partial unique «активное членство» и «ровно один OWNER» |
| `V4__create_invites` | `invites`: `token_hash` (SHA-256, unique), `code` (уникальный lookup-ключ), `role_granted` (CHECK: не OWNER), `password_hash`, expiry/max_uses/used_count/revoked_at |
| `V5__create_refresh_tokens` | refresh-токены: `token_hash` unique, `replaced_by_token_hash` (ротация), `revoked_at` |
| `V6__create_outbox_events` | **legacy**-буфер событий; с Фазы 4 не пишется (таблица сохранена как история) |
| `V7__create_notifications` | лента v1 (переписана в V22) |
| `V20__create_events` | `events` + `event_exceptions`: RRULE-модель (wall-clock + `tz_id`, `is_all_day`, `recurrence_kind`, raw `rrule`, `series_end_date`, CHECK: NONE⇒без rrule, остальные⇒с rrule; исключения — `occurrence_date` = оригинальное начало, `is_cancelled`, NULL-поля = наследовать) |
| `V21__add_sync_columns` | sync-колонки на 6 таблиц (`uid uuid` unique, `version`, `change_seq`, `deleted_at`, `updated_by`), sequence `sync_change_seq`, таблица `sync_state(device_id, user_id, last_op_id, pull_cursor)` |
| `V22__create_notifications_v2` | `event_change` (diff jsonb, `edit_batch_id`), `push_tokens` (token unique = upsert), rework `notifications` (привязка к event_change) |
| `V23__add_event_change_processed` | `event_change.processed_at` + partial index — маркер дайджест-воркера |

Нумерация V8–V19 пропущена осознанно (перенумерация после пивота v1→v2; историю не трогали). Осторожно: **редактировать применённую миграцию нельзя** (Flyway checksum).

### Дерево `src/main/java/com/parity/`

```
ParityApplication        — @SpringBootApplication + @EnableScheduling (точка входа)
api/                     — 11 REST-контроллеров + *Dtos.java (records + валидация)
  ├ AuthController       — /auth/guest|register|login|refresh|logout
  ├ UserController       — GET/PATCH /me, DELETE /me/wipe
  ├ ScheduleController   — CRUD расписаний, leave, owner-transfer, members, promote/demote
  ├ InviteController     — инвайты (создание/список/ревок/info/accept), /schedules/join
  ├ EventController      — CRUD событий, occurrences, today
  ├ EventEditController  — поштучные правки серии (edit/cancel/restore, THIS_AND_FUTURE)
  ├ SyncController       — POST /v1/sync, GET /v1/sync/bootstrap
  ├ PushTokenController  — /me/push-tokens (upsert/список/удаление)
  ├ NotificationController — лента /me/notifications + read
  ├ ICalExportController — GET /schedules/{id}/events.ics
  ├ ICalImportController — POST .../ical/preview, .../ical/confirm (multipart)
  └ ApiExceptionHandler  — @RestControllerAdvice: всё в {"code","message"}
domain/                  — 12 сущностей + 8 enums + sync-механика
  ├ User, Schedule, Membership, Invite, RefreshToken        — фаза 0
  ├ Event, EventException, OccurrenceStatus                  — фаза 1
  ├ SyncState, SyncStamps, SyncStampListener, SyncSequenceHolder — фаза 2
  ├ EventChange, PushToken, Notification                     — фаза 4
  └ Role, ScheduleKind, MembershipStatus, RecurrenceKind,
    NotificationAction, PushPlatform, PushProvider           — enums
repository/              — Spring Data JPA; ключевые: findSyncWindow (pull-видимость),
                           findByUid, findByTokenHashForUpdate (pessimistic), deleteInactiveGuests
security/                — JwtService (HS256 вручную), JwtAuthenticationFilter,
                           SecurityConfig (правила доступа), UserPrincipal
service/                 — AuthService, ScheduleService, InviteService, GuestCleanupJob (фаза 0);
                           EventService, EventEditService, OccurrenceService, RruleCodec,
                           RecurrenceExpander, OccurrenceValues, EventChangeRecorder (фаза 1/4);
                           DigestWorker, NotificationService, PushTokenService,
                           PushSender + LogPushSender (фаза 4);
                           TokenHasher, UserDetailsServiceImpl; exception/ApiException
service/sync/            — SyncService (оркестратор), SyncPushService, SyncPullService,
                           SyncMergeRules (чистые функции конфликтов), SyncSequenceInitializer
service/ical/            — ICalImportMapper (ical4j-парсинг), ICalRuleResolver, ICalImportService
```

### Поднять с нуля — чек-лист

1. **JDK 21** (`java -version` → 21.x). IDEA: File → Project Structure → SDK 21, Gradle JVM 21.
2. **БД на 5433**: `docker compose up -d` **или** локальный PG 17 (`brew services start postgresql@17`, порт 5433 в `postgresql.conf`). Нужны база+роль `parity/parity` (для тестов ещё `parity_test`, владелец parity).
3. **Gradle sync** в IDEA (правый Gradle-панель → Reload). Должен резолвнуть ical4j 4.1.0 из Maven Central.
4. **`./gradlew bootRun`** → в логах: `Migrating schema "public" to version ... 23`, `Started ParityApplication`, `Tomcat started on port 8081`.
5. **Smoke**: `curl -X POST http://127.0.0.1:8081/auth/guest` → 201 + `{"accessToken":...,"refreshToken":...}`.
6. **Тесты**: `./gradlew check` → BUILD SUCCESSFUL, 191 тестов (требует `parity_test`; иначе упадёт на Flyway/контексте).

### Внешние зависимости

```mermaid
graph TD
    A["Android / iOS / Web клиенты"] -->|"REST + JWT Bearer"| B["Spring Boot :8081<br/>ParityApplication"]
    B -->|"Hibernate / JdbcTemplate"| C[("PostgreSQL :5433<br/>parity + parity_test")]
    B -->|"парсинг .ics (импорт)"| D["ical4j 4.1.0"]
    B -->|"wake-hint {schedule_id, change_seq}"| E["Push-каскад<br/>FCM → HMS → RuStore<br/>(сейчас: LogPushSender)"]
    B -->|"nextval('sync_change_seq')"| C
```

### 💡 Что я должен уметь объяснить после этого захода

1. Почему схема создаётся только Flyway и что случится при расхождении с `@Entity` (validate → старт падает).
2. Зачем `uid` отдельно от PK и почему change_seq штампуется приложением, а не триггером.
3. Что значит «разрыв V8–V19» в миграциях и почему это безопасно.
4. Чем dev-БД отличается от test-БД и почему тесты не должны работать с `parity`.
5. Какой единственный внешний сервис-зависимость у сервера и что уже заглушено (push).
6. Где посмотреть живую схему (Flyway-файлы) и почему нельзя править применённые миграции.
7. Как поднять проект с нуля на чистой машине за ~10 минут.

---

## Заход 1 — Доменная модель и sync-механика

### Сущности (@Entity)

| Класс | Таблица | Ключевые поля | Связи | Констрейнты/индексы |
|---|---|---|---|---|
| `User` | `users` | username (unique), password_hash, is_anonymous, last_active_at | updated_by → self (SET NULL) | uq_users_username; uq_users_uid |
| `Schedule` | `schedules` | kind, name, color, guest_access_enabled, timezone, @Version | owner → User (nullable, только PERSONAL) | CHECK kind/personal⇔owner; idx owner |
| `Membership` | `memberships` | role, status, notification_enabled, joined_at, left_at (soft-leave) | schedule, user (CASCADE) | uq (schedule,user) active; uq «ровно один OWNER» |
| `Invite` | `invites` | token_hash (unique), code (unique), role_granted, password_hash, expires_at, max_uses, used_count, revoked_at | schedule (CASCADE), created_by | CHECK role_granted ≠ OWNER |
| `RefreshToken` | `refresh_tokens` | token_hash (unique), expires_at, revoked_at, replaced_by_token_hash | user (CASCADE) | idx user_id |
| `Event` | `events` | title/description/location/color, all_day, start/end_date+time, tz_id, recurrence_kind, rrule, series_end_date, created_by | schedule (CASCADE) | CHECK NONE⇔без rrule и наоборот; CHECK all_day times; CHECK end>start |
| `EventException` | `event_exceptions` | occurrence_date, cancelled, nullable-перегрузки (title/даты/время/location/color) | event (CASCADE) | **unique(event_id, occurrence_date)** — один exception на экземпляр |
| `SyncState` | `sync_state` | device_id (PK, uuid), last_op_id, pull_cursor | user (CASCADE) | idx user_id |
| `EventChange` | `event_change` | action, diff (jsonb), edit_batch_id, processed_at | schedule (CASCADE), event (SET NULL), actor | idx (schedule_id, created_at); partial idx unprocessed |
| `PushToken` | `push_tokens` | platform, provider, token (**unique глобально** = upsert) | user (CASCADE) | idx user_id |
| `Notification` | `notifications` | title, body, payload (jsonb), read_at | user (CASCADE), schedule/event/event_change (SET NULL) | idx (user_id, created_at) |
| `OutboxEvent` | `outbox_events` | legacy v1-буфер; **с Фазы 4 не пишется** | schedule | оставлен как история |

### Enums

| Enum | Значения → смысл |
|---|---|
| `Role` | OWNER (создатель, ровно один) / ADMIN (управление событиями и участниками) / MEMBER (просмотр + личный слой) |
| `ScheduleKind` | PERSONAL (без membership, owner_user_id) / GROUP (через membership) |
| `MembershipStatus` | ACTIVE / PENDING (заложено, заявки — post-MVP) |
| `RecurrenceKind` | NONE / DAILY / WEEKDAYS / EVERY_N_DAYS / DAYS_EVERY_N_WEEKS / CUSTOM |
| `NotificationAction` | CREATED / UPDATED / RESCHEDULED / CANCELLED |
| `PushPlatform` | ANDROID / IOS |
| `PushProvider` | FCM / HMS / RUSTORE / APNS |
| `OccurrenceStatus` | NORMAL / MODIFIED / MOVED / CANCELLED — статус экземпляра в выдаче occurrences |

### ER-диаграмма

```mermaid
erDiagram
    USERS ||--o{ SCHEDULES : "owner (PERSONAL)"
    USERS ||--o{ MEMBERSHIPS : ""
    SCHEDULES ||--o{ MEMBERSHIPS : ""
    USERS ||--o{ INVITES : "created_by"
    SCHEDULES ||--o{ INVITES : ""
    SCHEDULES ||--o{ EVENTS : ""
    EVENTS ||--o{ EVENT_EXCEPTIONS : ""
    USERS ||--o{ REFRESH_TOKENS : ""
    USERS ||--o{ PUSH_TOKENS : ""
    USERS ||--o{ SYNC_STATE : ""
    SCHEDULES ||--o{ EVENT_CHANGE : ""
    EVENTS ||--o{ EVENT_CHANGE : ""
    USERS ||--o{ EVENT_CHANGE : "actor"
    USERS ||--o{ NOTIFICATIONS : ""
    SCHEDULES ||--o{ NOTIFICATIONS : ""
    EVENTS ||--o{ NOTIFICATIONS : ""
    EVENT_CHANGE ||--o{ NOTIFICATIONS : ""
```

### Как работают uid и change_seq на каждой записи

Три класса, ноль магии:

| Класс | Роль |
|---|---|
| `domain/SyncStamps.java` | интерфейс-маркер: `getUid/setUid`, `getChangeSeq/setChangeSeq`. Реализуют 6 синхронизируемых сущностей |
| `domain/SyncStampListener.java` | JPA-listener (`@EntityListeners` на каждой из 6 сущностей). `@PrePersist`: uid = randomUUID если клиент не прислал; change_seq = nextval если null. `@PreUpdate`: change_seq = nextval **всегда** (любая запись = новое изменение для pull) |
| `domain/SyncSequenceHolder.java` | статический мост к `JdbcTemplate` (listener инстанцирует Hibernate, а не Spring). Инициализирует `service/sync/SyncSequenceInitializer` на `ApplicationReadyEvent` |

Поток: «клиент POST-ит событие → Hibernate persist → `@PrePersist` → uid уже от клиента (UUIDv7), change_seq = `nextval('sync_change_seq')` в **той же транзакции** → при коммите строка становится видимой для pull (`findSyncWindow` ищет `change_seq > cursor`)». Результат: REST-записи и sync-записи неотличимы для клиента. Тест-доказательство: `SyncPullIT.restWritesVisibleInPull`.

Важно: `version` — это Hibernate `@Version` (optimistic lock), она же sync-версия. `updated_by` проставляется только в push-пути (актор известен там явно).

### Миграции ↔ JPA-поля

| Поле | Миграция |
|---|---|
| users/schedules/memberships/invites/event(s)/event_exceptions базовые | V1–V4, V20 |
| refresh_tokens | V5 |
| event_change, push_tokens, notifications-v2 | V22 |
| uid/version/change_seq/deleted_at/updated_by + sync_state + sequence | V21 |
| event_change.processed_at | V23 |

### 💡 Самопроверка

1. Почему `Schedule.owner` nullable, а CHECK-констрейнт вместо приложения?
2. Что сломается, если убрать partial unique «ровно один OWNER»?
3. Куда попадает change_seq при UPDATE через REST? Через sync-оп?
4. Почему `EventException.occurrence_date` иммутабелен и что он означает после переноса экземпляра?
5. Чем tombstone (`deleted_at`) отличается от физического delete и где каждый используется?
6. Почему listener'у нужен `SyncSequenceHolder`, а не `@Autowired`?
7. Что увидит клиент в pull, если REST-контроллер создал строку без uid?

---

## Заход 2 — Рекуррентное ядро (RRULE)

### Классы (все — чистые, без Spring/БД; это осознанно: тестируемость и переносимость в KMP-клиент)

| Класс | Назначение | Вход → Выход |
|---|---|---|
| `service/RruleCodec.java` | мост «наш тип ↔ RRULE-строка». `build(kind, intervalDays, intervalWeeks, weekdays)` → raw; `parse(rrule)` → `Pattern(freq, interval, weekdays)` | см. таблицу видов ниже |
| `service/RecurrenceExpander.java` | разворачивает raw-RRULE + anchor в **последовательность дат** (лениво, в заданном окне; через zone rules — DST-безопасно) | (event-параметры, окно) → итератор LocalDate |
| `service/OccurrenceValues.java` | «эффективные значения» экземпляра: мастер + exception, NULL-поля = наследовать; `redundant()` — вернулся ли экземпляр к мастеру | (master, date, exception) → снимок значений |
| `service/OccurrenceService.java` | сборка выдачи для клиента: `range(userId, scheduleId, from, to)`, `today(scheduleId)` — развёрнутые экземпляры со статусами `OccurrenceStatus` | запрос → список occurrences |

⚠️ Точные окна/подписи `RecurrenceExpander` смотри в самом классе и `RecurrenceExpanderTest` — здесь передано намерение, не сигнатуры.

### 5 видов повторений (+CUSTOM)

| Kind | RRULE | Пример раскрытия |
|---|---|---|
| `DAILY` | `FREQ=DAILY` | каждый день от startDate |
| `WEEKDAYS` | `FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR` | пн–пт |
| `EVERY_N_DAYS` | `FREQ=DAILY;INTERVAL=3` | каждые 3 дня |
| `DAYS_EVERY_N_WEEKS` | `FREQ=WEEKLY;INTERVAL=2;BYDAY=MO` | **чёт/нечёт**: понедельник каждой 2-й недели; сетка якорится на `startDate` серии — при разрезе anchor сохраняется |
| `CUSTOM` | любой raw (`FREQ=MONTHLY;BYSETPOS=-1;BYDAY=FR`) | считается точно `RecurrenceExpander`-ом; структурное редактирование запрещено |

`seriesEndDate` → при экспорте превращается в `UNTIL`; при импорте `UNTIL` → `seriesEndDate`.

### Исключения серии (RECURRENCE-ID-семантика)

- `event_exceptions.occurrence_date` = **оригинальная** дата экземпляра, иммутабельна. Перенос экземпляра меняет поля даты/времени в exception, но НЕ ключ.
- `cancelled=true` → экземпляр исчезает из выдачи (поштучное удаление).
- NULL-поля exception = наследовать от мастера (`OccurrenceValues.of`).
- «Это и все последующие» (`splitSeries` в `EventEditService`): (1) мастер обрезается `seriesEndDate = date-1`; (2) создаётся новый мастер-«хвост» с новых значений; (3) exceptions с `occurrence_date >= date` перепривязываются к хвосту; exception ровно на дату разреза удаляется (его эффект уже влит в хвост). Транзакционно.

### Поток «клиент просит экземпляры»

```mermaid
sequenceDiagram
    participant C as Клиент
    participant EC as EventController
    participant OS as OccurrenceService
    participant RE as RecurrenceExpander
    participant OV as OccurrenceValues
    participant DB as PostgreSQL
    C->>EC: GET /schedules/{id}/occurrences?from&to
    EC->>OS: range(userId, scheduleId, from, to)
    OS->>DB: события расписания (+ access-проверка)
    OS->>RE: развернуть rrule каждого события в окне
    RE-->>OS: даты экземпляров
    OS->>OV: наложить exceptions (NULL = наследовать)
    OS->>DB: event_exceptions по событиям
    OV-->>OS: эффективные значения + статусы
    OS-->>EC: список Occurrence
    EC-->>C: JSON
```

### Тесты — что какой доказывает

| Тест | Доказывает |
|---|---|
| `RruleCodecTest` (11) | build/parse симметричны; parse не принимает мусор; порядок BYDAY |
| `RecurrenceExpanderTest` (10) | каждый из 5 видов раскрывается как ожидается; границы окон; DST |
| `OccurrenceValuesTest` (7) | NULL-наследование; redundant-детект; перенос с сохранением длительности |
| `SeriesSplitIntegrationTest` (6) | разрез переносит exceptions, восстанавливает сетку чётности, крайние случаи |

### 💡 Самопроверка

1. Почему raw-RRULE — источник правды, а не колонки kind+interval?
2. Что произойдёт с выдачей occurrences, если exception перекрывает только title?
3. Как чёт/нечёт переживает «это и все последующие»?
4. Почему `parse` в `RruleCodec` игнорирует незнакомые ключи и где это опасно (см. `ICalRuleResolver`)?
5. Почему ядро без Spring и что это даёт клиенту?
6. Чем `cancelled`-exception отличается от tombstone события?

---

## Заход 3 — Синхронизация (push/pull/tombstones/merge)

### SyncPushService (`service/sync/SyncPushService.java`)

- Вход: `(userId, deviceId, List<JsonNode> ops)`, батч ≤50, каждая op `{opId, entity, opType, uid, baseVersion, changedFields, scheduleUid/eventUid}`.
- Вся пачка — одна транзакция; в начале `pg_advisory_xact_lock(hashtext("parity-sync-user-"+userId))` → порядок change_seq = порядок коммитов в пределах пользователя.
- **Идемпотентность**: fast-path — пачка, содержащая `sync_state.last_op_id`, целиком `skipped` (строгий дренаж по seq: ответ теряется только целиком); второй эшелон — per-op (CREATE с существующим uid = `applied` с канонической строкой; DELETE несуществующего = `skipped`).
- Статусы: `applied`, `applied_conflict` (отставшая baseVersion — применили, серверный порядок коммитов победил), `skipped`, `skipped_by_tombstone` (UPDATE поверх tombstone), `rejected` (нет доступа / membership-op).
- Ошибки структуры op → 400 `SYNC_OP_INVALID`, **весь батч откатывается** (частичного применения не бывает). Ошибка декодирования значения → 500 → клиент повторяет пачку (идемпотентность выше).
- Тимed-события нормализуются (`normalizeEventTz`): tz_id дефолтится зоной расписания — инвариант `ck_events_all_day`.

### SyncPullService (`service/sync/SyncPullService.java`)

- `REPEATABLE READ`; `boundary = GREATEST(max(change_seq))` по всем 6 таблицам (одна точка согласованности).
- Range-scan `change_seq > cursor AND <= boundary` на каждой таблице с фильтром видимости: владелец PERSONAL или активный MEMBER (`findSyncWindow` в каждом репозитории).
- Отдаёт **состояние строк** (не историю операций) с sync-полями; `deletedAt != null` = tombstone (клиент удаляет локально).
- `revokedScheduleIds` — расписания, где в окне появились left/tombstone-membership → клиент чистит локальные копии.
- Курсор устройства продвигается на boundary. Неизвестный/чужой device или курсор «впереди» → 410 `CURSOR_INVALIDATED` → wipe+bootstrap.
- `GET /v1/sync/bootstrap` — полный снапшот (cursor=-1), upsert device-строки; смена аккаунта сбрасывает курсор.

### SyncService (оркестратор)

Push коммитится **своей** транзакцией, pull выполняется **после** — свежий boundary уже включает push-записи. Два бина сознательно: self-invocation обошёл бы прокси и потерял изоляцию.

### Репозитории: findSyncWindow и локи

- `findSyncWindow(userId, cursor, boundary)` — в каждом из 6 репозиториев; JPQL с EXISTS по membership / прямым owner. Устраняет «утечку чужих строк» в pull.
- `findByIdForUpdate` (`PESSIMISTIC_WRITE`) — `ScheduleService.leave/transferOwnership/delete`: сериализует операции над одним расписанием (гонка «два одновременно повышают в OWNER» и т.п.).
- `InviteRepository.findByTokenHashForUpdate/findByCodeForUpdate` — счётчик used_count без гонок.

### Round-trip

```mermaid
sequenceDiagram
    participant C as Клиент
    participant SC as SyncController
    participant SS as SyncService
    participant PS as SyncPushService (txn1)
    participant PL as SyncPullService (txn2, RR)
    participant DB as PostgreSQL
    C->>SC: POST /v1/sync {deviceId, pullCursor, ops[]}
    SC->>SS: sync()
    SS->>PS: push (advisory lock, ops)
    PS->>DB: BEGIN; lock; apply ops (uid, version++, change_seq=nextval); COMMIT
    PS-->>SS: appliedOps[]
    SS->>PL: pull (после коммита push)
    PL->>DB: BEGIN REPEATABLE READ; boundary=max(change_seq)
    PL->>DB: range-scan change_seq (cursor, boundary] × findSyncWindow
    PL-->>SS: changes (состояния строк + revokedScheduleIds)
    SS-->>C: {appliedOps, changes, boundary}
    Note over C: конфликт поля → applied_conflict,<br/>каноническое состояние уже в changes
```

### Правила мержа

| Сущность | Правило | Детали |
|---|---|---|
| Event UPDATE | **per-field merge** | разные поля двух клиентов живут оба; коллизия одного поля → серверный порядок коммитов, статус `applied_conflict` |
| Schedule | LWW | сервер авторитетен; проигравший получает каноническое состояние через pull того же ответа |
| Membership | только серверные команды | клиентские membership-ops → `rejected` |
| Tombstone | сильнее edit | `deletedAt != null` → `skipped_by_tombstone`; delete старым op поверх свежего edit → событие удалено |
| CREATE существующий uid | `applied` | данные клиента отброшены, возвращена каноническая строка |
| DELETE несуществующий | `skipped` | — |

### Тесты

| Тест | Проверяет |
|---|---|
| `SyncMergeTest` (13, юнит) | per-field «оба живут»/«позже побеждает»; LWW; tombstone обе стороны; create-existing; delete-missing; явный null = очистка |
| `SyncPushIT` (7) | CREATE/UPDATE/DELETE по uid; conflict; tombstone; повтор пачки; access-rejection |
| `SyncPullIT` (6) | 410 кейсы; bootstrap; видимость membership; revoked; REST-записи видны в pull |
| `SyncConflictsIT` (4) | e2e-конфликты: merge, коллизия, tombstone-vs-edit, каноническое состояние в дельте |

### 💡 Самопроверка

1. Почему pull отдаёт состояние строк, а не лог операций — и что должен сделать клиент с `uid`?
2. Зачем fast-path по last_op_id, если есть per-op идемпотентность?
3. Что клиент обязан сделать при 410 `CURSOR_INVALIDATED`?
4. Почему push и pull — разные Spring-бины?
5. Какая гонка остаётся (cross-user) и чем защищена одна и та же строка у двух пользователей?
6. Почему membership нельзя пушить и как тогда передаются роли?

---

## Заход 4 — Безопасность и auth

### JwtService (`security/JwtService.java`)

- HS256 **вручную** (`javax.crypto.Mac HmacSHA256`), без библиотеки. Секрет: `app.jwt.secret` (⚠️ в prod не переопределён — см. Заход 0).
- Claims: `sub` (user id — **личность**), `username` (информационный), `type` (access|refresh), `iat`, `exp`; refresh дополнительно `jti` (UUID — иначе два refresh в одну секунду байт-в-байт совпадали и ломали unique token_hash; реальный баг, найденный тестами).
- Access 900 с, refresh 1209600 с. Валидация = пересборка подписи + exp + type.
- Refresh-токены хранятся SHA-256-хэшами в `refresh_tokens`; ротация: старый `revoked_at` + `replaced_by_token_hash` → reuse → 401 (`SecurityEdgeIT.refreshRotation`).

### JwtAuthenticationFilter

`OncePerRequestFilter` до `UsernamePasswordAuthenticationFilter`. Bearer-токен → валиден? → грузит пользователя **по `sub`** (`UserRepository.findById` — не по username: смена имени не должна убивать токены; реальный баг, найденный тестами). Не найден/битый → остаёмся неаутентифицированными → дальше entryPoint отдаёт 401 JSON. Никогда не 500.

### SecurityConfig

- Stateless, CSRF off (токен-авторизация), CORS не настроен (⚠️ для веб-клиента Фазы 7 понадобится).
- `permitAll`: `POST /auth/guest|register|login|refresh|logout`.
- `anyRequest().authenticated()`; entryPoint: 401 `{"code":"UNAUTHORIZED",...}`.
- Пароли BCrypt (`PasswordEncoder`); `DaoAuthenticationProvider` для login.

### Гостевой режим

1. Первый запуск приложения: `POST /auth/guest` → учётка `is_anonymous=true` (username `guest-<hex>`, пароль = random-секрет) + «Моё расписание» + свои JWT.
2. Регистрация `POST /auth/register` **с гостевым JWT** → upgrade той же строки: username/password, `is_anonymous=false`, отзыв всех прежних refresh, новые токены. Данные (расписания, membership) «переносятся» сами — они уже привязаны к user_id.
3. `DELETE /me/wipe` — только гостям (иначе 403 `WIPE_GUESTS_ONLY`): каскад удаляет всё; токен умирает (фильтр не находит пользователя → 401).
4. TTL: `GuestCleanupJob` удаляет гостей без активности 90 дней (`last_active_at` обновляется на login/refresh/bootstrap).
5. Ограничения гостя: не создаёт GROUP (`GUEST_FORBIDDEN`), не входит в группы с выключенным `guest_access_enabled` (`GUEST_ACCESS_DISABLED`).

### Эндпоинт → доступ

| Эндпоинт | Кто |
|---|---|
| `POST /auth/guest`, `/auth/register`, `/auth/login`, `/auth/refresh`, `/auth/logout` | без токена (register опционально принимает гостевой JWT) |
| `GET/PATCH /me`, push-tokens, notifications | любой аутентифицированный |
| `DELETE /me/wipe` | только гость |
| `POST /schedules` | аутентифицированный (гость — только PERSONAL) |
| `GET /schedules/{id}`, occurrences, events read | активный участник / владелец PERSONAL (чужой → 404) |
| `PATCH /schedules/{id}`, события create/patch/delete, инвайты create/list/revoke, removeMember | ADMIN+ (MEMBER → 403 `ADMIN_REQUIRED`) |
| `promote/demote`, ADMIN-инвайт, transfer owner, `DELETE /schedules/{id}` | только OWNER |
| `POST /schedules/{id}/owner` | OWNER |
| `leave` | MEMBER/ADMIN (OWNER → 409) |
| `/v1/sync`, `/v1/sync/bootstrap` | аутентифицированный + device-строка (иначе 410) |
| `ical preview/confirm` | ADMIN+ |

### Поток auth

```mermaid
sequenceDiagram
    participant C as Клиент
    participant AC as AuthController
    participant AS as AuthService
    participant F as JwtAuthenticationFilter
    participant EC as EventController
    participant DB as PostgreSQL
    C->>AC: POST /auth/guest
    AC->>AS: createGuest()
    AS->>DB: INSERT users (anonymous) + schedules (Моё расписание) + refresh_tokens
    AS-->>C: {accessToken, refreshToken}
    C->>AC: POST /auth/register (Bearer guest, {username,password})
    AC->>AS: upgrade той же user-строки, отзыв старых refresh
    AS-->>C: новые токены
    C->>F: GET /schedules (Bearer access)
    F->>F: подпись? exp? type=access? → findById(sub)
    F-->>EC: Authentication (UserPrincipal)
    EC-->>C: 200
```

### 💡 Самопроверка

1. Почему фильтр грузит пользователя по `sub`, а не `username` — и что ломалось раньше?
2. Зачем refresh `jti` и какой баг он закрывает?
3. Как регистрация гостя избегает «осиротевших данных»?
4. Почему чужому пользователю отдаётся 404, а не 403, на чужое расписание?
5. Как умирает access-токен гостя после wipe, если JWT не имеет server-side состояния?
6. Что вернёт фильтр на токен с type=refresh на обычный эндпоинт?

---

## Заход 5 — API и Postman

### Реестр эндпоинтов

| Метод+путь | Контроллер | Request | Response | Auth | Коды ошибок |
|---|---|---|---|---|---|
| POST `/auth/guest` | AuthController | — | `TokenResponse` | — | — |
| POST `/auth/register` | AuthController | `{username≥3, password≥8}` | `TokenResponse` | опц. guest JWT | 409 USERNAME_TAKEN/ALREADY_REGISTERED |
| POST `/auth/login` | AuthController | `{username,password}` | `TokenResponse` | — | 401 INVALID_CREDENTIALS |
| POST `/auth/refresh` | AuthController | `{refreshToken}` | `TokenResponse` | — | 401 |
| POST `/auth/logout` | AuthController | `{refreshToken}` | 204 | — | — |
| GET/PATCH `/me` | UserController | PATCH `{username?,password?}` | `UserResponse{id,username,isAnonymous}` | JWT | 409 GUEST_MUST_REGISTER/USERNAME_TAKEN |
| DELETE `/me/wipe` | UserController | — | 204 | гость | 403 WIPE_GUESTS_ONLY |
| POST `/schedules` | ScheduleController | `{name,kind,color?,timezone,guestAccessEnabled?}` | `ScheduleResponse` | JWT; гость: только PERSONAL | 403 GUEST_FORBIDDEN, 400 INVALID_TIMEZONE |
| GET/PATCH/DELETE `/schedules/{id}` | ScheduleController | PATCH `{name?,color?,timezone?,guestAccessEnabled?,kind?}` | `ScheduleResponse` | member read / admin+ write / delete=OWNER | 404; 403; 409 GROUP_HAS_MEMBERS |
| GET `/me/schedules` | ScheduleController | — | `[ScheduleResponse]` | JWT | — |
| POST `/schedules/{id}/leave` | ScheduleController | — | 204 | member | 409 OWNER_CANNOT_LEAVE |
| POST `/schedules/{id}/owner` | ScheduleController | `{targetMembershipId}` | `MemberResponse` | OWNER | 409 ALREADY_OWNER |
| GET `.../members` | ScheduleController | — | `[MemberResponse]` | member+ | — |
| POST `.../members/{mid}/promote`·`/demote` | ScheduleController | — | `MemberResponse` | OWNER | 409 CANNOT_CHANGE_OWNER |
| DELETE `.../members/{mid}` | ScheduleController | — | 204 | admin (ADMIN — только OWNER) | 409 CANNOT_REMOVE_OWNER / USE_LEAVE_ENDPOINT |
| POST/GET `/schedules/{id}/invites` | InviteController | `{roleGranted?,expiresAt?,maxUses?,password?}` | `InviteResponse` | admin (ADMIN-role — OWNER) | 400 CANNOT_GRANT_OWNER |
| DELETE `.../invites/{id}` | InviteController | — | 204 | admin | 404 |
| GET `/invites/info?token=` | InviteController | — | `InviteInfoResponse` | — (превью) | 404/410 |
| POST `/invites/{token}/accept` | InviteController | `{password?}` | `ScheduleResponse` | JWT (гость — по флагу) | 401/403/409/410 |
| POST `/schedules/join` | InviteController | `{code,password}` | `ScheduleResponse` | JWT | те же |
| POST `/schedules/{id}/events` | EventController | `CreateEventRequest` (см. PHASE1.md) | `EventResponse` | admin+ | 400 ALL_DAY_FIELDS_FORBIDDEN / TIME_FIELDS_REQUIRED / INVALID_RECURRENCE |
| GET `/schedules/{id}/events`, `/events/{id}` | EventController | — | `[EventResponse]` | member+ | 404 |
| PATCH/DELETE `/events/{id}` | EventController | PATCH `{changes:{...}}` | `EventResponse` / 204 | admin+ | 400 |
| GET `/schedules/{id}/occurrences?from&to`, `/today` | EventController | — | occurrences + статус | member+ | — |
| POST `/events/{id}/occurrences/{date}/edit` | EventEditController | `{scope: THIS_OCCURRENCE\|THIS_AND_FUTURE, changes}` | `OccurrenceEditResponse` | admin+ | 400 |
| POST `.../{date}/cancel`, `.../restore` | EventEditController | — | `CancelResponse` | admin+ | 404 |
| POST `/v1/sync` | SyncController | `{deviceId, pullCursor, lastOpId?, ops?}` | `SyncResponse{appliedOps, changes, bootstrap}` | JWT + device | 400 SYNC_OP_INVALID; 410 CURSOR_INVALIDATED |
| GET `/v1/sync/bootstrap?deviceId=` | SyncController | — | `SyncResponse` (full) | JWT | 410 |
| PUT/GET/DELETE `/me/push-tokens` | PushTokenController | `{platform,provider,token}` | `PushTokenResponse/List` | JWT | — |
| GET `/me/notifications` | NotificationController | `?limit=` | `NotificationListResponse` | JWT | — |
| POST `/me/notifications/{id}/read`, `/read-all` | NotificationController | — | 204 | JWT | 404 |
| GET `/schedules/{id}/events.ics` | ICalExportController | — | `text/calendar` | member+ | 404 |
| POST `/schedules/{id}/ical/preview`, `/confirm` | ICalImportController | multipart `file` | `PreviewResponse` / `ConfirmResponse` | admin+ | 400 (битый файл) |

### DTO и ошибки

- DTO — records в `api/*Dtos.java` с jakarta-validation (`@NotBlank`, `@Size`, `@NotNull`); ошибки валидации → 400 `VALIDATION_FAILED`.
- `ApiExceptionHandler` (api/): `ApiException` → его status; `MethodArgumentNotValidException` → 400 `VALIDATION_FAILED`; `HttpMessageNotReadableException` → 400 `INVALID_JSON`; `BadCredentialsException` → 401 `INVALID_CREDENTIALS`; `AccessDeniedException` → 403 `ACCESS_DENIED`; `IllegalArgumentException` → 400 `INVALID_REQUEST`; fallback `Exception` → 500 `INTERNAL_ERROR` (с логированием).

### Postman-коллекция (v2.1, минимум по контроллеру)

```json
{
  "info": {"name": "Parity API", "schema": "https://schema.getpostman.com/json/collection/v2.1.0/collection.json"},
  "variable": [
    {"key": "baseUrl", "value": "http://127.0.0.1:8081"},
    {"key": "accessToken", "value": ""},
    {"key": "deviceId", "value": "11111111-1111-1111-1111-111111111111"},
    {"key": "scheduleId", "value": ""},
    {"key": "eventId", "value": ""},
    {"key": "inviteToken", "value": ""},
    {"key": "joinCode", "value": ""}
  ],
  "item": [
    {"name": "Auth", "item": [
      {"name": "guest bootstrap", "event": [{"listen": "test", "script": {"exec": ["const j = pm.response.json(); pm.collectionVariables.set('accessToken', j.accessToken);"]}}],
       "request": {"method": "POST", "url": "{{baseUrl}}/auth/guest"}},
      {"name": "register (upgrade guest)", "event": [{"listen": "test", "script": {"exec": ["const j = pm.response.json(); pm.collectionVariables.set('accessToken', j.accessToken);"]}}],
       "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"username\":\"owner1\",\"password\":\"password123\"}"},
                   "url": "{{baseUrl}}/auth/register"}},
      {"name": "login", "event": [{"listen": "test", "script": {"exec": ["const j = pm.response.json(); pm.collectionVariables.set('accessToken', j.accessToken);"]}}],
       "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"username\":\"owner1\",\"password\":\"password123\"}"},
                   "url": "{{baseUrl}}/auth/login"}},
      {"name": "refresh", "request": {"method": "POST", "header": [{"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"refreshToken\":\"<вставь>\"}"}, "url": "{{baseUrl}}/auth/refresh"}}
    ]},
    {"name": "Me", "item": [
      {"name": "GET /me", "request": {"method": "GET", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}], "url": "{{baseUrl}}/me"}},
      {"name": "wipe (гость)", "request": {"method": "DELETE", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}], "url": "{{baseUrl}}/me/wipe"}}
    ]},
    {"name": "Schedules", "item": [
      {"name": "create GROUP", "event": [{"listen": "test", "script": {"exec": ["pm.collectionVariables.set('scheduleId', pm.response.json().id);"]}}],
       "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"name\":\"Команда\",\"kind\":\"GROUP\",\"timezone\":\"Europe/Moscow\",\"guestAccessEnabled\":true}"},
                   "url": "{{baseUrl}}/schedules"}},
      {"name": "GET /me/schedules", "request": {"method": "GET", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}], "url": "{{baseUrl}}/me/schedules"}},
      {"name": "invite MEMBER", "event": [{"listen": "test", "script": {"exec": ["const u = pm.response.json().url; pm.collectionVariables.set('inviteToken', u.split('/').pop());"]}}],
       "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{}"},
                   "url": "{{baseUrl}}/schedules/{{scheduleId}}/invites"}},
      {"name": "leave", "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}], "url": "{{baseUrl}}/schedules/{{scheduleId}}/leave"}},
      {"name": "transfer owner", "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"targetMembershipId\": 2}"}, "url": "{{baseUrl}}/schedules/{{scheduleId}}/owner"}}
    ]},
    {"name": "Invites", "item": [
      {"name": "info", "request": {"method": "GET", "url": "{{baseUrl}}/invites/info?token={{inviteToken}}"}},
      {"name": "accept", "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{}"}, "url": "{{baseUrl}}/invites/{{inviteToken}}/accept"}},
      {"name": "join by code", "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"code\":\"{{joinCode}}\",\"password\":\"<пароль>\"}"}, "url": "{{baseUrl}}/schedules/join"}}
    ]},
    {"name": "Events", "item": [
      {"name": "create series biweekly", "event": [{"listen": "test", "script": {"exec": ["pm.collectionVariables.set('eventId', pm.response.json().id);"]}}],
       "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"title\":\"Тренировка\",\"allDay\":false,\"startDate\":\"2026-12-07\",\"startTime\":\"10:00\",\"endDate\":\"2026-12-07\",\"endTime\":\"11:30\",\"recurrenceKind\":\"DAYS_EVERY_N_WEEKS\",\"intervalWeeks\":2,\"weekdays\":[\"MONDAY\"]}"},
                   "url": "{{baseUrl}}/schedules/{{scheduleId}}/events"}},
      {"name": "occurrences", "request": {"method": "GET", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}],
                   "url": "{{baseUrl}}/schedules/{{scheduleId}}/occurrences?from=2026-12-01&to=2027-01-31"}},
      {"name": "patch master", "request": {"method": "PATCH", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"changes\":{\"title\":\"Новое\"}}" }, "url": "{{baseUrl}}/events/{{eventId}}"}},
      {"name": "edit THIS_OCCURRENCE", "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"scope\":\"THIS_OCCURRENCE\",\"changes\":{\"startDate\":\"2026-12-09\",\"startTime\":\"15:00\"}}" },
                   "url": "{{baseUrl}}/events/{{eventId}}/occurrences/2026-12-07/edit"}},
      {"name": "cancel occurrence", "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}],
                   "url": "{{baseUrl}}/events/{{eventId}}/occurrences/2026-12-14/cancel"}}
    ]},
    {"name": "Sync", "item": [
      {"name": "bootstrap", "request": {"method": "GET", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}],
                   "url": "{{baseUrl}}/v1/sync/bootstrap?deviceId={{deviceId}}"}},
      {"name": "sync round-trip", "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"deviceId\":\"{{deviceId}}\",\"pullCursor\":0,\"ops\":[]}" },
                   "url": "{{baseUrl}}/v1/sync"}}
    ]},
    {"name": "Notifications", "item": [
      {"name": "register token", "request": {"method": "PUT", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}, {"key": "Content-Type", "value": "application/json"}],
                   "body": {"mode": "raw", "raw": "{\"platform\":\"ANDROID\",\"provider\":\"FCM\",\"token\":\"fcm-demo-token\"}"}, "url": "{{baseUrl}}/me/push-tokens"}},
      {"name": "feed", "request": {"method": "GET", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}], "url": "{{baseUrl}}/me/notifications"}}
    ]},
    {"name": "iCal", "item": [
      {"name": "export .ics", "request": {"method": "GET", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}], "url": "{{baseUrl}}/schedules/{{scheduleId}}/events.ics"}},
      {"name": "import preview", "request": {"method": "POST", "header": [{"key": "Authorization", "value": "Bearer {{accessToken}}"}],
                   "body": {"mode": "formdata", "formdata": [{"key": "file", "type": "file", "src": "/path/calendar.ics"}]},
                   "url": "{{baseUrl}}/schedules/{{scheduleId}}/ical/preview"}}
    ]}
  ]
}
```

### 💡 Самопроверка

1. Почему чужому пользователю отдаётся 404 на `GET /schedules/{id}`, и какой тест это фиксирует?
2. Чем ответ preview отличается от confirm по побочным эффектам?
3. Как из ответа `guest bootstrap` автоматически подставить токен в переменную коллекции?
4. Какие два эндпоинта требуют не просто auth, а device-строку — и что будет без неё?
5. Почему `DELETE /me/wipe` отдаёт 403 зарегистрированному пользователю?

---

## Заход 6 — Сценарии end-to-end и план изучения

### Сценарий А: гость → аккаунт → группа → участник

`POST /auth/guest` → AuthController.guest → AuthService.createGuest → INSERT users(is_anonymous) + schedules(PERSONAL, owner) → TokenResponse.
→ `POST /auth/register` (Bearer guest) → AuthService.register(principal) → UPDATE users SET username/password_hash/is_anonymous=false + revoke refresh → TokenResponse.
→ `POST /schedules {kind:GROUP}` → ScheduleService.create → INSERT schedules + memberships(OWNER) (гость получил бы 403 GUEST_FORBIDDEN).
→ `POST /schedules/{id}/invites {password}` → InviteService.create → INSERT invites(code, token_hash).
→ второй пользователь `POST /schedules/join {code,password}` → InviteService.acceptByCode → проверка пароля/usable → ScheduleService.createMembershipIfAbsent → INSERT memberships(MEMBER).

### Сценарий Б: серия с чёт/нечёт

`POST /schedules/{id}/events {recurrenceKind:DAYS_EVERY_N_WEEKS, intervalWeeks:2, weekdays:[MONDAY], startDate:2026-12-07}` → EventService.create → RruleCodec.build → rrule `FREQ=WEEKLY;INTERVAL=2;BYDAY=MO` → INSERT events. Проверка: `GET .../occurrences` → OccurrenceService → RecurrenceExpander по zone rules → только 7, 21, 4 янв...

### Сценарий В: правка одного экземпляра

`POST /events/{id}/occurrences/2026-12-21/edit {scope:THIS_OCCURRENCE, changes:{startTime}}` → EventEditService.editOccurrence → INSERT event_exceptions(occurrence_date=2026-12-21, start_time=новое, остальное NULL) + параллельно EventChangeRecorder → event_change(diff). Повторная выдача occurrences: экземпляр со статусом MODIFIED/MOVED. Откат правки к мастер-значениям → `redundant()` → exception удаляется.

### Сценарий Г: «это и все последующие» (разрез)

Тот же edit c `scope:THIS_AND_FUTURE` → splitSeries: UPDATE master.seriesEndDate=2026-12-20 → INSERT tail (новые значения, rrule тот же, seriesEndDate старый) → UPDATE event_exceptions SET event=tail WHERE occurrence_date >= 2026-12-21 (и DELETE ровно на дату) → event_change c edit_batch_id (дайджест схлопнет).

### Сценарий Д: sync round-trip

`GET /v1/sync/bootstrap?deviceId` (снапшот + регистрация device) → локальные правки → `POST /v1/sync {ops}` → advisory lock → применение по uid (change_seq=nextval) → pull в REPEATABLE READ → дельта состояний → курсор = boundary. Конфликт → applied_conflict + каноническая строка в changes. 410 → wipe + bootstrap.

### Сценарий Е: iCal

`GET .../events.ics` → ICalExportService (строки RFC) → подписка в Google/Apple Calendar. Импорт: `POST .../ical/preview` (multipart) → классификация OK/CUSTOM/SKIPPED → `confirm` → события+exceptions созданы атомарно; повтор → skip.

### План изучения (7 вечеров)

| Вечер | Что читать | Проверка понимания |
|---|---|---|
| 1 | Заход 0 + запуск в IDEA | bootRun поднялся, smoke-curl прошёл |
| 2 | Фаза 0: `security/`, `AuthService`, `GuestCleanupJob` + `GuestLifecycleIT` | объясни upgrade-гостя и ротацию refresh |
| 3 | `ScheduleService`, `InviteService` + `ScheduleAccessRolesIT`, `InviteFlowIT` | нарисуй матрицу прав по памяти |
| 4 | Заход 2: `RruleCodec`, `RecurrenceExpander`, `OccurrenceValues`, `OccurrenceService` + их юнит-тесты | объясни чёт/нечёт и NULL-наследование |
| 5 | `EventEditService` (split!) + `SeriesSplitIntegrationTest` | проговори 5 шагов разреза |
| 6 | Заход 3: `service/sync/` + sync-IT | объясни round-trip и три статуса applied |
| 7 | Заход 4/5: контроллеры, handler + `ICalImportMapper` обзорно | собери Postman-коллекцию и пройди сценарий А |

### Чек-лист IDEA

- [ ] SDK 21, Gradle JVM 21
- [ ] Gradle sync без ошибок (ical4j резолвится)
- [ ] Run Configuration: `ParityApplication`, active profile `dev` (по умолчанию)
- [ ] PG на 5433 доступен; базы `parity` и `parity_test` созданы
- [ ] `bootRun`: в логах Flyway v23 + Tomcat 8081
- [ ] `./gradlew check` зелёный
- [ ] Частые проблемы: нет parity_test → тесты падают на Flyway; порт 5433 занят другим PG; IDEA использует JDK ≠ 21

### Чек-лист Postman (порядок + негатив)

Позитив: guest → register → create GROUP → invite → accept вторым → create series → occurrences → edit THIS_OCCURRENCE → sync → notifications.
Негатив: join без пароля (401) · гость создаёт GROUP (403) · MEMBER пишет событие (403) · OWNER leave (409) · чужое расписание (404) · reuse refresh (401) · push ops без opId (400 SYNC_OP_INVALID) · битый .ics (400) · sync с чужим deviceId (410).

### 💡 Финальная самопроверка

1. Могу ли за 15 минут объяснить: что где хранится, как синхронизируется, как работают серии?
2. Могу ли указать класс для каждого эндпоинта из Захода 5?
3. Понимаю ли, почему тесты — это часть контракта (191), а не приложение к коду?
4. Смогу ли добавить новый эндпоинт, не сломав sync-инварианты (uid/change_seq/validate)?
5. Знаю ли 7 осознанных ограничений MVP (STACK.md §8 / «непокрытое» ниже)?

---

## Заход 7 — Диаграмма «на бумагу» + индекс

### Схема на A4

```mermaid
graph TD
    subgraph Клиент
        CL[Android/iOS/Web<br/>Room SSOT + outbox]
    end
    subgraph Приложение["Spring Boot :8081"]
        API[api/ контроллеры]
        SEC[security/ JWT]
        SVC0[AuthService/Schedule/Invite]
        SVC1[Event/EventEdit/Occurrence]
        SYNC[service/sync push+pull]
        NOT[DigestWorker/Notifications]
        ICAL[ical export/import]
        LIST[SyncStampListener]
    end
    DB[(PostgreSQL :5433<br/>V1–V23)]
    PUSH[Push-каскад - заглушка]
    IC4J[ical4j - импорт]

    CL -->|REST /v1/sync, JWT| SEC
    SEC --> API
    API --> SVC0 & SVC1 & SYNC & NOT & ICAL
    SVC0 & SVC1 & SYNC & NOT --> DB
    SVC1 --> LIST --> DB
    SYNC --> LIST
    NOT --> PUSH
    ICAL --> IC4J
    ICAL --> DB
```

### ASCII-вариант

```
 ┌───────────────── Клиенты (Room SSOT, outbox) ─────────────────┐
 └──────────────┬──────────────────────────▲─────────────────────┘
        REST + JWT│                    sync-дельта│
                 ▼                               │
 ┌────────────────────── Spring Boot :8081 ──────────────────────┐
 │ security/ (JWT HS256) → api/ (11 контроллеров)                │
 │   ├─ Фаза 0: AuthService / ScheduleService / InviteService    │
 │   ├─ Фаза 1: EventService / EventEditService                  │
 │   │         RruleCodec → RecurrenceExpander → OccurrenceService│
 │   ├─ Фаза 2: SyncService → SyncPush ─┐  SyncPull (RR) ─┐      │
 │   ├─ Фаза 4: EventChangeRecorder → DigestWorker       │      │
 │   └─ Фаза 5: ICalExport (генерация) / ICalImport(ical4j)      │
 │ domain/ SyncStampListener: uid + change_seq на каждой записи  │
 └───────────────────────────┬───────────────────────────────────┘
                             ▼
                    ( PostgreSQL :5433 )
                    users/schedules/memberships/invites/refresh_tokens
                    events/event_exceptions (+sync-колонки, sync_state)
                    event_change/push_tokens/notifications
```

### Индекс

| Тема | Где |
|---|---|
| Стек/запуск | Заход 0, `build.gradle.kts`, `application*.yml` |
| Сущности/схема | Заход 1, `domain/`, `db/migration/` |
| uid/change_seq | Заход 1 + `domain/Sync*`, `service/sync/SyncSequenceInitializer` |
| RRULE/серии | Заход 2 + `service/RruleCodec`, `RecurrenceExpander`, `OccurrenceValues`, `OccurrenceService`, `PHASE1.md` |
| Разрез серии | Заход 2 + `EventEditService.splitSeries`, `SeriesSplitIntegrationTest` |
| Sync | Заход 3 + `service/sync/*`, `SyncPushIT/SyncPullIT/SyncConflictsIT` |
| JWT/гость/роли | Заход 4 + `security/`, `AuthService`, `GuestLifecycleIT` |
| Эндпоинты/Postman | Заход 5 + `api/*Controller` |
| Уведомления | Заход 5 + `DigestWorker`, `NotificationsIT` |
| iCal | Заход 5/6 + `service/ical/`, `ICalExportService`, `ICalRoundTripIT` |
| Ограничения MVP | «Что осталось непокрытым» + STACK-раздел в PROGRESS.md |

---

## Что осталось непокрытым

- **Построчный разбор** `ICalImportMapper` (635 строк) и `SyncPushService` (644 строки): переданы контракты и ключевые ветки; ветвистые детали парсинга/применения — читать в коде, опираясь на юнит-тесты (16 + 13).
- `OutboxEvent` (legacy): таблица и сущность существуют, никто не пишет — потенциальный кандидат на дроп.
- `HELP.md`, `LICENSE` — не проверялись.
- Прод-конфиг: `app.jwt.secret` не переопределён для prod ⚠️ (чинить до деплоя).
- Push-каскад — интерфейс + лог-заглушка; реальная интеграция FCM/HMS/RuStore ждёт ключей.
- Клиентские фазы (Android KMP, iOS, веб) — вне этого репозитория; серверный контракт для них: PROJECT.md §9, PHASE1.md, Заход 5.
- `memberships.status=PENDING` (заявки в группу) — колонка заложена, флоу не реализован (post-MVP).
