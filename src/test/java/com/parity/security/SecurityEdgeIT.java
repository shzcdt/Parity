package com.parity.security;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Фаза 0, план E: security-края и инварианты схемы БД. */
class SecurityEdgeIT extends IntegrationTestBase {

    @Test
    @DisplayName("E1: нет токена / мусор / токен удалённого пользователя → 401, не 500")
    void unauthorizedCases() {
        assertThat(get("/me", null).status()).isEqualTo(401);
        assertThat(get("/me", "not-a-jwt").status()).isEqualTo(401);
        assertThat(get("/me", "aaa.bbb.ccc").status()).isEqualTo(401);

        // токен гостя после wipe — пользователь удалён, фильтр должен дать 401 без 500
        Resp g = post("/auth/guest", null, Map.of());
        String access = g.body().path("accessToken").asText();
        assertThat(delete("/me/wipe", access).status()).isEqualTo(204);
        assertThat(get("/me", access).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("E2: refresh-ротация — reuse старого → 401, replaced_by_token_hash выставлен")
    void refreshRotation() {
        Resp r = post("/auth/register", null, Map.of("username", "rotator", "password", "password123"));
        String refresh = r.body().path("refreshToken").asText();
        String hash = com.parity.service.TokenHasher.sha256(refresh);

        assertThat(post("/auth/refresh", null, Map.of("refreshToken", refresh)).status()).isEqualTo(200);

        String replacedBy = jdbc.queryForObject(
                "SELECT replaced_by_token_hash FROM refresh_tokens WHERE token_hash = ?", String.class, hash);
        assertThat(replacedBy).isNotBlank();
        assertThat(post("/auth/refresh", null, Map.of("refreshToken", refresh)).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("E3: logout отзывает refresh-токен; неверные креды → 401")
    void logoutAndBadCredentials() {
        assertThat(post("/auth/login", null, Map.of("username", "nobody", "password", "wrongpass")).status())
                .isEqualTo(401);

        String refresh = registerFull("logout1").body().path("refreshToken").asText();
        assertThat(post("/auth/logout", null, Map.of("refreshToken", refresh)).status()).isEqualTo(204);
        assertThat(post("/auth/refresh", null, Map.of("refreshToken", refresh)).status()).isEqualTo(401);
    }

    @Test
    @DisplayName("E4: схема отклоняет невалидные role/status/kind и personal-без-owner")
    void schemaCheckConstraints() {
        jdbc.update("INSERT INTO users (id, username, password_hash, is_anonymous) VALUES (1, 'u', 'x', false)");
        jdbc.update("INSERT INTO schedules (id, kind, name, timezone, version) VALUES (1, 'GROUP', 'g', 'UTC', 0)");
        jdbc.update("INSERT INTO memberships (id, schedule_id, user_id, role, status) VALUES (1, 1, 1, 'OWNER', 'ACTIVE')");

        // невалидная роль
        assertThrows(Exception.class, () -> jdbc.update(
                "INSERT INTO memberships (schedule_id, user_id, role, status) VALUES (1, 1, 'STRANGER', 'ACTIVE')"));
        // невалидный статус
        assertThrows(Exception.class, () -> jdbc.update(
                "INSERT INTO memberships (schedule_id, user_id, role, status) VALUES (1, 1, 'MEMBER', 'LOST')"));
        // невалидный kind
        assertThrows(Exception.class, () -> jdbc.update(
                "INSERT INTO schedules (kind, name, timezone, version) VALUES ('MIXED', 'x', 'UTC', 0)"));
        // PERSONAL без owner_user_id
        assertThrows(Exception.class, () -> jdbc.update(
                "INSERT INTO schedules (kind, name, timezone, version) VALUES ('PERSONAL', 'x', 'UTC', 0)"));
        // GROUP с owner_user_id
        assertThrows(Exception.class, () -> jdbc.update(
                "INSERT INTO schedules (kind, name, timezone, version, owner_user_id) VALUES ('GROUP', 'x', 'UTC', 0, 1)"));
    }
}
