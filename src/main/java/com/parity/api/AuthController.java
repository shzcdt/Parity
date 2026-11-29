package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import static com.parity.api.AuthDtos.*;

@RestController
@RequestMapping("/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /** Первый запуск приложения: создание гостевой учётки с её JWT и дефолтным «Моё расписание». */
    @PostMapping("/guest")
    @ResponseStatus(HttpStatus.CREATED)
    public TokenResponse createGuest() {
        return authService.createGuest();
    }

    /**
     * Регистрация. Без Authorization-заголовка — новая учётка;
     * с гостевым JWT — upgrade той же учётной записи (данные сохраняются).
     */
    @PostMapping("/register")
    public TokenResponse register(@AuthenticationPrincipal UserPrincipal principal,
                                  @Valid @RequestBody RegisterRequest request) {
        return authService.register(principal != null ? principal.id() : null, request);
    }

    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return authService.refresh(request);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody RefreshRequest request) {
        authService.logout(request);
    }

}
