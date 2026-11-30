package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.NotificationService;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import static com.parity.api.NotificationDtos.*;

@RestController
public class NotificationController {

    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @GetMapping("/me/notifications")
    public NotificationListResponse list(@AuthenticationPrincipal UserPrincipal principal,
                                         @RequestParam(defaultValue = "50") int limit) {
        return notificationService.list(principal.id(), Math.min(Math.max(limit, 1), 200));
    }

    @PostMapping("/me/notifications/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markRead(@AuthenticationPrincipal UserPrincipal principal,
                         @PathVariable Long id) {
        notificationService.markRead(principal.id(), id);
    }

    @PostMapping("/me/notifications/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void markAllRead(@AuthenticationPrincipal UserPrincipal principal) {
        notificationService.markAllRead(principal.id());
    }
}
