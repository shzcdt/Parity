package com.parity.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Сущности, участвующие в клиентской синхронизации (PROJECT.md §8/§9).
 * Носители sync-колонок V21: их проставляет {@link SyncStampListener}.
 */
public interface SyncStamps {

    UUID getUid();

    void setUid(UUID uid);

    Long getChangeSeq();

    void setChangeSeq(Long changeSeq);
}
