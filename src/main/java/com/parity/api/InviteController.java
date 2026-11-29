package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.InviteService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.parity.api.InviteDtos.*;

@RestController
public class InviteController {

    private final InviteService inviteService;

    public InviteController(InviteService inviteService) {
        this.inviteService = inviteService;
    }

    @PostMapping("/schedules/{scheduleId}/invites")
    @ResponseStatus(HttpStatus.CREATED)
    public InviteResponse create(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long scheduleId,
                                 @Valid @RequestBody CreateInviteRequest request) {
        return inviteService.create(principal.id(), scheduleId, request);
    }

    @GetMapping("/schedules/{scheduleId}/invites")
    public List<InviteResponse> list(@AuthenticationPrincipal UserPrincipal principal,
                                     @PathVariable Long scheduleId) {
        return inviteService.list(principal.id(), scheduleId);
    }

    @DeleteMapping("/schedules/{scheduleId}/invites/{inviteId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@AuthenticationPrincipal UserPrincipal principal,
                       @PathVariable Long scheduleId,
                       @PathVariable Long inviteId) {
        inviteService.revoke(principal.id(), scheduleId, inviteId);
    }

    @GetMapping("/invites/info")
    public InviteInfoResponse info(@RequestParam String token) {
        return inviteService.info(token);
    }

    /** Вступление по ссылке/QR; password обязателен, если инвайт создан в режиме «код+пароль». */
    @PostMapping("/invites/{token}/accept")
    public com.parity.api.ScheduleDtos.ScheduleResponse accept(@AuthenticationPrincipal UserPrincipal principal,
                                                               @PathVariable String token,
                                                               @RequestBody(required = false) AcceptInviteRequest request) {
        String password = request != null ? request.password() : null;
        return inviteService.acceptByToken(principal.id(), token, password);
    }

    /** Вступление по коду+паролю — тот же инвайт, код = lookup-ключ. */
    @PostMapping("/schedules/join")
    public com.parity.api.ScheduleDtos.ScheduleResponse joinByCode(@AuthenticationPrincipal UserPrincipal principal,
                                                                   @Valid @RequestBody JoinByCodeRequest request) {
        return inviteService.acceptByCode(principal.id(), request);
    }
}
