package com.parity.domain;

import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@EntityListeners(SyncStampListener.class)
@Table(name = "invites")
public class Invite implements SyncStamps {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "schedule_id", nullable = false)
    private Schedule schedule;

    @Column(name = "token_hash", nullable = false, unique = true)
    private String tokenHash;

    /** Короткий человекочитаемый код (lookup-ключ в режиме «код+пароль»); null для link-only инвайтов. */
    @Column(unique = true)
    private String code;

    /** Роль, выдаваемая при вступлении; OWNER инвайтом не выдаётся. */
    @Enumerated(EnumType.STRING)
    @Column(name = "role_granted", nullable = false)
    private Role roleGranted = Role.MEMBER;

    /** Пароль в режиме «код+пароль»; null = вход без пароля. */
    @Column(name = "password_hash")
    private String passwordHash;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "max_uses")
    private Integer maxUses;

    @Column(name = "used_count", nullable = false)
    private int usedCount = 0;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "created_by", nullable = false)
    private User createdBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // --- sync-колонки (PROJECT.md §8/§9) ---

    /** Optimistic lock; она же sync-версия (растёт при каждой записи). */
    @Version
    @Column(nullable = false)
    private Long version = 0L;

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

    public Schedule getSchedule() {
        return schedule;
    }

    public void setSchedule(Schedule schedule) {
        this.schedule = schedule;
    }

    public String getTokenHash() {
        return tokenHash;
    }

    public String getCode() {
        return code;
    }

    public void setCode(String code) {
        this.code = code;
    }

    public Role getRoleGranted() {
        return roleGranted;
    }

    public void setRoleGranted(Role roleGranted) {
        this.roleGranted = roleGranted;
    }

    public String getPasswordHash() {
        return passwordHash;
    }

    public void setPasswordHash(String passwordHash) {
        this.passwordHash = passwordHash;
    }

    public void setTokenHash(String tokenHash) {
        this.tokenHash = tokenHash;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Instant expiresAt) {
        this.expiresAt = expiresAt;
    }

    public Integer getMaxUses() {
        return maxUses;
    }

    public void setMaxUses(Integer maxUses) {
        this.maxUses = maxUses;
    }

    public int getUsedCount() {
        return usedCount;
    }

    public void setUsedCount(int usedCount) {
        this.usedCount = usedCount;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public void setRevokedAt(Instant revokedAt) {
        this.revokedAt = revokedAt;
    }

    public User getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(User createdBy) {
        this.createdBy = createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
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
