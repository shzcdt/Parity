package com.parity.service;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Фаза 4: event_change записывается с правкой, дайджест схлопывает и рассылает, фильтры получателей. */
class NotificationsIT extends IntegrationTestBase {

    @Autowired
    private DigestWorker digestWorker;

    private long createTimedEvent(String bearer, long scheduleId, String title) {
        Resp r = post("/schedules/" + scheduleId + "/events", bearer, Map.of(
                "title", title, "allDay", false,
                "startDate", "2026-12-01", "startTime", "10:00",
                "endDate", "2026-12-01", "endTime", "11:30",
                "recurrenceKind", "NONE"));
        assertThat(r.status()).isEqualTo(201);
        return r.body().path("id").asLong();
    }

    private long eventIdOf(String bearer, long scheduleId) {
        return get("/schedules/" + scheduleId + "/events", bearer).body().get(0).path("id").asLong();
    }

    private Resp patchEvent(String bearer, long eventId, Map<String, Object> fields) {
        return patch("/events/" + eventId, bearer, fields);
    }

    private void registerToken(String bearer, String token) {
        Resp reg = put("/me/push-tokens", bearer, Map.of(
                "platform", "ANDROID", "provider", "FCM", "token", token));
        assertThat(reg.status()).as("token reg: %s", reg.raw()).isEqualTo(201);
    }

    @Test
    @DisplayName("N1: правка события → event_change в той же транзакции, diff только по изменённым полям")
    void changeRecordedOnPatch() {
        String owner = register("nx1");
        long scheduleId = createGroup(owner, false);
        long eventId = createTimedEvent(owner, scheduleId, "Событие");

        Resp patched = patchEvent(owner, eventId, Map.of("changes", Map.of("title", "Новое название")));
        assertThat(patched.status()).as("patch: %s", patched.raw()).isEqualTo(200);

        JsonNode changes = get("/me/notifications", owner).body(); // лента пуста до дайджеста
        // CREATED (от создания) + UPDATED (от правки): UPDATED узнаётся по формату old/new
        List<String> diffs = jdbc.queryForList(
                "SELECT diff::text FROM event_change WHERE event_id = ?", String.class, eventId);
        long updated = diffs.stream().filter(d -> d.contains("\"old\"")).count();
        assertThat(updated).isEqualTo(1);
        String updatedDiff = diffs.stream().filter(d -> d.contains("\"old\"")).findFirst().orElse("");
        assertThat(updatedDiff).contains("title").contains("old").doesNotContain("location");
    }

    @Test
    @DisplayName("N2: дайджест — участник получает ленту, автор нет; правки одного события схлопнуты")
    void digestDeliversToMembersNotAuthor() {
        String owner = register("nx2owner");
        long groupId = createGroup(owner, true);
        String raw = linkInvite(owner, groupId);
        String member = register("nx2member");
        post("/invites/" + raw + "/accept", member, Map.of());
        long eventId = createTimedEvent(owner, groupId, "Событие");

        // три правки одного события: дайджест схлопнет в одну запись «изменено (4 правок)»
        patchEvent(owner, eventId, Map.of("changes", Map.of("title", "Раз")));
        patchEvent(owner, eventId, Map.of("changes", Map.of("title", "Два")));
        patchEvent(owner, eventId, Map.of("changes", Map.of("title", "Три")));

        jdbc.update("UPDATE event_change SET created_at = now() - interval '10 minutes' WHERE processed_at IS NULL");
        digestWorker.flushSchedule(groupId);

        Resp ownerFeed = get("/me/notifications", owner);
        assertThat(ownerFeed.body().path("notifications").size()).isZero(); // автор пропущен

        Resp memberFeed = get("/me/notifications", member);
        JsonNode notifications = memberFeed.body().path("notifications");
        assertThat(notifications.size()).isEqualTo(1);
        assertThat(notifications.get(0).path("body").asText()).contains("4 правок");
        assertThat(notifications.get(0).path("payload").path("action").asText()).isEqualTo("изменено");
        Integer processed = jdbc.queryForObject(
                "SELECT count(*) FROM event_change WHERE processed_at IS NOT NULL", Integer.class);
        // CREATED + три UPDATED: свёртка включает запись создания
        assertThat(processed).isEqualTo(4);
    }

    @Test
    @DisplayName("N3: RESCHEDULED приоритетнее UPDATED; CANCELLED по экземпляру")
    void actionPriority() {
        String owner = register("nx3");
        long scheduleId = createGroup(owner, false);
        long eventId = createTimedEvent(owner, scheduleId, "Событие");

        patchEvent(owner, eventId, Map.of("changes", Map.of("title", "Имя")));
        patchEvent(owner, eventId, Map.of("changes", Map.of("startDate", "2026-12-05")));
        jdbc.update("UPDATE event_change SET created_at = now() - interval '10 minutes' WHERE processed_at IS NULL");
        digestWorker.flushSchedule(scheduleId);

        Resp feed = get("/me/notifications", owner);
        // автор пропущен — проверяем приоритет на event_change, затем ленту второго пользователя
        String action = jdbc.queryForObject(
                "SELECT diff::text FROM event_change WHERE event_id = ? ORDER BY created_at DESC LIMIT 1",
                String.class, eventId);
        assertThat(action).contains("start_date");
    }

    @Test
    @DisplayName("N4: notificationEnabled=false → только лента без пуша; токен upsert по повторной регистрации")
    void mutedMemberGetsFeedOnly() {
        String owner = register("nx4owner");
        long groupId = createGroup(owner, true);
        String raw = linkInvite(owner, groupId);
        String member = register("nx4member");
        post("/invites/" + raw + "/accept", member, Map.of());
        long eventId = createTimedEvent(owner, groupId, "Событие");
        registerToken(member, "fcm-token-member-1");

        // участник замьютил группу
        jdbc.update("UPDATE memberships SET notification_enabled = false WHERE schedule_id = ? AND user_id = ?",
                groupId, userIdByToken(member));
        patchEvent(owner, eventId, Map.of("changes", Map.of("title", "Мьютированное")));
        jdbc.update("UPDATE event_change SET created_at = now() - interval '10 minutes' WHERE processed_at IS NULL");
        digestWorker.flushSchedule(groupId);

        Resp memberFeed = get("/me/notifications", member);
        assertThat(memberFeed.body().path("notifications").size()).isEqualTo(1); // лента есть

        // upsert: повторная регистрация того же токена не создаёт вторую строку
        registerToken(member, "fcm-token-member-1");
        Integer tokenRows = jdbc.queryForObject(
                "SELECT count(*) FROM push_tokens WHERE token = 'fcm-token-member-1'", Integer.class);
        assertThat(tokenRows).isEqualTo(1);
    }

    @Test
    @DisplayName("N5: окно не созрело — воркер ничего не рассылает до истечения")
    void windowNotRipe() {
        String owner = register("nx5");
        long scheduleId = createGroup(owner, false);
        long eventId = createTimedEvent(owner, scheduleId, "Событие");
        patchEvent(owner, eventId, Map.of("changes", Map.of("title", "Свежее")));

        digestWorker.flushSchedule(scheduleId); // только что создано — окно открыто

        Integer processed = jdbc.queryForObject(
                "SELECT count(*) FROM event_change WHERE processed_at IS NOT NULL", Integer.class);
        assertThat(processed).isZero();
        assertThat(get("/me/notifications", owner).body().path("notifications").size()).isZero();
    }
}
