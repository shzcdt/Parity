package com.parity.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

/**
 * Курсор синхронизации устройства (PROJECT.md §9): не синхронизируется сама,
 * устройство-local состояние на сервере.
 */
@Entity
@Table(name = "sync_state")
public class SyncState {

    @Id
    @Column(name = "device_id")
    private UUID deviceId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "last_op_id")
    private UUID lastOpId;

    @Column(name = "pull_cursor", nullable = false)
    private long pullCursor;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public SyncState() {
    }

    public SyncState(UUID deviceId, User user) {
        this.deviceId = deviceId;
        this.user = user;
    }

    public UUID getDeviceId() {
        return deviceId;
    }

    public User getUser() {
        return user;
    }

    public UUID getLastOpId() {
        return lastOpId;
    }

    public void setLastOpId(UUID lastOpId) {
        this.lastOpId = lastOpId;
    }

    public long getPullCursor() {
        return pullCursor;
    }

    public void setPullCursor(long pullCursor) {
        this.pullCursor = pullCursor;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
