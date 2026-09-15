package com.parity.api;

import jakarta.validation.constraints.Positive;

import java.time.Instant;

public interface InviteDtos {

    record CreateInviteRequest(
            Instant expiresAt,
            @Positive Integer maxUses) {
    }

    record InviteResponse(
            Long id,
            String url,
            Instant expiresAt,
            Integer maxUses,
            int usedCount,
            Instant createdAt) {
    }

    record InviteInfoResponse(
            Long scheduleId,
            String scheduleTitle,
            String university,
            String groupName) {
    }
}
