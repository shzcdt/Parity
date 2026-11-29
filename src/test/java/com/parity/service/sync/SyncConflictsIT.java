package com.parity.service.sync;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Фаза 2, конфликтные правила end-to-end: per-field merge, tombstone сильнее edit, LWW. */
class SyncConflictsIT extends IntegrationTestBase {

    private UUID device(String bearer) {
        UUID deviceId = UUID.randomUUID();
        assertThat(get("/v1/sync/bootstrap?deviceId=" + deviceId, bearer).status()).isEqualTo(200);
        return deviceId;
    }

    private Resp pull(String bearer, UUID deviceId, long cursor) {
        return push(bearer, deviceId, cursor, List.of());
    }

    private Resp push(String bearer, UUID deviceId, long cursor, List<Map<String, Object>> ops) {
        return post("/v1/sync", bearer, Map.of(
                "deviceId", deviceId.toString(), "pullCursor", cursor, "ops", ops));
    }

    private UUID scheduleUidOf(long scheduleId) {
        return jdbc.queryForObject("SELECT uid FROM schedules WHERE id = ?", UUID.class, scheduleId);
    }

    private Map<String, Object> createEventOp(long scheduleId, UUID eventUid, String title) {
        Map<String, Object> op = new java.util.HashMap<>();
        op.put("opId", UUID.randomUUID().toString());
        op.put("entity", "event");
        op.put("opType", "CREATE");
        op.put("uid", eventUid.toString());
        op.put("scheduleUid", scheduleUidOf(scheduleId).toString());
        op.put("changedFields", Map.of(
                "title", title,
                "start_date", "2026-12-01", "start_time", "10:00",
                "end_date", "2026-12-01", "end_time", "11:30",
                "recurrence_kind", "NONE"));
        return op;
    }

    private Map<String, Object> updateOp(UUID eventUid, Long baseVersion, Map<String, Object> fields) {
        Map<String, Object> op = new java.util.HashMap<>();
        op.put("opId", UUID.randomUUID().toString());
        op.put("entity", "event");
        op.put("opType", "UPDATE");
        op.put("uid", eventUid.toString());
        op.put("baseVersion", baseVersion);
        op.put("changedFields", fields);
        return op;
    }

    @Test
    @DisplayName("C1: два клиента меняют разные поля → оба применяются (per-field merge)")
    void perFieldMergeBothSurvive() {
        String owner = register("cx1");
        long scheduleId = get("/me/schedules", owner).body().get(0).path("id").asLong();
        UUID eventUid = UUID.randomUUID();
        UUID device1 = UUID.randomUUID();
        push(owner, device1, 0, List.of(createEventOp(scheduleId, eventUid, "Исходное")));

        Long eventId = jdbc.queryForObject("SELECT id FROM events WHERE uid = ?", Long.class, eventUid);
        Long v1 = jdbc.queryForObject("SELECT version FROM events WHERE id = ?", Long.class, eventId);

        // клиент 1 меняет title, клиент 2 (оффлайн-копия с той же версией) меняет location
        assertThat(push(owner, device(owner), 0,
                List.of(updateOp(eventUid, v1, Map.of("title", "От клиента 1")))).status()).isEqualTo(200);
        assertThat(push(owner, device(owner), 0,
                List.of(updateOp(eventUid, v1, Map.of("location", "Ауд. 1")))).status()).isEqualTo(200);

        String title = jdbc.queryForObject("SELECT title FROM events WHERE uid = ?", String.class, eventUid);
        String location = jdbc.queryForObject("SELECT location FROM events WHERE uid = ?", String.class, eventUid);
        assertThat(title).isEqualTo("От клиента 1");
        assertThat(location).isEqualTo("Ауд. 1");
    }

    @Test
    @DisplayName("C2: коллизия одного поля → серверный порядок коммитов (позже побеждает)")
    void sameFieldCollisionServerOrderWins() {
        String owner = register("cx2");
        long scheduleId = get("/me/schedules", owner).body().get(0).path("id").asLong();
        UUID eventUid = UUID.randomUUID();
        push(owner, device(owner), 0, List.of(createEventOp(scheduleId, eventUid, "Исходное")));
        Long eventId = jdbc.queryForObject("SELECT id FROM events WHERE uid = ?", Long.class, eventUid);
        Long v = jdbc.queryForObject("SELECT version FROM events WHERE id = ?", Long.class, eventId);

        assertThat(push(owner, device(owner), 0,
                List.of(updateOp(eventUid, v, Map.of("title", "Первый")))).status()).isEqualTo(200);
        Resp second = push(owner, device(owner), 0,
                List.of(updateOp(eventUid, v, Map.of("title", "Второй"))));
        assertThat(second.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("applied_conflict");

        String title = jdbc.queryForObject("SELECT title FROM events WHERE uid = ?", String.class, eventUid);
        assertThat(title).isEqualTo("Второй"); // серверный порядок: позже = прав
    }

    @Test
    @DisplayName("C3: tombstone сильнее edit — edit оффлайн-копии не воскрешает удалённое")
    void tombstoneBeatsEdit() {
        String owner = register("cx3");
        long scheduleId = get("/me/schedules", owner).body().get(0).path("id").asLong();
        UUID eventUid = UUID.randomUUID();
        push(owner, device(owner), 0, List.of(createEventOp(scheduleId, eventUid, "Общее")));
        Long eventId = jdbc.queryForObject("SELECT id FROM events WHERE uid = ?", Long.class, eventUid);
        Long v = jdbc.queryForObject("SELECT version FROM events WHERE id = ?", Long.class, eventId);

        // клиент A правит, клиент B удаляет (по своей оффлайн-копии), затем A повторяет edit
        assertThat(push(owner, device(owner), 0,
                List.of(updateOp(eventUid, v, Map.of("title", "Правка A")))).status()).isEqualTo(200);
        assertThat(push(owner, device(owner), 0,
                List.of(Map.of("opId", UUID.randomUUID().toString(), "entity", "event",
                        "opType", "DELETE", "uid", eventUid.toString()))).status()).isEqualTo(200);
        Resp resurrect = push(owner, device(owner), 0,
                List.of(updateOp(eventUid, v, Map.of("title", "Воскрешение"))));
        assertThat(resurrect.body().path("appliedOps").get(0).path("status").asText()).isEqualTo("skipped_by_tombstone");

        Integer alive = jdbc.queryForObject(
                "SELECT count(*) FROM events WHERE uid = ? AND deleted_at IS NULL", Integer.class, eventUid);
        assertThat(alive).isZero();
    }

    @Test
    @DisplayName("C4: pull после конфликтов отдаёт каноническое состояние с версией")
    void pullDeliversCanonicalState() {
        String owner = register("cx4");
        long scheduleId = get("/me/schedules", owner).body().get(0).path("id").asLong();
        UUID eventUid = UUID.randomUUID();
        UUID device = device(owner);
        push(owner, device, 0, List.of(createEventOp(scheduleId, eventUid, "Исходное")));
        Long eventId = jdbc.queryForObject("SELECT id FROM events WHERE uid = ?", Long.class, eventUid);
        Long v = jdbc.queryForObject("SELECT version FROM events WHERE id = ?", Long.class, eventId);
        assertThat(push(owner, device(owner), 0, List.of(updateOp(eventUid, v, Map.of("title", "Финальное")))).status()).isEqualTo(200);

        Resp delta = pull(owner, device, 0);
        JsonNode events = delta.body().path("changes").path("events");
        assertThat(events.size()).isGreaterThanOrEqualTo(1);
        // pull отдаёт СОСТОЯНИЕ строк (не историю): CREATE+UPDATE одной строки —
        // одна строка дельты с актуальным контентом и последним change_seq
        JsonNode row = null;
        long bestSeq = -1;
        for (int i = 0; i < events.size(); i++) {
            JsonNode candidate = events.get(i);
            if (eventUid.toString().equals(candidate.path("uid").asText())
                    && candidate.path("changeSeq").asLong() > bestSeq) {
                bestSeq = candidate.path("changeSeq").asLong();
                row = candidate;
            }
        }
        assertThat(row).isNotNull();
        assertThat(row.path("title").asText()).isEqualTo("Финальное");
        assertThat(row.path("version").asLong()).isGreaterThanOrEqualTo(1);
        assertThat(row.path("deletedAt").isNull()).isTrue();
    }

    private UUID deviceAny() {
        return UUID.randomUUID();
    }
}
