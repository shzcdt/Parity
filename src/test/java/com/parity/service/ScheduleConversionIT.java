package com.parity.service;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Фаза 0, план C: перевод личное ↔ групповое. */
class ScheduleConversionIT extends IntegrationTestBase {

    private long personalIdOf(String bearer) {
        return get("/me/schedules", bearer).body().get(0).path("id").asLong();
    }

    @Test
    @DisplayName("C1: personal → GROUP: owner_user_id сброшен, OWNER-membership создан")
    void personalBecomesGroup() {
        String owner = register("conv1");
        long personal = personalIdOf(owner);
        long userId = userIdByToken(owner);

        Resp r = patch("/schedules/" + personal, owner, Map.of("kind", "GROUP"));
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().path("kind").asText()).isEqualTo("GROUP");
        assertThat(r.body().path("currentUserRole").asText()).isEqualTo("OWNER");
        assertThat(r.body().path("guestAccessEnabled").asBoolean()).isFalse();

        Long ownerUserId = jdbc.queryForObject("SELECT owner_user_id FROM schedules WHERE id = ?", Long.class, personal);
        assertThat(ownerUserId).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM memberships WHERE schedule_id = ? AND role = 'OWNER' AND left_at IS NULL",
                Long.class, personal)).isEqualTo(1);

        // личный список теперь через membership
        assertThat(get("/me/schedules", owner).body().get(0).path("currentUserRole").asText()).isEqualTo("OWNER");
        assertThat(userId).isNotNull();
    }

    @Test
    @DisplayName("C2: GROUP → PERSONAL при других участниках → 409 GROUP_HAS_MEMBERS")
    void groupWithMembersCannotBecomePersonal() {
        String owner = register("conv2");
        String member = register("conv2m");
        long group = createGroup(owner, true);
        String token = linkInvite(owner, group);
        post("/invites/" + token + "/accept", member, Map.of());

        Resp r = patch("/schedules/" + group, owner, Map.of("kind", "PERSONAL"));
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.code()).isEqualTo("GROUP_HAS_MEMBERS");
    }

    @Test
    @DisplayName("C3: GROUP → PERSONAL соло: membership закрыт, owner_user_id заполнен")
    void soloGroupBecomesPersonal() {
        String owner = register("conv3");
        long group = createGroup(owner, false);

        Resp r = patch("/schedules/" + group, owner, Map.of("kind", "PERSONAL"));
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.body().path("kind").asText()).isEqualTo("PERSONAL");
        assertThat(r.body().path("currentUserRole").asText()).isEqualTo("OWNER");

        Long ownerUserId = jdbc.queryForObject("SELECT owner_user_id FROM schedules WHERE id = ?", Long.class, group);
        assertThat(ownerUserId).isEqualTo(userIdByToken(owner));
        Integer activeMemberships = jdbc.queryForObject(
                "SELECT count(*) FROM memberships WHERE schedule_id = ? AND left_at IS NULL", Integer.class, group);
        assertThat(activeMemberships).isZero();
    }

    @Test
    @DisplayName("C4: MEMBER не может менять kind → 403 ADMIN_REQUIRED")
    void memberCannotConvert() {
        String owner = register("conv4");
        String member = register("conv4m");
        long group = createGroup(owner, true);
        String token = linkInvite(owner, group);
        post("/invites/" + token + "/accept", member, Map.of());

        Resp r = patch("/schedules/" + group, member, Map.of("kind", "PERSONAL"));
        assertThat(r.status()).isEqualTo(403);
        assertThat(r.code()).isEqualTo("ADMIN_REQUIRED");
    }
}
