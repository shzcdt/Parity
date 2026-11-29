package com.parity.api;

import com.parity.domain.Role;
import com.parity.domain.ScheduleKind;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;

public interface ScheduleDtos {

    record CreateScheduleRequest(
            @NotBlank @Size(max = 255) String name,
            @NotNull ScheduleKind kind,
            @Size(max = 20) String color,
            @Size(max = 64) String timezone,
            Boolean guestAccessEnabled) {
    }

    /** kind != null означает перевод личное ↔ групповое. */
    record UpdateScheduleRequest(
            @Size(max = 255) String name,
            @Size(max = 20) String color,
            @Size(max = 64) String timezone,
            Boolean guestAccessEnabled,
            ScheduleKind kind) {
    }

    /** currentUserRole: для личного расписания владельцу отдаётся OWNER, для гостя без членства — null. */
    record ScheduleResponse(
            Long id,
            ScheduleKind kind,
            String name,
            String color,
            boolean guestAccessEnabled,
            String timezone,
            long version,
            Role currentUserRole,
            Instant createdAt) {

        public static ScheduleResponse of(com.parity.domain.Schedule schedule, Role role) {
            return new ScheduleResponse(
                    schedule.getId(),
                    schedule.getKind(),
                    schedule.getName(),
                    schedule.getColor(),
                    schedule.isGuestAccessEnabled(),
                    schedule.getTimezone(),
                    schedule.getVersion(),
                    role,
                    schedule.getCreatedAt());
        }
    }

    record TransferOwnershipRequest(
            @NotNull Long targetMembershipId) {
    }

    record MemberResponse(
            Long membershipId,
            Long userId,
            String username,
            Role role,
            Instant joinedAt) {
    }
}
