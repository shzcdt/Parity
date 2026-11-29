package com.parity.service.sync;

import com.parity.api.SyncDtos.AppliedOp;
import com.parity.api.SyncDtos.SyncRequest;
import com.parity.api.SyncDtos.SyncResponse;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Оркестратор комбинированного sync (PROJECT.md §9): push коммитится СВОЕЙ транзакцией,
 * pull считается ПОСЛЕ коммита push (свежий boundary уже включает push-записи).
 * Бин-границы обязательны: внутренний вызов внутри одного бина ушёл бы мимо прокси
 * и потерял изоляцию REPEATABLE READ.
 */
@Service
public class SyncService {

    private final SyncPushService pushService;
    private final SyncPullService pullService;

    public SyncService(SyncPushService pushService, SyncPullService pullService) {
        this.pushService = pushService;
        this.pullService = pullService;
    }

    public SyncResponse sync(Long userId, SyncRequest request) {
        List<AppliedOp> appliedOps = pushService.push(userId, request.deviceId(),
                request.ops() == null ? List.of() : request.ops());
        SyncResponse pull = pullService.pull(userId, request);
        return new SyncResponse(pull.bootstrap(), appliedOps, pull.changes());
    }

    public SyncResponse bootstrap(Long userId, UUID deviceId) {
        return pullService.bootstrap(userId, deviceId);
    }
}
