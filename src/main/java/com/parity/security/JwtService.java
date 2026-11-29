package com.parity.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class JwtService {

    private final ObjectMapper objectMapper;
    private final String secret;
    private final long accessExpirationSeconds;
    private final long refreshExpirationSeconds;

    public JwtService(
            ObjectMapper objectMapper,
            @Value("${app.jwt.secret}") String secret,
            @Value("${app.jwt.access-expiration-seconds:900}") long accessExpirationSeconds,
            @Value("${app.jwt.refresh-expiration-seconds:1209600}") long refreshExpirationSeconds) {
        this.objectMapper = objectMapper;
        this.secret = secret;
        this.accessExpirationSeconds = accessExpirationSeconds;
        this.refreshExpirationSeconds = refreshExpirationSeconds;
    }

    public String generateAccessToken(com.parity.domain.User user) {
        return generateToken(Map.of(
                "sub", user.getId().toString(),
                "username", user.getUsername(),
                "type", "access",
                "iat", Instant.now().getEpochSecond(),
                "exp", Instant.now().plusSeconds(accessExpirationSeconds).getEpochSecond()
        ));
    }

    public String generateRefreshToken(com.parity.domain.User user) {
        Instant now = Instant.now();
        return generateToken(Map.of(
                "sub", user.getId().toString(),
                "username", user.getUsername(),
                "type", "refresh",
                // jti делает каждый refresh уникальным даже при одинаковых iat/exp (иначе
                // два токена за одну секунду совпадают байт-в-байт и ломают unique token_hash)
                "jti", java.util.UUID.randomUUID().toString(),
                "iat", now.getEpochSecond(),
                "exp", now.plusSeconds(refreshExpirationSeconds).getEpochSecond()
        ));
    }

    public String extractUsername(String token) {
        return (String) getClaims(token).get("username");
    }

    public Long extractUserId(String token) {
        Object value = getClaims(token).get("sub");
        return Long.valueOf(value.toString());
    }

    public boolean isValidAccessToken(String token) {
        return isValidToken(token) && "access".equals(getClaims(token).get("type"));
    }

    public boolean isValidRefreshToken(String token) {
        return isValidToken(token) && "refresh".equals(getClaims(token).get("type"));
    }

    public boolean isTokenExpired(String token) {
        Map<String, Object> claims = getClaims(token);
        Object exp = claims.get("exp");
        if (exp instanceof Number number) {
            return Instant.now().getEpochSecond() >= number.longValue();
        }
        return true;
    }

    public long getAccessExpirationSeconds() {
        return accessExpirationSeconds;
    }

    public long getRefreshExpirationSeconds() {
        return refreshExpirationSeconds;
    }

    private String generateToken(Map<String, Object> claims) {
        String headerJson = toJson(Map.of("alg", "HS256", "typ", "JWT"));
        String payloadJson = toJson(new LinkedHashMap<>(claims));

        String headerSegment = base64UrlEncode(headerJson.getBytes(StandardCharsets.UTF_8));
        String payloadSegment = base64UrlEncode(payloadJson.getBytes(StandardCharsets.UTF_8));
        String signingInput = headerSegment + "." + payloadSegment;
        String signatureSegment = base64UrlEncode(sign(signingInput.getBytes(StandardCharsets.UTF_8)));

        return signingInput + "." + signatureSegment;
    }

    private boolean isValidToken(String token) {
        String[] segments = token.split("\\.");
        if (segments.length != 3) {
            return false;
        }

        String signingInput = segments[0] + "." + segments[1];
        String expectedSignature = base64UrlEncode(sign(signingInput.getBytes(StandardCharsets.UTF_8)));
        if (!expectedSignature.equals(segments[2])) {
            return false;
        }

        try {
            Map<String, Object> claims = getClaims(token);
            Object exp = claims.get("exp");
            if (exp instanceof Number number) {
                return Instant.now().getEpochSecond() < number.longValue();
            }
            return false;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private Map<String, Object> getClaims(String token) {
        String[] segments = token.split("\\.");
        if (segments.length != 3) {
            throw new IllegalArgumentException("Invalid JWT format");
        }

        try {
            byte[] payloadBytes = Base64.getUrlDecoder().decode(segments[1]);
            return objectMapper.readValue(payloadBytes, Map.class);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Unable to parse JWT payload", ex);
        }
    }

    private byte[] sign(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec spec = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(spec);
            return mac.doFinal(data);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to sign token", ex);
        }
    }

    private String base64UrlEncode(byte[] data) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    private String toJson(Map<String, Object> value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize JWT payload", ex);
        }
    }
}
