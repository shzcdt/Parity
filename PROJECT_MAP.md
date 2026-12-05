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

*(Заходы 1–7 будут дописаны по запросу: «Дай Заход N».)*
