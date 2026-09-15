package com.parity.api;

import com.parity.domain.Role;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;

public interface ScheduleDtos {

    record CreateScheduleRequest(
            @NotBlank @Size(max = 255) String title,
            @NotBlank @Size(min = 4, max = 100) String password,
            @Size(max = 255) String university,
            @Size(max = 255) String groupName,
            @NotBlank @Size(max = 64) String timezone) {
    }

    record UpdateScheduleRequest(
            @Size(max = 255) String title,
            @Size(min = 4, max = 100) String password,
            @Size(max = 255) String university,
            @Size(max = 255) String groupName,
            @Size(max = 64) String timezone) {
    }

    record ScheduleResponse(
            Long id,
            String title,
            String joinCode,
            String university,
            String groupName,
            String timezone,
            long version,
            Role currentUserRole,
            Instant createdAt) {

        public static ScheduleResponse of(com.parity.domain.Schedule schedule, Role role) {
            return new ScheduleResponse(
                    schedule.getId(),
                    schedule.getTitle(),
                    schedule.getJoinCode(),
                    schedule.getUniversity(),
                    schedule.getGroupName(),
                    schedule.getTimezone(),
                    schedule.getVersion(),
                    role,
                    schedule.getCreatedAt());
        }
    }

    record JoinRequest(
            @NotBlank String joinCode,
            @NotBlank String password) {
    }

    record MemberResponse(
            Long membershipId,
            Long userId,
            String username,
            Role role,
            Instant joinedAt) {
    }
}
