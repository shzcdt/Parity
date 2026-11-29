package com.parity.service.sync;

import com.parity.api.SyncDtos.AppliedOp;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.UUID;

/**
 * Push-половина /v1/sync (PROJECT.md §9). РЕАЛИЗУЕТСЯ В ПОДФАЗЕ 2b.
 *
 * Контракт для 2b (не менять сигнатуру):
 * <ul>
 *   <li>выполняется в СВОЕЙ транзакции (до pull); сериализация — pg_advisory_xact_lock
 *       (один lock на весь батч), порядок change_seq = порядок коммитов;</li>
 *   <li>ops: пачка ≤50 json-операций {opId, entity, opType(CREATE|UPDATE|DELETE),
 *       uid, baseVersion, changedFields/preimage};</li>
 *   <li>идемпотентность: повтор opId = skipped; CREATE с существующим uid = applied
 *       (возврат канонической строки); DELETE несуществующего = skipped;</li>
 *   <li>конфликты: события — per-field merge (коллизия поля → серверный порядок
 *       коммитов), расписания — LWW, tombstone сильнее edit;</li>
 *   <li>каждая запись: change_seq = nextval('sync_change_seq'), version++ (Hibernate
 *       @Version делает это сам); updatedBy = текущий пользователь;</li>
 *   <li>адресация строк — по uid (SyncStamps), НЕ по внутреннему BIGINT id.</li>
 * </ul>
 */
@Service
public class SyncPushService {

    @Transactional
    public List<AppliedOp> push(Long userId, UUID deviceId, List<JsonNode> ops) {
        // Заготовка координатора (2c); реализация — подфаза 2b.
        return List.of();
    }
}
