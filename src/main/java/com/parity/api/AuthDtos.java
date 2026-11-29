package com.parity.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public interface AuthDtos {
    record RegisterRequest(
            @NotBlank @Size(min = 3, max = 50) String username,
            @NotBlank @Size(min = 8, max = 100) String password) {
    }

    record LoginRequest(
            @NotBlank String username,
            @NotBlank String password) {
    }

    record RefreshRequest(
            @NotBlank String refreshToken) {
    }

    record TokenResponse(String accessToken, String refreshToken, long expiresIn) {
    }

    record UserResponse(Long id, String username, boolean isAnonymous) {
    }

    record PatchMeRequest(
            @Size(min = 3, max = 50) String username,
            @Size(min = 8, max = 100) String password) {
    }
}
