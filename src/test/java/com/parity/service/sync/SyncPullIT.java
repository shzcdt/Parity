package com.parity.service.sync;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Фаза 2, pull-часть: границы окна, видимость по membership/owner, revocation, 410, bootstrap. */
class SyncPullIT extends IntegrationTestBase {

    private Resp push(String bearer, UUID deviceId, long cursor, List<Map<String, Object>> ops) {
        return post("/v1/sync", bearer, Map.of(
                "deviceId", deviceId.toString(), "pullCursor", cursor, "ops", ops));
    }

    private Resp pull(String bearer, UUID deviceId, long cursor) {
        return push(bearer, deviceId, cursor, List.of());
    }

    private UUID deviceOf(String bearer) {
        UUID deviceId = UUID.randomUUID();
        assertThat(bootstrap(bearer, deviceId).status()).isEqualTo(200);
        return deviceId;
    }

    private Resp bootstrap(String bearer, UUID deviceId) {
        return get("/v1/sync/bootstrap?deviceId=" + deviceId, bearer);
    }

    private Map<String, Object> createEventOp(long scheduleId, UUID eventUid) {
        Map<String, Object> op = new java.util.HashMap<>();
        op.put("opId", UUID.randomUUID().toString());
        op.put("entity", "event");
        op.put("opType", "CREATE");
        op.put("uid", eventUid.toString());
        op.put("scheduleUid", scheduleUidOf(scheduleId).toString());
        op.put("changedFields", Map.of(
                "title", "Событие",
                "start_date", "2026-12-01", "start_time", "10:00",
                "end_date", "2026-12-01", "end_time", "11:30",
                "recurrence_kind", "NONE"));
        return op;
    }

    private UUID scheduleUidOf(long scheduleId) {
        return jdbc.queryForObject("SELECT uid FROM schedules WHERE id = ?", UUID.class, scheduleId);
    }

    private long scheduleIdOf(String ownerAccess) {
        return get("/me/schedules", ownerAccess).body().get(0).path("id").asLong();
    }

    private JsonNode pullEvents(Resp r) {
        return r.body().path("changes").path("events");
    }

    @Test
    @DisplayName("L1: pull с неизвестным устройством → 410 CURSOR_INVALIDATED")
    void unknownDeviceInvalidated() {
        String user = register("lx1");
        Resp r = pull(user, UUID.randomUUID(), 0);
        assertThat(r.status()).isEqualTo(410);
        assertThat(r.code()).isEqualTo("CURSOR_INVALIDATED");
    }

    @Test
    @DisplayName("L2: REST-создание события → listener штампует change_seq → pull отдаёт строку")
    void restWritesVisibleInPull() {
        String owner = register("lx2");
        long scheduleId = scheduleIdOf(owner);

        // bootstrap регистрирует device и выдаёт снапшот
        UUID deviceId = UUID.randomUUID();
        Resp boot = bootstrap(owner, deviceId);
        assertThat(boot.status()).isEqualTo(200);
        assertThat(boot.body().path("bootstrap").asBoolean()).isTrue();
        long boundary = boot.body().path("changes").path("boundary").asLong();
        assertThat(boundary).isGreaterThan(0);

        // REST-создание события (не через sync!) — listener обязан проставить change_seq
        Resp created = post("/schedules/" + scheduleId + "/events", owner, Map.of(
                "title", "Из REST", "allDay", false,
                "startDate", "2026-12-01", "startTime", "10:00",
                "endDate", "2026-12-01", "endTime", "11:30",
                "recurrenceKind", "NONE"));
        assertThat(created.status()).isEqualTo(201);

        Resp delta = pull(owner, deviceId, boundary);
        assertThat(delta.status()).isEqualTo(200);
        assertThat(pullEvents(delta).size()).isEqualTo(1);
        assertThat(pullEvents(delta).get(0).path("title").asText()).isEqualTo("Из REST");
        Long seq = jdbc.queryForObject("SELECT change_seq FROM events WHERE title = 'Из REST'", Long.class);
        assertThat(seq).isNotNull();

        // курсор продвинулся: повторный pull пуст
        Resp empty = pull(owner, deviceId, delta.body().path("changes").path("boundary").asLong());
        assertThat(pullEvents(empty).size()).isZero();
    }

    @Test
    @DisplayName("L3: видимость — участник видит события группы, не-участник нет; личное видно только владельцу")
    void pullVisibility() {
        String owner = register("lx3owner");
        long groupId = createGroup(owner, true);
        String raw = linkInvite(owner, groupId);
        String member = register("lx3member");
        post("/invites/" + raw + "/accept", member, Map.of());

        UUID eventUid = UUID.randomUUID();
        push(owner, deviceOf(owner), 0, List.of(createEventOp(groupId, eventUid)));

        UUID memberDevice = UUID.randomUUID();
        bootstrap(member, memberDevice);
        Resp memberPull = pull(member, memberDevice, 0);
        assertThat(memberPull.status()).isEqualTo(200);
        assertThat(pullEvents(memberPull).size()).isEqualTo(1);

        // после bootstrap курсор=device cursor; второй pull с boundary 0 вернёт опять всё —
        // проверяем именно фильтр: не-участник не видит строку вообще
        String outsider = register("lx3out");
        UUID outDevice = UUID.randomUUID();
        bootstrap(outsider, outDevice);
        Resp outPull = pull(outsider, outDevice, 0);
        assertThat(pullEvents(outPull).size()).isZero();

        // личное расписание owner не попадает в pull участника группы
        JsonNode memberSchedules = memberPull.body().path("changes").path("schedules");
        boolean seesPersonal = false;
        for (int i = 0; i < memberSchedules.size(); i++) {
            if ("PERSONAL".equals(memberSchedules.get(i).path("kind").asText())
                    && memberSchedules.get(i).path("ownerUserId").asLong() == userIdByToken(owner)) {
                seesPersonal = true;
            }
        }
        assertThat(seesPersonal).isFalse();
    }

    @Test
    @DisplayName("L4: выход участника → left_at в memberships + revokedScheduleIds")
    void revocationFlows() {
        String owner = register("lx4owner");
        long groupId = createGroup(owner, true);
        String raw = linkInvite(owner, groupId);
        String member = register("lx4member");
        post("/invites/" + raw + "/accept", member, Map.of());
        assertThat(post("/schedules/" + groupId + "/leave", member, null).status()).isEqualTo(204);

        UUID memberDevice = UUID.randomUUID();
        bootstrap(member, memberDevice);
        Resp r = pull(member, memberDevice, 0);
        JsonNode memberships = r.body().path("changes").path("memberships");
        boolean leftSeen = false;
        for (int i = 0; i < memberships.size(); i++) {
            if (memberships.get(i).path("leftAt") != null && !memberships.get(i).path("leftAt").isNull()) {
                leftSeen = true;
            }
        }
        assertThat(leftSeen).isTrue();
        assertThat(r.body().path("changes").path("revokedScheduleIds").toString())
                .contains(String.valueOf(groupId));
    }

    @Test
    @DisplayName("L5: bootstrap после 410 → полный снапшот; устройство перерегистрируется")
    void bootstrapAfterInvalidation() {
        String owner = register("lx5");
        long scheduleId = scheduleIdOf(owner);
        UUID eventUid = UUID.randomUUID();
        push(owner, deviceOf(owner), 0, List.of(createEventOp(scheduleId, eventUid)));

        UUID deviceId = UUID.randomUUID();
        assertThat(pull(owner, deviceId, 0).status()).isEqualTo(410);

        Resp boot = bootstrap(owner, deviceId);
        assertThat(boot.status()).isEqualTo(200);
        assertThat(boot.body().path("bootstrap").asBoolean()).isTrue();
        assertThat(boot.body().path("changes").path("schedules").size()).isEqualTo(1); // личное
        assertThat(boot.body().path("changes").path("events").size()).isEqualTo(1);

        long boundary = boot.body().path("changes").path("boundary").asLong();
        Resp delta = pull(owner, deviceId, boundary);
        assertThat(delta.status()).isEqualTo(200);
        assertThat(pullEvents(delta).size()).isZero();
    }

    @Test
    @DisplayName("L6: device чужого аккаунта → 410 при pull")
    void foreignDeviceInvalidated() {
        String user1 = register("lx6a");
        String user2 = register("lx6b");
        UUID deviceId = UUID.randomUUID();
        bootstrap(user1, deviceId);
        Resp r = pull(user2, deviceId, 0);
        assertThat(r.status()).isEqualTo(410);
        assertThat(r.code()).isEqualTo("CURSOR_INVALIDATED");
    }
}
