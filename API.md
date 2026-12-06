# Parity API — реестр эндпоинтов

> Актуально для `main` (декабрь 2026). Базовый URL dev: `http://127.0.0.1:8081`.
> Формат всех ошибок: `{"code": "...", "message": "..."}`.
> Авторизация: `Authorization: Bearer <accessToken>` — на всех эндпоинтах, кроме отмеченных 🔓.

## Аутентификация и профиль

| Метод | Путь | Тело / параметры | Ответ | Коды ошибок |
|---|---|---|---|---|
| 🔓 POST | `/auth/guest` | — | `TokenResponse` (201) | — |
| 🔓 POST | `/auth/register` | `{username, password}` **без JWT** → новая учётка; **с гостевым JWT** → upgrade той же (всегда `TokenResponse`) | `TokenResponse` | 409 `USERNAME_TAKEN`, 409 `ALREADY_REGISTERED` |
| 🔓 POST | `/auth/login` | `{username, password}` | `TokenResponse` | 401 `INVALID_CREDENTIALS` |
| 🔓 POST | `/auth/refresh` | `{refreshToken}` | новый `TokenResponse` (ротация) | 401 |
| 🔓 POST | `/auth/logout` | `{refreshToken}` | 204 | — |
| GET | `/me` | — | `{id, username, isAnonymous}` | — |
| PATCH | `/me` | `{username?, password?}` (гостю запрещено — 409 `GUEST_MUST_REGISTER`) | `UserResponse` | 409 |
| DELETE | `/me/wipe` | — | 204 (только гость: 403 `WIPE_GUESTS_ONLY`) | 403 |

`TokenResponse = {accessToken (15 мин), refreshToken (14 дней, ротация), expiresIn}`.

## Расписания и роли

| Метод | Путь | Тело | Ответ | Примечание |
|---|---|---|---|---|
| POST | `/schedules` | `{name, kind: PERSONAL\|GROUP, color?, timezone, guestAccessEnabled?}` | `ScheduleResponse` (201) | гость + GROUP → 403 `GUEST_FORBIDDEN` |
| GET | `/schedules/{id}` | — | `ScheduleResponse` (`currentUserRole`) | не-участник → 404 `SCHEDULE_NOT_FOUND` |
| PATCH | `/schedules/{id}` | `{name?, color?, timezone?, guestAccessEnabled?, kind?}` (kind = конверсия личное↔групповое) | `ScheduleResponse` | админ+; назад в личное — 409 `GROUP_HAS_MEMBERS` |
| DELETE | `/schedules/{id}` | — | 204 | только OWNER |
| GET | `/me/schedules` | — | `[ScheduleResponse]` (личные + членства) | — |
| POST | `/schedules/{id}/leave` | — | 204 | OWNER → 409 `OWNER_CANNOT_LEAVE` |
| POST | `/schedules/{id}/owner` | `{targetMembershipId}` | `MemberResponse` | только OWNER; прежний → ADMIN |
| GET | `/schedules/{id}/members` | — | `[MemberResponse]` | — |
| POST | `/schedules/{id}/members/{mid}/promote` | — | `MemberResponse` | только OWNER; над OWNER → 409 `CANNOT_CHANGE_OWNER` |
| POST | `/schedules/{id}/members/{mid}/demote` | — | `MemberResponse` | только OWNER |
| DELETE | `/schedules/{id}/members/{mid}` | — | 204 | MEMBER: админ+; ADMIN: OWNER; OWNER: никому; себя → 409 `USE_LEAVE_ENDPOINT` |

## Инвайты и вход

| Метод | Путь | Тело | Ответ | Примечание |
|---|---|---|---|---|
| POST | `/schedules/{id}/invites` | `{roleGranted?: ADMIN\|MEMBER, expiresAt?, maxUses?, password?}` | `InviteResponse` (201: url + code если с паролем) | пароль → режим «код+пароль»; OWNER через инвайт запрещён |
| GET | `/schedules/{id}/invites` | — | `[InviteResponse]` | админ+; url/code не отдаются |
| DELETE | `/schedules/{id}/invites/{inviteId}` | — | 204 | ревокация |
| 🔓 GET | `/invites/info?token=` | — | `{scheduleId, scheduleName, kind, color, roleGranted, requiresPassword}` | 410 `INVITE_REVOKED/EXPIRED/EXHAUSTED` |
| POST | `/invites/{token}/accept` | `{password?}` | `ScheduleResponse` | гость + `guestAccessEnabled=false` → 403 `GUEST_ACCESS_DISABLED`; уже член → 409 `ALREADY_MEMBER` |
| POST | `/schedules/join` | `{code, password?}` | `ScheduleResponse` | тот же инвайт, код = lookup-ключ |

## События (детали и инварианты — PHASE1.md)

| Метод | Путь | Тело | Ответ |
|---|---|---|---|
| POST | `/schedules/{id}/events` | `{title, description?, location?, color?, allDay, startDate, startTime?, endDate, endTime?, tzId?, recurrenceKind, intervalDays?, intervalWeeks?, weekdays?, seriesEndDate?}` | `EventResponse` (201) |
| GET | `/schedules/{id}/events` | — | `[EventResponse]` |
| GET | `/events/{id}` | — | `EventResponse` |
| PATCH | `/events/{id}` | `{changes: {...те же поля...}}` | `EventResponse` |
| DELETE | `/events/{id}` | — | 204 |
| GET | `/schedules/{id}/occurrences?from=YYYY-MM-DD&to=YYYY-MM-DD` | — | развёрнутая сетка экземпляров |
| GET | `/schedules/{id}/today` | — | сетка на сегодня |

Поштучные операции (`EventEditController`, date = YYYY-MM-DD):

| Метод | Путь | Тело |
|---|---|---|
| POST | `/events/{id}/occurrences/{date}/edit` | `{scope: THIS_OCCURRENCE \| THIS_AND_FUTURE, changes: {...поля...}}` |
| POST | `/events/{id}/occurrences/{date}/cancel` | — |
| POST | `/events/{id}/occurrences/{date}/restore` | — |

Инварианты: DTEND/endDate **эксклюзивен**; all-day = дата без времени и tz; `recurrence_id` исключения всегда указывает на оригинальное начало; чёт/нечёт = `DAYS_EVERY_N_WEEKS` + `intervalWeeks=2` (якорь — startDate серии); `CUSTOM` через REST не создаётся (только импорт).

## Синхронизация

| Метод | Путь | Тело | Ответ |
|---|---|---|---|
| POST | `/v1/sync` | `{deviceId (uuid), pullCursor, lastOpId?, ops?: [op ≤50]}` | `SyncResponse{bootstrap, appliedOps[], changes}` |
| GET | `/v1/sync/bootstrap?deviceId=` | — | полный снапшот; регистрирует device |

- **op**: `{opId, entity: schedule\|event\|event_exception, opType: CREATE\|UPDATE\|DELETE, uid, baseVersion? (UPDATE), scheduleUid?/eventUid? (CREATE), changedFields?}` (snake_case поля)
- **appliedOps статусы**: `applied`, `applied_conflict` (отставший клиент — применено, сервер победил в коллизии), `skipped`, `skipped_by_tombstone`, `rejected`
- **changes** = состояние строк в окне `(pullCursor, boundary]` по всем таблицам + `revokedScheduleIds` + `boundary`. Поле `deletedAt != null` = tombstone (удалить локально). `null`-поля исключений = наследовать от мастера
- повтор пачки с тем же последним `opId` → вся пачка `skipped`; неизвестный/чужой device или курсор впереди сервера → **410 `CURSOR_INVALIDATED`** → wipe + bootstrap
- клиентские id: UUIDv7 в поле `uid` (PK сервера — BIGINT, не использовать в API-адресации sync)
- конфликтные правила: события — per-field merge (коллизия → серверный порядок коммитов); расписания — LWW; tombstone сильнее edit; membership — только серверные команды (push membership → `rejected`)

## Уведомления

| Метод | Путь | Тело | Ответ |
|---|---|---|---|
| PUT | `/me/push-tokens` | `{platform: ANDROID\|IOS, provider: FCM\|HMS\|RUSTORE\|APNS, token}` | 201 (тот же token = upsert) |
| GET | `/me/push-tokens` | — | список (токен маскируется) |
| DELETE | `/me/push-tokens?token=` | — | 204 |
| GET | `/me/notifications?limit=50` | — | `{notifications[], unreadCount}` — лента дайджестов |
| POST | `/me/notifications/{id}/read` | — | 204 |
| POST | `/me/notifications/read-all` | — | 204 |

Пуш = wake-hint `{schedule_id, change_seq}` (≤4 КБ, данных нет): получив — синкайся, уведомление рендери из локального диффа. Напоминания «за N минут» — целиком на клиенте, сервер в них не участвует.

## iCal

| Метод | Путь | Ответ |
|---|---|---|
| GET | `/schedules/{id}/events.ics` | `text/calendar` (VCALENDAR; X-WR-CALNAME/X-WR-TIMEZONE/COLOR; исключения = RECURRENCE-ID + STATUS:CANCELLED) |
| POST | `/schedules/{id}/ical/preview` (multipart `file`) | `{okCount, customCount, skippedCount, reports[{uid, summary, status, reason}], warnings}` |
| POST | `/schedules/{id}/ical/confirm` (multipart `file`) | 201 `{createdCount, skippedCount, exceptionCount, reports, warnings}` |

Импорт: admin-only; preview/confirm принимают один и тот же файл (stateless); confirm атомарен; повторный импорт = skip; `CUSTOM`-правила сохраняют raw-RRULE и считаются точно, структурное редактирование запрещено.

## Общие коды

`400 VALIDATION_FAILED / SYNC_OP_INVALID / INVALID_REQUEST` · `401 UNAUTHORIZED / INVALID_CREDENTIALS / INVALID_INVITE_PASSWORD` · `403 ADMIN_REQUIRED / OWNER_REQUIRED / GUEST_FORBIDDEN / GUEST_ACCESS_DISABLED / WIPE_GUESTS_ONLY` · `404 *_NOT_FOUND` (не-участник видит 404 — существование не раскрывается) · `409` (конфликты состояний) · `410 INVITE_* / CURSOR_INVALIDATED` · `500 INTERNAL_ERROR`
