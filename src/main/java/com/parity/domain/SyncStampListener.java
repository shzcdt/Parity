package com.parity.domain;

import jakarta.persistence.PrePersist;

import java.util.UUID;
import jakarta.persistence.PreUpdate;

/**
 * Проставляет sync-штампы на записях синхронизируемых сущностей:
 * <ul>
 *   <li>uid — клиентский UUIDv7; сервер генерирует только если клиент его не передал
 *       (серверные сущности тоже обязаны иметь sync-идентичность);</li>
 *   <li>change_seq — nextval из sequence в той же транзакции записи; на UPDATE
 *       перезаписывается всегда (любая запись = новое изменение для pull).</li>
 * </ul>
 * updated_by здесь НЕ проставляется (нужен актор из SecurityContext — решается
 * на уровне сервисов, см. Фазу 4 event_change).
 *
 * Hibernate инстанциирует listener сам (не Spring-бин), поэтому sequence
 * доступен через статический {@link SyncSequenceHolder}.
 */
public class SyncStampListener {

    @PrePersist
    public void onPersist(Object entity) {
        if (entity instanceof SyncStamps s) {
            if (s.getUid() == null) {
                s.setUid(UUID.randomUUID());
            }
            if (s.getChangeSeq() == null) {
                s.setChangeSeq(SyncSequenceHolder.next());
            }
        }
    }

    @PreUpdate
    public void onUpdate(Object entity) {
        if (entity instanceof SyncStamps s) {
            s.setChangeSeq(SyncSequenceHolder.next());
        }
    }
}
