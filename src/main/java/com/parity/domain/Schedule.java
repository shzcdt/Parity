package com.parity.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@EntityListeners(SyncStampListener.class)
@Table(name = "schedules")
public class Schedule implements SyncStamps {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ScheduleKind kind;

    @Column(nullable = false)
    private String name;

    private String color;

    /** Группы с выключенным флагом не принимают гостей. Для PERSONAL не используется. */
    @Column(name = "guest_access_enabled", nullable = false)
    private boolean guestAccessEnabled = false;

    /** Владелец личного расписания; для GROUP всегда null (владение — через membership OWNER). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_user_id")
    private User owner;

    @Column(nullable = false)
    private String timezone;

    @Version
    @Column(nullable = false)
    private Long version;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // --- sync-колонки (PROJECT.md §8/§9); version — выше, уже несёт @Version ---

    /** Клиентский UUIDv7 (sync-идентичность поверх BIGINT PK); сервер не генерирует. */
    @Column
    private UUID uid;

    /** Штамп sequence sync_change_seq в транзакции записи; null = строка ещё не участвовала в sync. */
    @Column(name = "change_seq")
    private Long changeSeq;

    /** Tombstone: null = живая строка. */
    @Column(name = "deleted_at")
    private Instant deletedAt;

    /** Последний актор изменения; null = не зафиксирован. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "updated_by")
    private User updatedBy;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public ScheduleKind getKind() {
        return kind;
    }

    public void setKind(ScheduleKind kind) {
        this.kind = kind;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getColor() {
        return color;
    }

    public void setColor(String color) {
        this.color = color;
    }

    public boolean isGuestAccessEnabled() {
        return guestAccessEnabled;
    }

    public void setGuestAccessEnabled(boolean guestAccessEnabled) {
        this.guestAccessEnabled = guestAccessEnabled;
    }

    public User getOwner() {
        return owner;
    }

    public void setOwner(User owner) {
        this.owner = owner;
    }

    public String getTimezone() {
        return timezone;
    }

    public void setTimezone(String timezone) {
        this.timezone = timezone;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public UUID getUid() {
        return uid;
    }

    public void setUid(UUID uid) {
        this.uid = uid;
    }

    public Long getChangeSeq() {
        return changeSeq;
    }

    public void setChangeSeq(Long changeSeq) {
        this.changeSeq = changeSeq;
    }

    public Instant getDeletedAt() {
        return deletedAt;
    }

    public void setDeletedAt(Instant deletedAt) {
        this.deletedAt = deletedAt;
    }

    public User getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(User updatedBy) {
        this.updatedBy = updatedBy;
    }
}
