package com.parity.api;

import com.parity.domain.PushPlatform;
import com.parity.domain.PushProvider;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.List;

public interface PushTokenDtos {

    record RegisterTokenRequest(
            @NotNull PushPlatform platform,
            @NotNull PushProvider provider,
            @NotBlank String token) {
    }

    record PushTokenResponse(Long id, PushPlatform platform, PushProvider provider,
                             String tokenPreview, Instant createdAt) {
    }

    record PushTokenListResponse(List<PushTokenResponse> tokens) {
    }
}
