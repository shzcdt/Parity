-- V21: sync-колонки на всех синхронизируемых таблицах (PROJECT.md §8/§9 — фаза 2).
--
-- uid: клиентский UUIDv7 — sync-идентичность поверх BIGINT PK (PK не мигрируем).
--      NULL = строка ещё не участвовала в sync (обычные серверные INSERT-ы вне sync-пути
--      остаются валидными до присвоения). Уникальность — частичным индексом
--      (WHERE uid IS NOT NULL): NULL-строки в индекс не попадают, tombstone-строки
--      сохраняют uid и остаются под уникальностью.
-- version: Hibernate @Version (optimistic lock), она же sync-версия.
--      У schedules уже есть (V2) — не дублируем.
-- change_seq: штамп глобальной sequence sync_change_seq; приложение берёт nextval
--      в той же транзакции, что и запись (триггеров нет). NULL = строка ещё не
--      участвовала в sync: обычные INSERT-ы валидны до присвоения, а в pull
--      range-scan (change_seq > cursor AND change_seq <= boundary) NULL не попадает.
--      Индекс частичный (WHERE change_seq IS NOT NULL) — NULL-строки в range-scan
--      не участвуют, индекс короче полного.
-- deleted_at: tombstone — строка сохраняется (удаление = проставление отметки).
-- updated_by: последний актор изменения; ON DELETE SET NULL — строка переживает
--      удаление своего автора (в отличие от владельческих FK, CASCADE тут сломал бы tombstone).

CREATE SEQUENCE sync_change_seq;

-- === users === (version добавляем: V1 её не имел)
ALTER TABLE users ADD COLUMN uid        UUID;
ALTER TABLE users ADD COLUMN version    BIGINT NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN change_seq BIGINT;
ALTER TABLE users ADD COLUMN deleted_at TIMESTAMPTZ;
ALTER TABLE users ADD COLUMN updated_by BIGINT;
-- самом-ссылка: «кто последним изменил строку пользователя»
ALTER TABLE users ADD CONSTRAINT fk_users_updated_by FOREIGN KEY (updated_by) REFERENCES users (id) ON DELETE SET NULL;
CREATE UNIQUE INDEX uq_users_uid ON users (uid) WHERE uid IS NOT NULL;
CREATE INDEX idx_users_change_seq ON users (change_seq) WHERE change_seq IS NOT NULL;

-- === schedules === (version уже есть в V2)
ALTER TABLE schedules ADD COLUMN uid        UUID;
ALTER TABLE schedules ADD COLUMN change_seq BIGINT;
ALTER TABLE schedules ADD COLUMN deleted_at TIMESTAMPTZ;
ALTER TABLE schedules ADD COLUMN updated_by BIGINT;
ALTER TABLE schedules ADD CONSTRAINT fk_schedules_updated_by FOREIGN KEY (updated_by) REFERENCES users (id) ON DELETE SET NULL;
CREATE UNIQUE INDEX uq_schedules_uid ON schedules (uid) WHERE uid IS NOT NULL;
CREATE INDEX idx_schedules_change_seq ON schedules (change_seq) WHERE change_seq IS NOT NULL;

-- === memberships ===
ALTER TABLE memberships ADD COLUMN uid        UUID;
ALTER TABLE memberships ADD COLUMN version    BIGINT NOT NULL DEFAULT 0;
ALTER TABLE memberships ADD COLUMN change_seq BIGINT;
ALTER TABLE memberships ADD COLUMN deleted_at TIMESTAMPTZ;
ALTER TABLE memberships ADD COLUMN updated_by BIGINT;
ALTER TABLE memberships ADD CONSTRAINT fk_memberships_updated_by FOREIGN KEY (updated_by) REFERENCES users (id) ON DELETE SET NULL;
CREATE UNIQUE INDEX uq_memberships_uid ON memberships (uid) WHERE uid IS NOT NULL;
CREATE INDEX idx_memberships_change_seq ON memberships (change_seq) WHERE change_seq IS NOT NULL;

-- === events === (version добавляем: V20 её не имел)
ALTER TABLE events ADD COLUMN uid        UUID;
ALTER TABLE events ADD COLUMN version    BIGINT NOT NULL DEFAULT 0;
ALTER TABLE events ADD COLUMN change_seq BIGINT;
ALTER TABLE events ADD COLUMN deleted_at TIMESTAMPTZ;
ALTER TABLE events ADD COLUMN updated_by BIGINT;
ALTER TABLE events ADD CONSTRAINT fk_events_updated_by FOREIGN KEY (updated_by) REFERENCES users (id) ON DELETE SET NULL;
CREATE UNIQUE INDEX uq_events_uid ON events (uid) WHERE uid IS NOT NULL;
CREATE INDEX idx_events_change_seq ON events (change_seq) WHERE change_seq IS NOT NULL;

-- === event_exceptions ===
ALTER TABLE event_exceptions ADD COLUMN uid        UUID;
ALTER TABLE event_exceptions ADD COLUMN version    BIGINT NOT NULL DEFAULT 0;
ALTER TABLE event_exceptions ADD COLUMN change_seq BIGINT;
ALTER TABLE event_exceptions ADD COLUMN deleted_at TIMESTAMPTZ;
ALTER TABLE event_exceptions ADD COLUMN updated_by BIGINT;
ALTER TABLE event_exceptions ADD CONSTRAINT fk_event_exceptions_updated_by FOREIGN KEY (updated_by) REFERENCES users (id) ON DELETE SET NULL;
CREATE UNIQUE INDEX uq_event_exceptions_uid ON event_exceptions (uid) WHERE uid IS NOT NULL;
CREATE INDEX idx_event_exceptions_change_seq ON event_exceptions (change_seq) WHERE change_seq IS NOT NULL;

-- === invites ===
ALTER TABLE invites ADD COLUMN uid        UUID;
ALTER TABLE invites ADD COLUMN version    BIGINT NOT NULL DEFAULT 0;
ALTER TABLE invites ADD COLUMN change_seq BIGINT;
ALTER TABLE invites ADD COLUMN deleted_at TIMESTAMPTZ;
ALTER TABLE invites ADD COLUMN updated_by BIGINT;
ALTER TABLE invites ADD CONSTRAINT fk_invites_updated_by FOREIGN KEY (updated_by) REFERENCES users (id) ON DELETE SET NULL;
CREATE UNIQUE INDEX uq_invites_uid ON invites (uid) WHERE uid IS NOT NULL;
CREATE INDEX idx_invites_change_seq ON invites (change_seq) WHERE change_seq IS NOT NULL;

-- === sync_state === курсор pull per device (PROJECT.md §9).
-- Не синхронизируется сама: device-local состояние.
CREATE TABLE sync_state (
    device_id   UUID        PRIMARY KEY,
    user_id     BIGINT      NOT NULL,
    last_op_id  UUID,
    pull_cursor BIGINT      NOT NULL DEFAULT 0,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT fk_sync_state_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
);

-- девайсы пользователя: смена аккаунта / инвалидация курсора (410 → wipe + bootstrap)
CREATE INDEX idx_sync_state_user ON sync_state (user_id);
