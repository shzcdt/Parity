package com.parity.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;
import org.junit.jupiter.api.BeforeEach;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * База интеграционных тестов Фазы 0: реальный PG (parity_test), свежие миграции Flyway,
 * чистые таблицы перед каждым тестом, хелперы HTTP и доменных фабрик.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class IntegrationTestBase {

    @Autowired
    protected ObjectMapper mapper;
    @Autowired
    protected JdbcTemplate jdbc;
    @Autowired
    private Environment env;

    private RestClient restClient;

    public record Resp(int status, JsonNode body, String raw) {
        public String code() {
            return body == null ? null : body.path("code").asText(null);
        }

        @Override
        public String raw() {
            return raw;
        }
    }

    @BeforeEach
    void setUpBase() {
        restClient = RestClient.builder()
                .baseUrl("http://127.0.0.1:" + env.getProperty("local.server.port"))
                // статус не бросает исключение — проверки статусов делаем сами
                .defaultStatusHandler(s -> s.isError(), (req, res) -> { })
                .build();
        jdbc.execute("TRUNCATE users, schedules, memberships, invites, refresh_tokens, outbox_events, notifications, events, event_exceptions, sync_state RESTART IDENTITY CASCADE");
    }

    // --- HTTP helpers ---

    protected Resp call(String method, String path, String bearer, Object body) {
        String json = body == null ? null : mapper.writeValueAsString(body);
        RestClient.RequestBodySpec spec = restClient.method(HttpMethod.valueOf(method)).uri(path)
                .headers(h -> {
                    h.setContentType(MediaType.APPLICATION_JSON);
                    if (bearer != null) {
                        h.setBearerAuth(bearer);
                    }
                });
        ResponseEntity<String> e = (json != null ? spec.body(json) : spec).retrieve().toEntity(String.class);
        JsonNode node = null;
        String raw = e.getBody();
        if (raw != null && !raw.isBlank()) {
            try {
                node = mapper.readTree(raw);
            } catch (Exception ignored) {
                // тело не JSON (не бывает для нашего API)
            }
        }
        return new Resp(e.getStatusCode().value(), node, raw);
    }

    protected Resp get(String path, String bearer) {
        return call("GET", path, bearer, null);
    }

    protected Resp post(String path, String bearer, Object body) {
        return call("POST", path, bearer, body);
    }

    protected Resp patch(String path, String bearer, Object body) {
        return call("PATCH", path, bearer, body);
    }

    protected Resp put(String path, String bearer, Object body) {
        return call("PUT", path, bearer, body);
    }

    protected Resp delete(String path, String bearer) {
        return call("DELETE", path, bearer, null);
    }

    /** Multipart POST (импорт .ics: поле file). */
    protected Resp postMultipart(String path, String bearer, String fileBody) {
        org.springframework.util.MultiValueMap<String, Object> parts = new org.springframework.util.LinkedMultiValueMap<>();
        parts.add("file", new org.springframework.core.io.ByteArrayResource(fileBody.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "calendar.ics";
            }
        });
        ResponseEntity<String> e = restClient.post().uri(path)
                .headers(h -> {
                    if (bearer != null) {
                        h.setBearerAuth(bearer);
                    }
                })
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(parts)
                .retrieve().toEntity(String.class);
        JsonNode node = null;
        String raw = e.getBody();
        if (raw != null && !raw.isBlank()) {
            try {
                node = mapper.readTree(raw);
            } catch (Exception ignored) {
            }
        }
        return new Resp(e.getStatusCode().value(), node, raw);
    }

    // --- Domain factories ---

    /** Регистрирует пользователя, возвращает access-токен. */
    protected String register(String username) {
        Resp r = registerFull(username);
        assertThat(r.status()).as("register(%s) → %s", username, r.raw).isEqualTo(200);
        return r.body().path("accessToken").asText();
    }

    protected Resp registerFull(String username) {
        return post("/auth/register", null, Map.of("username", username, "password", "password123"));
    }

    /** Создаёт гостя, возвращает access-токен. */
    protected String guest() {
        Resp r = post("/auth/guest", null, Map.of());
        assertThat(r.status()).as("guest() → %s", r.raw).isEqualTo(201);
        return r.body().path("accessToken").asText();
    }

    /** Создаёт групповое расписание от имени bearer. Возвращает id. */
    protected long createGroup(String bearer, boolean guestAccessEnabled) {
        Resp r = post("/schedules", bearer, Map.of(
                "name", "Группа", "kind", "GROUP", "timezone", "Europe/Moscow",
                "guestAccessEnabled", guestAccessEnabled));
        assertThat(r.status()).as("createGroup → %s", r.raw).isEqualTo(201);
        return r.body().path("id").asLong();
    }

    /** Создаёт link-инвайт (без пароля), возвращает сырой токен из URL. */
    protected String linkInvite(String bearer, long scheduleId) {
        Resp r = post("/schedules/" + scheduleId + "/invites", bearer, Map.of());
        assertThat(r.status()).isEqualTo(201);
        String url = r.body().path("url").asText();
        return url.substring(url.lastIndexOf('/') + 1);
    }

    protected long activeMembershipId(String bearer, long scheduleId, long userId) {
        return jdbc.queryForObject(
                "SELECT id FROM memberships WHERE schedule_id = ? AND user_id = ? AND left_at IS NULL",
                Long.class, scheduleId, userId);
    }

    protected long userIdByToken(String bearer) {
        Resp me = get("/me", bearer);
        assertThat(me.status()).isEqualTo(200);
        return me.body().path("id").asLong();
    }
}
