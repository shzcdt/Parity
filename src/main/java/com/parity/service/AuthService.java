package com.parity.service;

import com.parity.api.AuthDtos.*;
import com.parity.domain.RefreshToken;
import com.parity.domain.Schedule;
import com.parity.domain.User;
import com.parity.repository.RefreshTokenRepository;
import com.parity.repository.UserRepository;
import com.parity.security.JwtService;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.HexFormat;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final ScheduleService scheduleService;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;

    private final SecureRandom random = new SecureRandom();

    public AuthService(UserRepository userRepository,
                       RefreshTokenRepository refreshTokenRepository,
                       ScheduleService scheduleService,
                       PasswordEncoder passwordEncoder,
                       AuthenticationManager authenticationManager,
                       JwtService jwtService) {
        this.userRepository = userRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.scheduleService = scheduleService;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.jwtService = jwtService;
    }

    /**
     * Первый запуск приложения: гость = полноценная учётка со своим JWT (PROJECT.md 5.1).
     * Сразу получает дефолтное личное «Моё расписание».
     */
    @Transactional
    public TokenResponse createGuest() {
        User guest = new User();
        guest.setUsername(generateGuestUsername());
        guest.setPasswordHash(passwordEncoder.encode(generateRandomSecret()));
        guest.setAnonymous(true);
        touchActivity(guest);
        User saved = userRepository.save(guest);
        scheduleService.createDefaultPersonal(saved);
        return issueTokens(saved);
    }

    /**
     * Регистрация. Без токена — создание учётки; с гостевым JWT — upgrade той же строки
     * (PROJECT.md 5.1, аналог Firebase linkWithCredential): данные переносятся сами,
     * вторая учётка не создаётся.
     */
    @Transactional
    public TokenResponse register(Long principalUserId, RegisterRequest request) {
        String username = normalizeUsername(request.username());
        if (username == null || username.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Username is required");
        }
        if (request.password() == null || request.password().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Password is required");
        }

        if (principalUserId != null) {
            User guest = userRepository.findById(principalUserId)
                    .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Пользователь не найден"));
            if (!guest.isAnonymous()) {
                throw new ApiException(HttpStatus.CONFLICT, "ALREADY_REGISTERED", "Пользователь уже зарегистрирован");
            }
            if (userRepository.existsByUsername(username) && !username.equals(guest.getUsername())) {
                throw new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Username already exists");
            }
            guest.setUsername(username);
            guest.setPasswordHash(passwordEncoder.encode(request.password()));
            guest.setAnonymous(false);
            touchActivity(guest);
            User upgraded = userRepository.save(guest);
            // Переиздание JWT: все прежние refresh этой учётки отзываем
            revokeAllRefreshTokens(upgraded);
            return issueTokens(upgraded);
        }

        if (userRepository.existsByUsername(username)) {
            throw new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Username already exists");
        }
        User user = new User();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        touchActivity(user);
        User saved = userRepository.save(user);
        scheduleService.createDefaultPersonal(saved);
        return issueTokens(saved);
    }

    @Transactional
    public TokenResponse login(LoginRequest request) {
        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(request.username(), request.password())
        );

        User user = userRepository.findByUsername(authentication.getName())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Неверный логин или пароль"));
        touchActivity(user);
        userRepository.save(user);
        return issueTokens(user);
    }

    @Transactional
    public TokenResponse refresh(RefreshRequest request) {
        String rawRefreshToken = request.refreshToken();
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Refresh token is required");
        }
        if (!jwtService.isValidRefreshToken(rawRefreshToken)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Refresh token is invalid or expired");
        }

        Long userId = jwtService.extractUserId(rawRefreshToken);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Пользователь не найден"));

        String tokenHash = TokenHasher.sha256(rawRefreshToken);
        RefreshToken refreshTokenEntity = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Refresh token was not issued by this server"));

        if (refreshTokenEntity.getRevokedAt() != null || refreshTokenEntity.getExpiresAt().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Refresh token is revoked or expired");
        }

        refreshTokenEntity.setRevokedAt(Instant.now());
        String newRefreshToken = jwtService.generateRefreshToken(user);
        refreshTokenEntity.setReplacedByTokenHash(TokenHasher.sha256(newRefreshToken));
        refreshTokenRepository.save(refreshTokenEntity);
        persistRefreshToken(user, newRefreshToken);

        touchActivity(user);
        userRepository.save(user);

        String newAccessToken = jwtService.generateAccessToken(user);
        return new TokenResponse(newAccessToken, newRefreshToken, jwtService.getAccessExpirationSeconds());
    }

    @Transactional
    public void logout(RefreshRequest request) {
        String rawRefreshToken = request.refreshToken();
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }

        refreshTokenRepository.findByTokenHash(TokenHasher.sha256(rawRefreshToken))
                .ifPresent(token -> token.setRevokedAt(Instant.now()));
    }

    /**
     * Удаление всех данных пользователя (reinstall-сценарий гостя, PROJECT.md 5.3).
     * Пока доступно только гостям: у зарегистрированных это удаление аккаунта — вне MVP.
     */
    @Transactional
    public void wipe(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден"));
        if (!user.isAnonymous()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "WIPE_GUESTS_ONLY",
                    "Удаление данных доступно только гостевым учёткам");
        }
        // Личные расписания, membership-и, refresh-токены и уведомления удаляются каскадами FK
        userRepository.delete(user);
    }

    @Transactional
    public UserResponse getCurrentUser(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден"));
        return toUserResponse(user);
    }

    @Transactional
    public UserResponse updateCurrentUser(Long userId, PatchMeRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден"));

        boolean changesCredentials = (request.username() != null && !request.username().isBlank())
                || (request.password() != null && !request.password().isBlank());
        if (user.isAnonymous() && changesCredentials) {
            throw new ApiException(HttpStatus.CONFLICT, "GUEST_MUST_REGISTER",
                    "Гостю для установки логина/пароля используйте POST /auth/register — данные сохранятся");
        }

        if (request.username() != null && !request.username().isBlank()) {
            String normalizedUsername = normalizeUsername(request.username());
            if (userRepository.existsByUsername(normalizedUsername) && !normalizedUsername.equals(user.getUsername())) {
                throw new ApiException(HttpStatus.CONFLICT, "USERNAME_TAKEN", "Username already exists");
            }
            user.setUsername(normalizedUsername);
        }

        if (request.password() != null && !request.password().isBlank()) {
            user.setPasswordHash(passwordEncoder.encode(request.password()));
        }

        User updated = userRepository.save(user);
        return toUserResponse(updated);
    }

    private void revokeAllRefreshTokens(User user) {
        Instant now = Instant.now();
        refreshTokenRepository.findAllByUserIdOrderByCreatedAtDesc(user.getId()).forEach(token -> {
            if (token.getRevokedAt() == null) {
                token.setRevokedAt(now);
            }
        });
    }

    private TokenResponse issueTokens(User user) {
        String accessToken = jwtService.generateAccessToken(user);
        String refreshToken = jwtService.generateRefreshToken(user);
        persistRefreshToken(user, refreshToken);
        return new TokenResponse(accessToken, refreshToken, jwtService.getAccessExpirationSeconds());
    }

    private void persistRefreshToken(User user, String rawRefreshToken) {
        RefreshToken token = new RefreshToken(user, TokenHasher.sha256(rawRefreshToken),
                Instant.now().plusSeconds(jwtService.getRefreshExpirationSeconds()));
        refreshTokenRepository.save(token);
    }

    private void touchActivity(User user) {
        user.setLastActiveAt(Instant.now());
    }

    private UserResponse toUserResponse(User user) {
        return new UserResponse(user.getId(), user.getUsername(), user.isAnonymous());
    }

    private String normalizeUsername(String rawUsername) {
        if (rawUsername == null) {
            return null;
        }
        return rawUsername.trim();
    }

    private String generateGuestUsername() {
        while (true) {
            byte[] bytes = new byte[6];
            random.nextBytes(bytes);
            String username = "guest-" + HexFormat.of().formatHex(bytes);
            if (!userRepository.existsByUsername(username)) {
                return username;
            }
        }
    }

    private String generateRandomSecret() {
        byte[] bytes = new byte[24];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
