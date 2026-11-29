package com.parity.service;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Фаза 0, план D: инвайты — ссылка, код+пароль, роли, гостевые ограничения. */
class InviteFlowIT extends IntegrationTestBase {

    private long createInvite(String bearer, long scheduleId, Map<String, Object> body) {
        Resp r = post("/schedules/" + scheduleId + "/invites", bearer, body);
        assertThat(r.status()).isEqualTo(201);
        return r.body().path("id").asLong();
    }

    @Test
    @DisplayName("D1: link-инвайт: дефолт MEMBER, expiry ~30 дней, без кода")
    void linkInviteDefaults() {
        String owner = register("d1x");
        long group = createGroup(owner, true);

        Resp r = post("/schedules/" + group + "/invites", owner, Map.of());
        assertThat(r.status()).isEqualTo(201);
        assertThat(r.body().path("roleGranted").asText()).isEqualTo("MEMBER");
        assertThat(r.body().path("hasPassword").asBoolean()).isFalse();
        assertThat(r.body().path("code").isNull()).isTrue();
        assertThat(r.body().path("url").asText()).startsWith("parity://invites/");
        // expiry примерно +30 дней (±1 минута на гонку)
        java.time.Instant expiresAt = java.time.Instant.parse(r.body().path("expiresAt").asText());
        long expiresInDays = (expiresAt.getEpochSecond() - java.time.Instant.now().getEpochSecond()) / 86400;
        assertThat(expiresInDays).isBetween(29L, 31L);
    }

    @Test
    @DisplayName("D2: на PERSONAL → 400; OWNER инвайтом → 400; ADMIN инвайт — только OWNER")
    void inviteCreationRestrictions() {
        String owner = register("d2x");
        long personal = get("/me/schedules", owner).body().get(0).path("id").asLong();
        assertThat(post("/schedules/" + personal + "/invites", owner, Map.of()).code()).isEqualTo("NOT_GROUP_SCHEDULE");

        long group = createGroup(owner, false);
        assertThat(post("/schedules/" + group + "/invites", owner,
                Map.of("roleGranted", "OWNER")).code()).isEqualTo("CANNOT_GRANT_OWNER");

        // member пытается выдать ADMIN-инвайт → 403; owner может
        String member = register("d2mx");
        String token = linkInvite(owner, group);
        post("/invites/" + token + "/accept", member, Map.of());
        long memberMid = activeMembershipId(member, group, userIdByToken(member));

        Resp memberAdminInvite = post("/schedules/" + group + "/invites", member, Map.of("roleGranted", "ADMIN"));
        assertThat(memberAdminInvite.status()).isEqualTo(403);
        assertThat(memberAdminInvite.code()).isEqualTo("ADMIN_REQUIRED");

        assertThat(post("/schedules/" + group + "/invites", owner, Map.of("roleGranted", "ADMIN")).status()).isEqualTo(201);
        assertThat(memberMid).isNotNull();
    }

    @Test
    @DisplayName("D3: инвайт с паролем получает код: 8 символов, алфавит без похожих знаков")
    void passwordInviteGeneratesCode() {
        String owner = register("d3x");
        long group = createGroup(owner, true);
        Resp r = post("/schedules/" + group + "/invites", owner,
                Map.of("password", "invitepass1"));
        String code = r.body().path("code").asText();
        assertThat(code).hasSize(8).matches("[A-Z2-9]{8}");
        assertThat(r.body().path("hasPassword").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("D4: accept по ссылке и по коду (lowercase), роль = role_granted, used_count растёт")
    void acceptByTokenAndCode() {
        String owner = register("d4x");
        long group = createGroup(owner, true);
        String raw = linkInvite(owner, group);

        String joiner1 = register("d4ax");
        Resp byToken = post("/invites/" + raw + "/accept", joiner1, Map.of());
        assertThat(byToken.status()).isEqualTo(200);
        assertThat(byToken.body().path("currentUserRole").asText()).isEqualTo("MEMBER");

        Resp codeInvite = post("/schedules/" + group + "/invites", owner, Map.of("password", "passpass1"));
        String code = codeInvite.body().path("code").asText();

        String joiner2 = register("d4bx");
        Resp byCode = post("/schedules/join", joiner2, Map.of("code", code.toLowerCase(), "password", "passpass1"));
        assertThat(byCode.status()).isEqualTo(200);

        Integer used = jdbc.queryForObject(
                "SELECT used_count FROM invites WHERE id = ?", Integer.class,
                codeInvite.body().path("id").asLong());
        assertThat(used).isEqualTo(1);
    }

    @Test
    @DisplayName("D5: неверный/отсутствующий пароль → 401 INVALID_INVITE_PASSWORD")
    void wrongPasswordRejected() {
        String owner = register("d5x");
        long group = createGroup(owner, true);
        String code = post("/schedules/" + group + "/invites", owner, Map.of("password", "rightpass1"))
                .body().path("code").asText();
        String joiner = register("d5jx");

        Resp wrong = post("/schedules/join", joiner, Map.of("code", code, "password", "wrongpass1"));
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(wrong.code()).isEqualTo("INVALID_INVITE_PASSWORD");

        Resp missing = post("/schedules/join", joiner, Map.of("code", code));
        assertThat(missing.status()).isEqualTo(401);
    }

    @Test
    @DisplayName("D6: revoked/expired/exhausted → 410")
    void unusableInvites() {
        String owner = register("d6x");
        long group = createGroup(owner, true);
        String joiner = register("d6jx");

        // revoked: отзываем по id, вход по коду умирает
        Resp revocable = post("/schedules/" + group + "/invites", owner, Map.of("password", "passpass1"));
        delete("/schedules/" + group + "/invites/" + revocable.body().path("id").asLong(), owner);
        Resp revokedJoin = post("/schedules/join", joiner, Map.of(
                "code", revocable.body().path("code").asText(), "password", "passpass1"));
        assertThat(revokedJoin.status()).isEqualTo(410);
        assertThat(revokedJoin.code()).isEqualTo("INVITE_REVOKED");

        // expired
        Resp expired = post("/schedules/" + group + "/invites", owner,
                Map.of("password", "passpass2", "expiresAt", java.time.Instant.now().minusSeconds(60).toString()));
        Resp expiredJoin = post("/schedules/join", joiner, Map.of(
                "code", expired.body().path("code").asText(), "password", "passpass2"));
        assertThat(expiredJoin.status()).isEqualTo(410);
        assertThat(expiredJoin.code()).isEqualTo("INVITE_EXPIRED");

        // exhausted: max_uses=1
        Resp limited = post("/schedules/" + group + "/invites", owner,
                Map.of("password", "passpass3", "maxUses", 1));
        String code = limited.body().path("code").asText();
        assertThat(post("/schedules/join", joiner, Map.of("code", code, "password", "passpass3")).status()).isEqualTo(200);
        Resp second = post("/schedules/join", register("d6j2x"), Map.of("code", code, "password", "passpass3"));
        assertThat(second.status()).isEqualTo(410);
        assertThat(second.code()).isEqualTo("INVITE_EXHAUSTED");
    }

    @Test
    @DisplayName("D7: гость — 403 при выключенном guest_access, 200 при включённом, остаётся после выключения")
    void guestAccessRules() {
        String owner = register("d7x");
        long group = createGroup(owner, false); // guests off
        String raw = linkInvite(owner, group);
        String guest = guest();

        Resp blocked = post("/invites/" + raw + "/accept", guest, Map.of());
        assertThat(blocked.status()).isEqualTo(403);
        assertThat(blocked.code()).isEqualTo("GUEST_ACCESS_DISABLED");

        assertThat(patch("/schedules/" + group, owner, Map.of("guestAccessEnabled", true)).status()).isEqualTo(200);
        Resp joined = post("/invites/" + raw + "/accept", guest, Map.of());
        assertThat(joined.status()).isEqualTo(200);
        assertThat(joined.body().path("currentUserRole").asText()).isEqualTo("MEMBER");

        assertThat(patch("/schedules/" + group, owner, Map.of("guestAccessEnabled", false)).status()).isEqualTo(200);
        // уже вошедший гость сохраняет доступ и данные
        assertThat(get("/schedules/" + group, guest).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("D8: повторный accept → 409 ALREADY_MEMBER, used_count не накручивается")
    void reAcceptDoesNotInflateUsedCount() {
        String owner = register("d8x");
        long group = createGroup(owner, true);
        Resp inv = post("/schedules/" + group + "/invites", owner, Map.of());
        assertThat(inv.status()).isEqualTo(201);
        long inviteId = inv.body().path("id").asLong();
        String raw = inv.body().path("url").asText();
        raw = raw.substring(raw.lastIndexOf('/') + 1);
        String member = register("d8mx");

        assertThat(post("/invites/" + raw + "/accept", member, Map.of()).status()).isEqualTo(200);
        Resp again = post("/invites/" + raw + "/accept", member, Map.of());
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.code()).isEqualTo("ALREADY_MEMBER");

        Integer used = jdbc.queryForObject("SELECT used_count FROM invites WHERE id = ?", Integer.class, inviteId);
        assertThat(used).isEqualTo(1);
    }

    @Test
    @DisplayName("D9: list — только админы; отозванных нет; секреты не утекают")
    void listAndRevoke() {
        String owner = register("d9x");
        String member = register("d9mx");
        long group = createGroup(owner, false);
        String raw = linkInvite(owner, group);
        post("/invites/" + raw + "/accept", member, Map.of());

        assertThat(get("/schedules/" + group + "/invites", member).status()).isEqualTo(403);

        long inviteId = createInvite(owner, group, Map.of());
        Resp list = get("/schedules/" + group + "/invites", owner);
        assertThat(list.body().size()).isEqualTo(2); // link-инвайт из fixture + новый
        assertThat(list.body().get(0).path("url").isNull()).isTrue();
        assertThat(list.body().get(0).path("code").isNull()).isTrue();

        assertThat(delete("/schedules/" + group + "/invites/" + inviteId, owner).status()).isEqualTo(204);
        assertThat(delete("/schedules/" + group + "/invites/" + inviteId, owner).code()).isEqualTo("INVITE_NOT_FOUND");
        assertThat(get("/schedules/" + group + "/invites", owner).body().size()).isEqualTo(1);
    }
}
