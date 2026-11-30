package com.parity.service;

import com.parity.api.PushTokenDtos.*;
import com.parity.domain.PushToken;
import com.parity.domain.User;
import com.parity.repository.PushTokenRepository;
import com.parity.repository.UserRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class PushTokenService {

    private final PushTokenRepository pushTokenRepository;
    private final UserRepository userRepository;

    public PushTokenService(PushTokenRepository pushTokenRepository, UserRepository userRepository) {
        this.pushTokenRepository = pushTokenRepository;
        this.userRepository = userRepository;
    }

    /** Регистрация токена устройства: тот же token = upsert (уникальность глобальная). */
    @Transactional
    public PushTokenResponse register(Long userId, RegisterTokenRequest request) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден"));
        PushToken token = pushTokenRepository.findByToken(request.token()).orElseGet(PushToken::new);
        token.setUser(user);
        token.setPlatform(request.platform());
        token.setProvider(request.provider());
        token.setToken(request.token());
        PushToken saved = pushTokenRepository.save(token);
        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public PushTokenListResponse list(Long userId) {
        return new PushTokenListResponse(pushTokenRepository.findByUserId(userId).stream()
                .map(this::toResponse).toList());
    }

    @Transactional
    public void delete(Long userId, String token) {
        pushTokenRepository.findByToken(token)
                .filter(t -> t.getUser().getId().equals(userId))
                .ifPresent(pushTokenRepository::delete);
    }

    private PushTokenResponse toResponse(PushToken token) {
        String preview = token.getToken().length() > 8
                ? token.getToken().substring(0, 8) + "…" : token.getToken();
        return new PushTokenResponse(token.getId(), token.getPlatform(), token.getProvider(),
                preview, token.getCreatedAt());
    }
}
