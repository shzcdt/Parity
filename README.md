# Parity

**Универсальный календарь с групповыми расписаниями и оффлайн-first синхронизацией.**

Личные и групповые расписания: события на весь день и с временем, 5 видов повторений (включая «дни раз в N недель» — чёт/нечёт), поштучная правка и «это и все последующие», вступление по ссылке/QR/коду+паролю, роли с единственным создателем, гостевой режим без регистрации, дайджест-уведомления об изменениях, импорт/экспорт iCal.

![Java](https://img.shields.io/badge/Java-21-blue)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1.1-brightgreen)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17-blue)
![Tests](https://img.shields.io/badge/tests-191%20passing-success)
![Coverage](https://img.shields.io/badge/coverage-service%20%E2%89%A585%25-orange)

---

## Статус

Серверная часть **завершена** (auth + гость, события на RRULE, синхронизация, уведомления, iCal).
Дальше — клиенты: Android (KMP), iOS, веб. Дорожная карта: [../PROGRESS.md](../PROGRESS.md).

## Архитектура

```
Android (KMP) / iOS / Web  ────  REST /v1/sync  ────►  Spring Boot backend
   Room = SSOT, outbox                                         │
   push wake-hint ◄────────  PostgreSQL (source of truth) ─────┘
```

Ключевые принципы:
- **Клиент — источник правды на устройстве**, сервер — source of truth для групп. Синхронизация за один round-trip (`POST /v1/sync`): push + pull, идемпотентные операции, tombstones, per-field merge конфликтов.
- **Повторения — raw RRULE (RFC 5545)** как источник правды; нераспознаваемые правила импортируются как `CUSTOM` и считаются точно.
- **Время — wall-clock + IANA-зона** (UTC-instant запрещён: DST сдвигает «пн 9:00»); all-day — `LocalDate`, DTEND эксклюзивен.
- **Персональное не задевает общее**: скрытие/перекраска — в client-слое, общие события — только роли ADMIN+.

Полная карта стека и решений: [STACK.md](STACK.md).

## Быстрый старт

Требуется Java 21 и PostgreSQL 17 (порт 5433).

```bash
# 1. База (docker или локальный PG): база parity / пользователь parity / пароль parity
docker compose up -d

# 2. Сервер
./gradlew bootRun          # http://127.0.0.1:8081, профиль dev

# 3. Тесты (191) + гейт покрытия
./gradlew check
```

Миграции накатываются автоматически (Flyway V1–V23).

## Пример: гость → группа → инвайт → событие

```bash
# гость (первый запуск приложения)
curl -s -X POST localhost:8081/auth/guest | jq -r .accessToken   # JWT

# регистрация = upgrade той же учётки, данные остаются
curl -s -X POST localhost:8081/auth/register -H "Authorization: Bearer $JWT" \
  -H "Content-Type: application/json" \
  -d '{"username":"vasya","password":"password123"}' | jq -r .accessToken

# групповое расписание (создатель становится OWNER)
curl -s -X POST localhost:8081/schedules -H "Authorization: Bearer $JWT" \
  -H "Content-Type: application/json" \
  -d '{"name":"Команда","kind":"GROUP","timezone":"Europe/Moscow","guestAccessEnabled":true}'

# ссылка-инвайт → друг вступает; событие «каждый понедельник 10:00»
curl -X POST localhost:8081/schedules/1/events -H "Authorization: Bearer $JWT" \
  -H "Content-Type: application/json" \
  -d '{"title":"Планёрка","allDay":false,"startDate":"2026-12-07","startTime":"10:00",
       "endDate":"2026-12-07","endTime":"10:30","recurrenceKind":"DAYS_EVERY_N_WEEKS",
       "intervalWeeks":2,"weekdays":["MONDAY"],"seriesEndDate":"2027-06-30"}'
```

Экспорт в любой календарь: `GET /schedules/1/events.ics`.

## Документация

| Документ | Содержание |
|---|---|
| [STACK.md](STACK.md) | **полный стек**: зависимости, слои, фазы, модель данных, реестр эндпоинтов, ограничения |
| [API.md](API.md) | полный реестр эндпоинтов с телами запросов и кодами ошибок |
| [PHASE1.md](PHASE1.md) | контракт домена событий: инварианты, кейсы тестирования |
| [PROJECT.md / PROGRESS.md](../) | продуктовая спека и статус фаз (репозиторий на уровень выше) |

## Тестирование

```bash
./gradlew check     # 191 тест против реального PostgreSQL + гейт JaCoCo
```

Юнит (движок RRULE, конфликтные правила sync, парсер iCal) + интеграционные (`*IT`) на живой БД `parity_test`: гостевой цикл, роли, инвайты, синхронизация (push/pull/конфликты), дайджест-уведомления, round-trip iCal.

## Лицензия

[MIT](LICENSE)
