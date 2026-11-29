package com.parity.security;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

class JwtServiceTest {

    private final JwtService jwt = new JwtService(JsonMapper.builder().build(), "unit-test-secret", 900, 1209600);

    private com.parity.domain.User user(long id, String username) {
        com.parity.domain.User u = new com.parity.domain.User();
        u.setId(id);
        u.setUsername(username);
        return u;
    }

    @Test
    void accessTokenRoundTrip() {
        String token = jwt.generateAccessToken(user(7L, "vasya"));
        assertThat(jwt.isValidAccessToken(token)).isTrue();
        assertThat(jwt.isValidRefreshToken(token)).isFalse();
        assertThat(jwt.extractUserId(token)).isEqualTo(7L);
        assertThat(jwt.extractUsername(token)).isEqualTo("vasya");
        assertThat(jwt.isTokenExpired(token)).isFalse();
    }

    @Test
    void refreshTokenRoundTrip() {
        String token = jwt.generateRefreshToken(user(1L, "u"));
        assertThat(jwt.isValidRefreshToken(token)).isTrue();
        assertThat(jwt.isValidAccessToken(token)).isFalse();
    }

    @Test
    void tamperedPayloadIsInvalid() {
        String token = jwt.generateAccessToken(user(1L, "u"));
        String[] parts = token.split("\\.");
        String tampered = parts[0] + "." + parts[1] + "x" + "." + parts[2];
        assertThat(jwt.isValidAccessToken(tampered)).isFalse();
    }

    @Test
    void tamperedSignatureIsInvalid() {
        String token = jwt.generateAccessToken(user(1L, "u"));
        String forged = token.substring(0, token.length() - 2) + (token.endsWith("aa") ? "bb" : "aa");
        assertThat(jwt.isValidAccessToken(forged)).isFalse();
    }

    @Test
    void expiredTokenIsInvalid() {
        JwtService expired = new JwtService(JsonMapper.builder().build(), "unit-test-secret", -1, -1);
        String token = expired.generateAccessToken(user(1L, "u"));
        assertThat(expired.isValidAccessToken(token)).isFalse();
        assertThat(expired.isTokenExpired(token)).isTrue();
    }

    @Test
    void malformedTokensAreInvalid() {
        assertThat(jwt.isValidAccessToken("garbage")).isFalse();
        assertThat(jwt.isValidAccessToken("a.b")).isFalse();
        assertThat(jwt.isValidAccessToken("not.a.base64!!")).isFalse();
    }

    @Test
    void otherSecretProducesInvalidSignature() {
        JwtService alien = new JwtService(JsonMapper.builder().build(), "other-secret", 900, 1209600);
        String token = alien.generateAccessToken(user(1L, "u"));
        assertThat(jwt.isValidAccessToken(token)).isFalse();
    }

    @Test
    void expirationSecondsExposed() {
        assertThat(jwt.getAccessExpirationSeconds()).isEqualTo(900);
        assertThat(jwt.getRefreshExpirationSeconds()).isEqualTo(1209600);
    }
}
