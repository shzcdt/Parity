package com.parity.api;

import com.parity.domain.Event;
import com.parity.domain.RecurrenceKind;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;
import java.util.Set;

public interface EventDtos {

    record CreateEventRequest(
            @NotBlank @Size(max = 200) String title,
            @Size(max = 2000) String description,
            @Size(max = 200) String location,
            @Size(max = 20) String color,
            @NotNull Boolean allDay,
            @NotNull LocalDate startDate,
            LocalTime startTime,
            @NotNull LocalDate endDate,
            LocalTime endTime,
            @Size(max = 64) String tzId,
            @NotNull RecurrenceKind recurrenceKind,
            Integer intervalDays,
            Integer intervalWeeks,
            Set<DayOfWeek> weekdays,
            LocalDate seriesEndDate) {
    }

    record UpdateEventRequest(
            @NotNull Map<String, Object> changes) {
    }

    record EventResponse(
            Long id,
            Long scheduleId,
            String title,
            String description,
            String location,
            String color,
            boolean allDay,
            LocalDate startDate,
            LocalTime startTime,
            LocalDate endDate,
            LocalTime endTime,
            String tzId,
            String recurrenceKind,
            String rrule,
            LocalDate seriesEndDate,
            Instant createdAt) {

        public static EventResponse of(Event event) {
            return new EventResponse(
                    event.getId(),
                    event.getSchedule().getId(),
                    event.getTitle(),
                    event.getDescription(),
                    event.getLocation(),
                    event.getColor(),
                    event.isAllDay(),
                    event.getStartDate(),
                    event.getStartTime(),
                    event.getEndDate(),
                    event.getEndTime(),
                    event.getTzId(),
                    event.getRecurrenceKind().name(),
                    event.getRrule(),
                    event.getSeriesEndDate(),
                    event.getCreatedAt());
        }
    }
}
