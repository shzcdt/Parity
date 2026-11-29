package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.sync.SyncService;
import jakarta.validation.Valid;

import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * POST /v1/sync — комбинированный push+pull за один round trip (§9);
 * GET /v1/sync/bootstrap — полный снапшот (первый вход, после 410).
 */
@RestController
public class SyncController {

    private final SyncService syncService;

    public SyncController(SyncService syncService) {
        this.syncService = syncService;
    }

    @PostMapping("/v1/sync")
    public SyncDtos.SyncResponse sync(@AuthenticationPrincipal UserPrincipal principal,
                                      @Valid @RequestBody SyncDtos.SyncRequest request) {
        return syncService.sync(principal.id(), request);
    }

    @GetMapping("/v1/sync/bootstrap")
    public SyncDtos.SyncResponse bootstrap(@AuthenticationPrincipal UserPrincipal principal,
                                           @RequestParam UUID deviceId) {
        return syncService.bootstrap(principal.id(), deviceId);
    }
}
