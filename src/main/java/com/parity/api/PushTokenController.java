package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.PushTokenService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import static com.parity.api.PushTokenDtos.*;

@RestController
public class PushTokenController {

    private final PushTokenService pushTokenService;

    public PushTokenController(PushTokenService pushTokenService) {
        this.pushTokenService = pushTokenService;
    }

    @PutMapping("/me/push-tokens")
    @ResponseStatus(HttpStatus.CREATED)
    public PushTokenResponse register(@AuthenticationPrincipal UserPrincipal principal,
                                      @Valid @RequestBody RegisterTokenRequest request) {
        return pushTokenService.register(principal.id(), request);
    }

    @GetMapping("/me/push-tokens")
    public PushTokenListResponse list(@AuthenticationPrincipal UserPrincipal principal) {
        return pushTokenService.list(principal.id());
    }

    @DeleteMapping("/me/push-tokens")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal UserPrincipal principal,
                       @RequestParam String token) {
        pushTokenService.delete(principal.id(), token);
    }
}
