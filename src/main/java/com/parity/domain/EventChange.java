package com.parity.domain;

import tools.jackson.databind.JsonNode;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;

import java.time.Instant;

@Entity
@Table(name = "event_change")
public class EventChange {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "schedule_id", nullable = false)
    private Schedule schedule;

    // NULL: событие могли удалить — изменение сохраняется, ссылка обнуляется (ON DELETE SET NULL)
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "event_id")
    private Event event;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "actor_id", nullable = false)
    private User actor;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private NotificationAction action;

    // {"поле": {"old": ..., "new": ...}}
    @JdbcTypeCode(org.hibernate.type.SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private JsonNode diff;

    @Column(name = "edit_batch_id")
    private java.util.UUID editBatchId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** NULL = дайджест-воркер ещё не разослал изменение (V23). */
    @Column(name = "processed_at")
    private Instant processedAt;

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

    public Event getEvent() {
        return event;
    }

    public void setEvent(Event event) {
        this.event = event;
    }

    public User getActor() {
        return actor;
    }

    public void setActor(User actor) {
        this.actor = actor;
    }

    public NotificationAction getAction() {
        return action;
    }

    public void setAction(NotificationAction action) {
        this.action = action;
    }

    public JsonNode getDiff() {
        return diff;
    }

    public void setDiff(JsonNode diff) {
        this.diff = diff;
    }

    public java.util.UUID getEditBatchId() {
        return editBatchId;
    }

    public void setEditBatchId(java.util.UUID editBatchId) {
        this.editBatchId = editBatchId;
    }

    public Instant getProcessedAt() {
        return processedAt;
    }

    public void setProcessedAt(Instant processedAt) {
        this.processedAt = processedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }
}
