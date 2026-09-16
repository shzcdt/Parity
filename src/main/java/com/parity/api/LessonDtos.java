package com.parity.api;

import com.parity.domain.LessonType;
import com.parity.domain.OccurrenceStatus;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;

public interface LessonDtos {

    enum Duration {
        SINGLE, EIGHT_WEEKS, SIXTEEN_WEEKS, INFINITE
    }

    enum EditScope {
        THIS_OCCURRENCE, THIS_AND_FUTURE
    }

    record CreateLessonRequest(
            @NotBlank String subject,
            @NotNull LessonType type,
            @NotNull LocalDate startDate,
            LocalDate endDate,
            @NotNull LocalTime startTime,
            @NotNull LocalTime endTime,
            @NotBlank String room,
            String building,
            @Positive Integer recurrenceIntervalWeeks,
            Duration duration) {
    }

    record UpdateLessonRequest(
            String subject,
            LessonType type,
            LocalTime startTime,
            LocalTime endTime,
            String room,
            String building,
            @Positive Integer recurrenceIntervalWeeks,
            LocalDate endDate) {
    }

    record LessonResponse(
            Long id,
            Long scheduleId,
            String subject,
            LessonType type,
            LocalDate startDate,
            LocalDate endDate,
            LocalTime startTime,
            LocalTime endTime,
            String room,
            String building,
            Integer recurrenceIntervalWeeks,
            Long version) {
    }

    record OccurrenceResponse(
            Long lessonId,
            LocalDate occurrenceDate,
            LocalDate actualDate,
            String subject,
            LessonType type,
            LocalTime startTime,
            LocalTime endTime,
            String room,
            String building,
            OccurrenceStatus status,
            List<String> changedFields) {
    }

    record EditRequest(
            @NotNull EditScope scope,
            Map<String, Object> changes,
            String reason,
            @JsonProperty("notify") Boolean notifyFlag) {
    }

    record TruncateRequest(
            @NotNull LocalDate fromOccurrenceDate,
            @JsonProperty("notify") Boolean notifyFlag) {
    }

    record CancelRequest(String reason, @JsonProperty("notify") Boolean notifyFlag) {
    }

    record EditResponse(
            String operation,
            Long oldLessonId,
            Long newLessonId,
            Long scheduleVersion,
            OccurrenceResponse occurrence) {
    }
}
