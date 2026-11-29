package com.parity.api;

import com.parity.domain.Role;
import com.parity.domain.ScheduleKind;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.Instant;

public interface InviteDtos {

    /**
     * password != null/blank включает режим «код+пароль»: инвайту генерируется короткий код.
     * roleGranted допускает только ADMIN и MEMBER (OWNER передаётся отдельно).
     */
    record CreateInviteRequest(
            Role roleGranted,
            Instant expiresAt,
            @Positive Integer maxUses,
            @Size(min = 4, max = 100) String password) {
    }

    record InviteResponse(
            Long id,
            String url,
            String code,
            Role roleGranted,
            boolean hasPassword,
            Instant expiresAt,
            Integer maxUses,
            int usedCount,
            Instant createdAt) {
    }

    record InviteInfoResponse(
            Long scheduleId,
            String scheduleName,
            ScheduleKind scheduleKind,
            String scheduleColor,
            Role roleGranted,
            boolean requiresPassword) {
    }

    record JoinByCodeRequest(
            @NotBlank String code,
            String password) {
    }

    record AcceptInviteRequest(
            String password) {
    }
}
