package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import static com.parity.api.AuthDtos.*;

@RestController
public class UserController {

    private final AuthService authService;

    public UserController(AuthService authService) {
        this.authService = authService;
    }

    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal UserPrincipal principal) {
        return authService.getCurrentUser(principal.id());
    }

    @PatchMapping("/me")
    public UserResponse patchMe(@AuthenticationPrincipal UserPrincipal principal,
                               @Valid @RequestBody PatchMeRequest request) {
        return authService.updateCurrentUser(principal.id(), request);
    }
}
