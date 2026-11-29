package com.parity.service.sync;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Фаза 2, push-часть /v1/sync: идемпотентность, tombstone, адресация по uid, доступ. */
class SyncPushIT extends IntegrationTestBase {

    private UUID device(String bearer) {
        UUID deviceId = UUID.randomUUID();
        assertThat(get("/v1/sync/bootstrap?deviceId=" + deviceId, bearer).status()).isEqualTo(200);
        return deviceId;
    }

    private Resp push(String bearer, UUID deviceId, long cursor, List<Map<String, Object>> ops) {
        return post("/v1/sync", bearer, Map.of(
                "deviceId", deviceId.toString(), "pullCursor", cursor, "ops", ops));
    }

    private UUID scheduleUid(long scheduleId) {
        return jdbc.queryForObject("SELECT uid FROM schedules WHERE id = ?", UUID.class, scheduleId);
    }

    private Map<String, Object> op(String opType, UUID uid, Map<String, Object> fields, Long baseVersion) {
        Map<String, Object> op = new java.util.HashMap<>();
        op.put("opId", UUID.randomUUID().toString());
        op.put("entity", "event");
        op.put("opType", opType);
        op.put("uid", uid.toString());
        if (baseVersion != null) {
            op.put("baseVersion", baseVersion);
        }
        if (fields != null) {
            op.put("changedFields", fields);
        }
        return op;
    }

    /** CREATE события: scheduleUid — верхний уровень op (адресация родителя по uid). */
    private Map<String, Object> createEventOp(long scheduleId, UUID eventUid, String title) {
        Map<String, Object> op = op("CREATE", eventUid, Map.of(
                "title", title,
                "start_date", "2026-12-01", "start_time", "10:00",
                "end_date", "2026-12-01", "end_time", "11:30",
                "recurrence_kind", "NONE"), null);
        op.put("scheduleUid", scheduleUid(scheduleId).toString());
        return op;
    }

    @Test
    @DisplayName("P1: CREATE события через push → applied, строка с клиентским uid и change_seq")
    void pushCreateApplies() {
        String user = register("px1");
        long scheduleId = createGroup(user, false);
        UUID eventUid = UUID.randomUUID();

        Resp r = push(user, device(user), 0,
                List.of(createEventOp(scheduleId, eventUid, "Тренировка")));
        assertThat(r.status()).as("push: %s", r.raw()).isEqualTo(200);
        assertThat(r.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("applied");

        Long id = jdbc.queryForObject("SELECT id FROM events WHERE uid = ?", Long.class, eventUid);
        assertThat(id).isNotNull();
        long changeSeq = jdbc.queryForObject("SELECT change_seq FROM events WHERE uid = ?", long.class, eventUid);
        assertThat(changeSeq).isNotNull();
        // pull в том же ответе видит созданную строку
        assertThat(r.body().path("changes").path("events").size()).isEqualTo(1);
        assertThat(r.body().path("changes").path("events").get(0).path("uid").asText()).isEqualTo(eventUid.toString());
    }

    @Test
    @DisplayName("P2: CREATE с существующим uid → applied, каноническая строка сервера")
    void pushCreateExistingUid() {
        String user = register("px2");
        long scheduleId = createGroup(user, false);
        UUID eventUid = UUID.randomUUID();
        push(user, device(user), 0, List.of(createEventOp(scheduleId, eventUid, "Первая")));

        Resp r = push(user, device(user), 0,
                List.of(createEventOp(scheduleId, eventUid, "Дубль")));
        assertThat(r.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("applied");
        String title = jdbc.queryForObject("SELECT title FROM events WHERE uid = ?", String.class, eventUid);
        assertThat(title).isEqualTo("Первая"); // данные клиента-дубля отброшены
    }

    @Test
    @DisplayName("P3: UPDATE с актуальной baseVersion → applied; отставший → applied_conflict, сервер выигрывает")
    void pushUpdateAndConflict() {
        String user = register("px3");
        long scheduleId = createGroup(user, false);
        UUID eventUid = UUID.randomUUID();
        push(user, device(user), 0, List.of(createEventOp(scheduleId, eventUid, "Исходное")));
        Long eventId = jdbc.queryForObject("SELECT id FROM events WHERE uid = ?", Long.class, eventUid);
        Long version = jdbc.queryForObject("SELECT version FROM events WHERE id = ?", Long.class, eventId);

        Resp fresh = push(user, device(user), 0,
                List.of(op("UPDATE", eventUid, Map.of("title", "Актуальный"), version)));
        assertThat(fresh.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("applied");

        Resp stale = push(user, device(user), 0,
                List.of(op("UPDATE", eventUid, Map.of("title", "Отставший"), version)));
        // отставший клиент всё равно применён (applied_conflict): коллизию поля решает
        // серверный порядок коммитов — позже пришедший op побеждает, каноничное состояние
        // клиент заберёт через pull этого же ответа
        assertThat(stale.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("applied_conflict");
        String title = jdbc.queryForObject("SELECT title FROM events WHERE uid = ?", String.class, eventUid);
        assertThat(title).isEqualTo("Отставший");
    }

    @Test
    @DisplayName("P4: DELETE → tombstone (строка живёт); DELETE несуществующего → skipped")
    void pushDeleteTombstone() {
        String user = register("px4");
        long scheduleId = createGroup(user, false);
        UUID eventUid = UUID.randomUUID();
        push(user, device(user), 0, List.of(createEventOp(scheduleId, eventUid, "Будет удалена")));

        Resp del = push(user, device(user), 0, List.of(op("DELETE", eventUid, null, null)));
        assertThat(del.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("applied");
        Integer rows = jdbc.queryForObject("SELECT count(*) FROM events WHERE uid = ?", Integer.class, eventUid);
        assertThat(rows).isEqualTo(1); // tombstone: строка сохранена
        java.time.Instant deletedAt = jdbc.queryForObject(
                "SELECT deleted_at FROM events WHERE uid = ?", java.time.Instant.class, eventUid);
        assertThat(deletedAt).isNotNull();

        Resp missing = push(user, device(user), 0, List.of(op("DELETE", UUID.randomUUID(), null, null)));
        assertThat(missing.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("skipped");
    }

    @Test
    @DisplayName("P5: UPDATE поверх tombstone → skipped_by_tombstone")
    void updateOverTombstone() {
        String user = register("px5");
        long scheduleId = createGroup(user, false);
        UUID eventUid = UUID.randomUUID();
        push(user, device(user), 0, List.of(createEventOp(scheduleId, eventUid, "X")));
        push(user, device(user), 0, List.of(op("DELETE", eventUid, null, null)));

        Resp r = push(user, device(user), 0,
                List.of(op("UPDATE", eventUid, Map.of("title", "Зомби"), 0L)));
        assertThat(r.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("skipped_by_tombstone");
    }

    @Test
    @DisplayName("P6: повтор пачки с тем же последним opId → вся пачка skipped")
    void batchReplayIsSkipped() {
        String user = register("px6");
        long scheduleId = createGroup(user, false);
        UUID deviceId = UUID.randomUUID();
        assertThat(get("/v1/sync/bootstrap?deviceId=" + deviceId, user).status()).isEqualTo(200);
        UUID eventUid = UUID.randomUUID();

        Map<String, Object> op = createEventOp(scheduleId, eventUid, "Однократная");
        Resp first = push(user, deviceId, 0, new ArrayList<>(List.of(op)));
        assertThat(first.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("applied");

        Resp replay = push(user, deviceId, first.body().path("changes").path("boundary").asLong(),
                new ArrayList<>(List.of(op)));
        assertThat(replay.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("skipped");
        Integer rows = jdbc.queryForObject("SELECT count(*) FROM events WHERE uid = ?", Integer.class, eventUid);
        assertThat(rows).isEqualTo(1);
    }

    @Test
    @DisplayName("P7: чужое расписание → rejected; гость создаёт GROUP → rejected")
    void accessRulesInPush() {
        String owner = register("px7owner");
        long scheduleId = createGroup(owner, false);

        String outsider = register("px7out");
        Resp foreign = push(outsider, device(outsider), 0,
                List.of(createEventOp(scheduleId, UUID.randomUUID(), "Взлом")));
        assertThat(foreign.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("rejected");

        String guest = guest();
        Resp guestGroup = push(guest, device(guest), 0, List.of(Map.of(
                "opId", UUID.randomUUID().toString(),
                "entity", "schedule", "opType", "CREATE",
                "uid", UUID.randomUUID().toString(),
                "changedFields", Map.of("name", "Гость-группа", "kind", "GROUP",
                        "timezone", "Europe/Moscow", "guest_access_enabled", false))));
        assertThat(guestGroup.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("rejected");
    }
}
