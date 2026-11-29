package com.parity.service;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Фаза 0, план B: доступ к расписаниям и роли OWNER/ADMIN/MEMBER. */
class ScheduleAccessRolesIT extends IntegrationTestBase {

    record Fixture(String ownerAccess, String memberAccess, long groupId) {}

    /** owner (зарегистрирован) + member (зарегистрирован, вступил по link-инвайту MEMBER). */
    private Fixture fixture() {
        String owner = register("owner");
        String member = register("member");
        long group = createGroup(owner, false);
        String token = linkInvite(owner, group);
        assertThat(post("/invites/" + token + "/accept", member, Map.of()).status()).isEqualTo(200);
        return new Fixture(owner, member, group);
    }

    private long activeMembershipId(String bearer, long scheduleId) {
        return activeMembershipId(bearer, scheduleId, userIdByToken(bearer));
    }

    @Test
    @DisplayName("B1: не-участник читает GROUP → 404 (существование не раскрываем)")
    void strangerGets404() {
        Fixture f = fixture();
        Resp r = get("/schedules/" + f.groupId(), register("stranger"));
        assertThat(r.status()).isEqualTo(404);
        assertThat(r.code()).isEqualTo("SCHEDULE_NOT_FOUND");
    }

    @Test
    @DisplayName("B2: чужое PERSONAL → 404, своё → OWNER")
    void personalVisibleOnlyToOwner() {
        String owner = register("personal1");
        long personalId = get("/me/schedules", owner).body().get(0).path("id").asLong();

        assertThat(get("/schedules/" + personalId, register("personal2")).status()).isEqualTo(404);
        Resp mine = get("/schedules/" + personalId, owner);
        assertThat(mine.status()).isEqualTo(200);
        assertThat(mine.body().path("currentUserRole").asText()).isEqualTo("OWNER");
    }

    @Test
    @DisplayName("B3: listMine — personal владельца и группа, роли корректны")
    void listMineMergesPersonalAndMemberships() {
        Fixture f = fixture();
        Resp mine = get("/me/schedules", f.ownerAccess());
        assertThat(mine.body().size()).isEqualTo(2);
        assertThat(mine.body().get(0).path("kind").asText()).isEqualTo("PERSONAL");
        assertThat(mine.body().get(1).path("kind").asText()).isEqualTo("GROUP");
        assertThat(mine.body().get(1).path("currentUserRole").asText()).isEqualTo("OWNER");

        Resp memberList = get("/me/schedules", f.memberAccess());
        assertThat(memberList.body().size()).isEqualTo(2); // свой personal + группа
        assertThat(memberList.body().get(1).path("currentUserRole").asText()).isEqualTo("MEMBER");
    }

    @Test
    @DisplayName("B4: PATCH — MEMBER → 403, админ ок, битый timezone → 400")
    void updatePermissions() {
        Fixture f = fixture();
        long memberMid = activeMembershipId(f.memberAccess(), f.groupId());

        Resp memberPatch = patch("/schedules/" + f.groupId(), f.memberAccess(),
                Map.of("name", "Hacked"));
        assertThat(memberPatch.status()).isEqualTo(403);
        assertThat(memberPatch.code()).isEqualTo("ADMIN_REQUIRED");

        // owner повышает member до админа, админ может править
        assertThat(post("/schedules/" + f.groupId() + "/members/" + memberMid + "/promote",
                f.ownerAccess(), null).status()).isEqualTo(200);

        Resp adminPatch = patch("/schedules/" + f.groupId(), f.memberAccess(),
                Map.of("name", "Новое имя", "color", "#FF0000", "timezone", "Europe/Berlin"));
        assertThat(adminPatch.status()).isEqualTo(200);
        assertThat(adminPatch.body().path("name").asText()).isEqualTo("Новое имя");
        assertThat(adminPatch.body().path("color").asText()).isEqualTo("#FF0000");
        assertThat(adminPatch.body().path("timezone").asText()).isEqualTo("Europe/Berlin");

        Resp badTz = patch("/schedules/" + f.groupId(), f.memberAccess(), Map.of("timezone", "Bogus/Zone"));
        assertThat(badTz.status()).isEqualTo(400);
        assertThat(badTz.code()).isEqualTo("INVALID_TIMEZONE");
    }

    @Test
    @DisplayName("B4b: валидация DTO — пустое тело создания → 400 VALIDATION_FAILED")
    void createValidationFails() {
        Resp r = post("/schedules", register("validator"), Map.of());
        assertThat(r.status()).isEqualTo(400);
        assertThat(r.code()).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    @DisplayName("B5: DELETE — админ → 403 OWNER_REQUIRED, OWNER → 204 с каскадом")
    void deletePermissionsAndCascade() {
        Fixture f = fixture();
        long memberMid = activeMembershipId(f.memberAccess(), f.groupId());
        post("/schedules/" + f.groupId() + "/members/" + memberMid + "/promote", f.ownerAccess(), null);

        assertThat(delete("/schedules/" + f.groupId(), f.memberAccess()).code()).isEqualTo("OWNER_REQUIRED");
        Resp del = delete("/schedules/" + f.groupId(), f.ownerAccess());
        assertThat(del.status()).as("delete: %s", del.raw()).isEqualTo(204);

        assertThat(get("/schedules/" + f.groupId(), f.memberAccess()).status()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM memberships WHERE schedule_id = ?", Long.class, f.groupId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM invites WHERE schedule_id = ?", Long.class, f.groupId())).isZero();
    }

    @Test
    @DisplayName("B6: leave MEMBER; повторный join создаёт новое членство; не-член → 404")
    void leaveAndRejoin() {
        Fixture f = fixture();
        long firstMid = activeMembershipId(f.memberAccess(), f.groupId());

        assertThat(post("/schedules/" + f.groupId() + "/leave", f.memberAccess(), null).status()).isEqualTo(204);

        String token = linkInvite(f.ownerAccess(), f.groupId());
        assertThat(post("/invites/" + token + "/accept", f.memberAccess(), Map.of()).status()).isEqualTo(200);
        long secondMid = activeMembershipId(f.memberAccess(), f.groupId());
        assertThat(secondMid).isNotEqualTo(firstMid);

        assertThat(post("/schedules/" + f.groupId() + "/leave", register("outsider"), null).code())
                .isEqualTo("MEMBERSHIP_NOT_FOUND");
    }

    @Test
    @DisplayName("B7: OWNER уйти нельзя → 409 OWNER_CANNOT_LEAVE")
    void ownerCannotLeave() {
        Fixture f = fixture();
        Resp r = post("/schedules/" + f.groupId() + "/leave", f.ownerAccess(), null);
        assertThat(r.status()).isEqualTo(409);
        assertThat(r.code()).isEqualTo("OWNER_CANNOT_LEAVE");
    }

    @Test
    @DisplayName("B8: transfer — только OWNER; прежний → ADMIN; на себя → 409; на personal → 400")
    void ownershipTransfer() {
        Fixture f = fixture();
        long ownerMid = activeMembershipId(f.ownerAccess(), f.groupId());
        long memberMid = activeMembershipId(f.memberAccess(), f.groupId());

        assertThat(post("/schedules/" + f.groupId() + "/owner", f.memberAccess(),
                Map.of("targetMembershipId", ownerMid)).code()).isEqualTo("OWNER_REQUIRED");

        Resp transfer = post("/schedules/" + f.groupId() + "/owner", f.ownerAccess(),
                Map.of("targetMembershipId", memberMid));
        assertThat(transfer.status()).isEqualTo(200);
        assertThat(transfer.body().path("role").asText()).isEqualTo("OWNER");
        assertThat(get("/schedules/" + f.groupId(), f.ownerAccess()).body().path("currentUserRole").asText())
                .isEqualTo("ADMIN");

        assertThat(post("/schedules/" + f.groupId() + "/owner", f.memberAccess(),
                Map.of("targetMembershipId", memberMid)).code()).isEqualTo("ALREADY_OWNER");

        long personalId = get("/me/schedules", f.ownerAccess()).body().get(0).path("id").asLong();
        assertThat(post("/schedules/" + personalId + "/owner", f.ownerAccess(),
                Map.of("targetMembershipId", ownerMid)).code()).isEqualTo("NOT_GROUP_SCHEDULE");
    }

    @Test
    @DisplayName("B9: схема — второй активный OWNER отклоняется unique-индексом")
    void secondOwnerViolatesDbInvariant() {
        Fixture f = fixture();
        long memberMid = activeMembershipId(f.memberAccess(), f.groupId());
        // OWNER уже есть у создателя; перевод второго активного участника в OWNER должен упасть на уровне БД
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class, () ->
                jdbc.update("UPDATE memberships SET role = 'OWNER' WHERE id = ?", memberMid));
    }

    @Test
    @DisplayName("B10: promote/demote — MEMBER не может, над OWNER → 409, идемпотентно")
    void promoteDemoteRules() {
        Fixture f = fixture();
        long ownerMid = activeMembershipId(f.ownerAccess(), f.groupId());
        long memberMid = activeMembershipId(f.memberAccess(), f.groupId());

        Resp memberPromotes = post("/schedules/" + f.groupId() + "/members/" + memberMid + "/promote",
                f.memberAccess(), null);
        assertThat(memberPromotes.status()).isEqualTo(403);

        Resp promoteOwner = post("/schedules/" + f.groupId() + "/members/" + ownerMid + "/promote",
                f.ownerAccess(), null);
        assertThat(promoteOwner.status()).isEqualTo(409);
        assertThat(promoteOwner.code()).isEqualTo("CANNOT_CHANGE_OWNER");

        assertThat(post("/schedules/" + f.groupId() + "/members/" + memberMid + "/promote",
                f.ownerAccess(), null).body().path("role").asText()).isEqualTo("ADMIN");
        // идемпотентно
        assertThat(post("/schedules/" + f.groupId() + "/members/" + memberMid + "/promote",
                f.ownerAccess(), null).status()).isEqualTo(200);
        // demote
        assertThat(post("/schedules/" + f.groupId() + "/members/" + memberMid + "/demote",
                f.ownerAccess(), null).body().path("role").asText()).isEqualTo("MEMBER");
    }

    @Test
    @DisplayName("B11: removeMember — MEMBER админом ок; ADMIN только OWNER-ом; OWNER неуязвим; себя нельзя")
    void removeMemberRules() {
        Fixture f = fixture();
        long ownerMid = activeMembershipId(f.ownerAccess(), f.groupId());
        long memberMid = activeMembershipId(f.memberAccess(), f.groupId());

        Resp ownerRemoves = delete("/schedules/" + f.groupId() + "/members/" + memberMid, f.ownerAccess());
        assertThat(ownerRemoves.status()).isEqualTo(204);

        // member вернулся; owner повышает его до админа; админ удаляет админа нельзя, себя нельзя, OWNER нельзя
        String token = linkInvite(f.ownerAccess(), f.groupId());
        post("/invites/" + token + "/accept", f.memberAccess(), Map.of());
        long memberMid2 = activeMembershipId(f.memberAccess(), f.groupId());
        post("/schedules/" + f.groupId() + "/members/" + memberMid2 + "/promote", f.ownerAccess(), null);

        assertThat(delete("/schedules/" + f.groupId() + "/members/" + ownerMid, f.memberAccess()).code())
                .isEqualTo("CANNOT_REMOVE_OWNER");
        assertThat(delete("/schedules/" + f.groupId() + "/members/" + memberMid2, f.memberAccess()).code())
                .isEqualTo("USE_LEAVE_ENDPOINT");

        // участник MEMBER удаляется админом
        String third = register("third");
        String token2 = linkInvite(f.ownerAccess(), f.groupId());
        post("/invites/" + token2 + "/accept", third, Map.of());
        long thirdMid = activeMembershipId(third, f.groupId(), userIdByToken(third));
        Resp removeThird = delete("/schedules/" + f.groupId() + "/members/" + thirdMid, f.memberAccess());
        assertThat(removeThird.status()).isEqualTo(204);
    }
}
