package com.parity.api;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/**
 * Контракт POST /v1/sync и GET /v1/sync/bootstrap (PROJECT.md §9).
 * Строки изменений несут sync-поля (uid/version/change_seq/deleted_at) —
 * deleted_at != null означает tombstone (клиент удаляет локальную копию).
 */
public interface SyncDtos {

    record SyncRequest(
            @NotNull UUID deviceId,
            @NotNull @PositiveOrZero Long pullCursor,
            UUID lastOpId,
            /** ops пуша (подфаза 2b): до 50 элементов, применяются в одной транзакции до pull. */
            List<JsonNode> ops) {
    }

    /** Результат применения одного op (заполняет push-пайплайн 2b). */
    record AppliedOp(String opId, String status, String entity, Long entityId) {
    }

    record UserRow(Long id, UUID uid, Long version, Long changeSeq, Instant deletedAt,
                   String username, boolean isAnonymous) {
    }

    record ScheduleRow(Long id, UUID uid, Long version, Long changeSeq, Instant deletedAt,
                       String kind, String name, String color, boolean guestAccessEnabled,
                       Long ownerUserId, String timezone) {
    }

    record MembershipRow(Long id, UUID uid, Long version, Long changeSeq, Instant deletedAt,
                         Long scheduleId, Long userId, String role, String status,
                         boolean notificationEnabled, Instant joinedAt, Instant leftAt) {
    }

    record EventRow(Long id, UUID uid, Long version, Long changeSeq, Instant deletedAt,
                    Long scheduleId, String title, String description, String location, String color,
                    boolean allDay, LocalDate startDate, LocalTime startTime,
                    LocalDate endDate, LocalTime endTime, String tzId,
                    String recurrenceKind, String rrule, LocalDate seriesEndDate, Long createdByUserId) {
    }

    /** NULL-поля перегрузок = наследовать от мастера (PROJECT.md §10). */
    record EventExceptionRow(Long id, UUID uid, Long version, Long changeSeq, Instant deletedAt,
                             Long eventId, LocalDate occurrenceDate, boolean cancelled,
                             String title, LocalDate startDate, LocalTime startTime,
                             LocalDate endDate, LocalTime endTime, String location, String color) {
    }

    record InviteRow(Long id, UUID uid, Long version, Long changeSeq, Instant deletedAt,
                     Long scheduleId, String code, String roleGranted, boolean hasPassword,
                     Instant expiresAt, Integer maxUses, int usedCount, Instant revokedAt,
                     Long createdByUserId) {
    }

    record SyncChanges(List<UserRow> users, List<ScheduleRow> schedules,
                       List<MembershipRow> memberships, List<EventRow> events,
                       List<EventExceptionRow> eventExceptions, List<InviteRow> invites,
                       /** Расписания, членство в которых отозвано в этом окне — клиент чистит локальные копии. */
                       List<Long> revokedScheduleIds,
                       long boundary) {
    }

    record SyncResponse(boolean bootstrap, List<AppliedOp> appliedOps, SyncChanges changes) {
    }
}
