package com.parity.service;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Фаза 0, план A: гостевой цикл — bootstrap, upgrade, wipe, TTL, активность. */
class GuestLifecycleIT extends IntegrationTestBase {

    @Autowired
    private GuestCleanupJob guestCleanupJob;

    @Test
    @DisplayName("A1: bootstrap гостя → 201, JWT работает, isAnonymous=true")
    void guestBootstrap() {
        Resp r = post("/auth/guest", null, Map.of());
        assertThat(r.status()).isEqualTo(201);
        String access = r.body().path("accessToken").asText();
        assertThat(access).isNotBlank();
        assertThat(r.body().path("refreshToken").asText()).isNotBlank();

        Resp me = get("/me", access);
        assertThat(me.status()).isEqualTo(200);
        assertThat(me.body().path("isAnonymous").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("A2: у гостя ровно одно «Моё расписание», PERSONAL, роль OWNER, без membership")
    void guestGetsDefaultPersonalSchedule() {
        String guest = guest();
        Resp schedules = get("/me/schedules", guest);
        assertThat(schedules.status()).isEqualTo(200);
        assertThat(schedules.body().size()).isEqualTo(1);
        assertThat(schedules.body().get(0).path("name").asText()).isEqualTo("Моё расписание");
        assertThat(schedules.body().get(0).path("kind").asText()).isEqualTo("PERSONAL");
        assertThat(schedules.body().get(0).path("currentUserRole").asText()).isEqualTo("OWNER");

        long userId = userIdByToken(guest);
        Long memberships = jdbc.queryForObject(
                "SELECT count(*) FROM memberships WHERE user_id = ?", Long.class, userId);
        assertThat(memberships).isZero();
    }

    @Test
    @DisplayName("A3: гость не может создать GROUP → 403 GUEST_FORBIDDEN")
    void guestCannotCreateGroup() {
        Resp r = post("/schedules", guest(), Map.of(
                "name", "Grp", "kind", "GROUP", "timezone", "Europe/Moscow"));
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.code()).isEqualTo("GUEST_FORBIDDEN");
    }

    @Test
    @DisplayName("A4: гость может создать PERSONAL без membership")
    void guestCanCreatePersonal() {
        String guest = guest();
        long userId = userIdByToken(guest);
        Resp r = post("/schedules", guest, Map.of(
                "name", "Личное", "kind", "PERSONAL", "timezone", "Europe/Moscow"));
        assertThat(r.status()).isEqualTo(201);

        Long memberships = jdbc.queryForObject(
                "SELECT count(*) FROM memberships WHERE user_id = ?", Long.class, userId);
        assertThat(memberships).isZero();
    }

    @Test
    @DisplayName("A5: register с гостевым JWT — upgrade: тот же id, данные на месте, старые refresh отозваны")
    void registerUpgradesGuestAccount() {
        Resp g = post("/auth/guest", null, Map.of());
        String guestAccess = g.body().path("accessToken").asText();
        String guestRefresh = g.body().path("refreshToken").asText();
        long guestId = userIdByToken(guestAccess);

        Resp up = post("/auth/register", guestAccess, Map.of("username", "upgraded", "password", "password123"));
        assertThat(up.status()).isEqualTo(200);
        assertThat(up.body().path("accessToken").asText()).isNotBlank();

        Resp me = get("/me", up.body().path("accessToken").asText());
        assertThat(me.body().path("id").asLong()).isEqualTo(guestId);
        assertThat(me.body().path("isAnonymous").asBoolean()).isFalse();

        // данные переехали с гостем автоматически
        assertThat(get("/me/schedules", up.body().path("accessToken").asText()).body().size()).isEqualTo(1);

        // логин по новым креденшелам
        Resp login = post("/auth/login", null, Map.of("username", "upgraded", "password", "password123"));
        assertThat(login.status()).isEqualTo(200);

        // старый refresh отозван при переиздании
        Resp oldRefresh = post("/auth/refresh", null, Map.of("refreshToken", guestRefresh));
        assertThat(oldRefresh.status()).isEqualTo(401);
    }

    @Test
    @DisplayName("A6: register с занятым username → 409 USERNAME_TAKEN")
    void registerUpgradeUsernameConflict() {
        register("busy");
        String g = guest();
        Resp r = post("/auth/register", g, Map.of("username", "busy", "password", "password123"));
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.code()).isEqualTo("USERNAME_TAKEN");
    }

    @Test
    @DisplayName("A7: повторный register под зарегистрированной учёткой → 409 ALREADY_REGISTERED")
    void doubleRegisterForbidden() {
        String g = guest();
        Resp first = post("/auth/register", g, Map.of("username", "first", "password", "password123"));
        assertThat(first.status()).isEqualTo(200);
        // используем СВЕЖИЙ токен из ответа апгрейда (старый гостевой умер: username-claim изменился)
        String upgradedAccess = first.body().path("accessToken").asText();
        Resp r = post("/auth/register", upgradedAccess, Map.of("username", "second", "password", "password123"));
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.code()).isEqualTo("ALREADY_REGISTERED");
    }

    @Test
    @DisplayName("A8: register без JWT — новая учётка со своим дефолтным personal")
    void freshRegisterGetsDefaultSchedule() {
        Resp r = registerFull("fresh");
        assertThat(r.status()).isEqualTo(200);
        String access = r.body().path("accessToken").asText();
        assertThat(get("/me", access).body().path("isAnonymous").asBoolean()).isFalse();
        assertThat(get("/me/schedules", access).body().size()).isEqualTo(1);
    }

    @Test
    @DisplayName("A9: PATCH /me гостем креденшелов → 409 GUEST_MUST_REGISTER; PATCH зарегистрированным работает")
    void patchMeRules() {
        String g = guest();
        Resp guestPatch = patch("/me", g, Map.of("username", "nope", "password", "password123"));
        assertThat(guestPatch.status()).isEqualTo(409);
        assertThat(guestPatch.code()).isEqualTo("GUEST_MUST_REGISTER");

        String user = register("patcher");
        Resp rename = patch("/me", user, Map.of("username", "patched"));
        assertThat(rename.status()).as("rename: %s", rename.raw()).isEqualTo(200);
        assertThat(rename.body().path("username").asText()).isEqualTo("patched");
        assertThat(rename.body().path("isAnonymous").asBoolean()).isFalse();

        Resp repasswd = patch("/me", user, Map.of("password", "newpassword1"));
        assertThat(repasswd.status()).as("repasswd: %s", repasswd.raw()).isEqualTo(200);
        Resp login = post("/auth/login", null, Map.of("username", "patched", "password", "newpassword1"));
        assertThat(login.status()).as("login: %s", login.raw()).isEqualTo(200);
    }

    @Test
    @DisplayName("A9b: PATCH username на занятый → 409")
    void patchMeUsernameConflict() {
        register("taken");
        String user = register("changer");
        Resp r = patch("/me", user, Map.of("username", "taken"));
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.code()).isEqualTo("USERNAME_TAKEN");
    }

    @Test
    @DisplayName("A10: wipe гостя — 204, данные и токены умирают")
    void guestWipe() {
        Resp g = post("/auth/guest", null, Map.of());
        String access = g.body().path("accessToken").asText();
        String refresh = g.body().path("refreshToken").asText();
        long userId = userIdByToken(access);

        assertThat(delete("/me/wipe", access).status()).isEqualTo(204);

        assertThat(get("/me", access).status()).isEqualTo(401);
        assertThat(post("/auth/refresh", null, Map.of("refreshToken", refresh)).status()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, userId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM schedules WHERE owner_user_id = ?", Long.class, userId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Long.class, userId)).isZero();
    }

    @Test
    @DisplayName("A11: wipe зарегистрированного → 403 WIPE_GUESTS_ONLY")
    void registeredWipeForbidden() {
        String user = register("persistent");
        Resp r = delete("/me/wipe", user);
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.code()).isEqualTo("WIPE_GUESTS_ONLY");
    }

    @Test
    @DisplayName("A12: TTL-джоба удаляет неактивных гостей, не трогает свежих и зарегистрированных")
    void ttlCleanupRemovesOnlyStaleGuests() {
        Resp g = post("/auth/guest", null, Map.of());
        long staleGuestId = userIdByToken(g.body().path("accessToken").asText());
        long freshGuestId = userIdByToken(guest());
        long userId = userIdByToken(register("oldhuman"));

        jdbc.update("UPDATE users SET last_active_at = now() - interval '91 days' WHERE id IN (?, ?)",
                staleGuestId, userId);

        guestCleanupJob.cleanupInactiveGuests();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, staleGuestId)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, freshGuestId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE id = ?", Long.class, userId)).isEqualTo(1);
    }

    @Test
    @DisplayName("A13: last_active_at обновляется при refresh")
    void activityTouchedOnRefresh() {
        Resp g = post("/auth/guest", null, Map.of());
        long userId = userIdByToken(g.body().path("accessToken").asText());
        String refresh = g.body().path("refreshToken").asText();

        jdbc.update("UPDATE users SET last_active_at = now() - interval '1 hour' WHERE id = ?", userId);
        assertThat(post("/auth/refresh", null, Map.of("refreshToken", refresh)).status()).isEqualTo(200);

        var age = jdbc.queryForObject(
                "SELECT last_active_at > now() - interval '1 minute' FROM users WHERE id = ?",
                Boolean.class, userId);
        assertThat(age).isTrue();
    }
}
