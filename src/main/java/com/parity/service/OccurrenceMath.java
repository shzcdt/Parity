package com.parity.service;

import com.parity.domain.Lesson;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

final class OccurrenceMath {

    private OccurrenceMath() {
    }

    static void requireOccurrenceDate(Lesson lesson, LocalDate date) {
        if (lesson.getRecurrenceIntervalWeeks() == null) {
            if (!date.equals(lesson.getStartDate())) {
                throw invalid(lesson);
            }
            return;
        }
        if (date.getDayOfWeek() != lesson.getStartDate().getDayOfWeek()) {
            throw invalid(lesson);
        }
        if (date.isBefore(lesson.getStartDate())) {
            throw invalid(lesson);
        }
        if (lesson.getEndDate() != null && date.isAfter(lesson.getEndDate())) {
            throw invalid(lesson);
        }
        long diffWeeks = ChronoUnit.WEEKS.between(lesson.getStartDate(), date);
        if (diffWeeks % lesson.getRecurrenceIntervalWeeks() != 0) {
            throw invalid(lesson);
        }
    }

    static boolean isOccurrenceDate(Lesson lesson, LocalDate date) {
        try {
            requireOccurrenceDate(lesson, date);
            return true;
        } catch (ApiException ex) {
            return false;
        }
    }

    /** Дата последнего вхождения перед выбранной, null если выбрано первое вхождение. */
    static LocalDate previousOccurrenceDate(Lesson lesson, LocalDate date) {
        long diffWeeks = ChronoUnit.WEEKS.between(lesson.getStartDate(), date);
        if (diffWeeks <= 0) {
            return null;
        }
        return date.minusWeeks(lesson.getRecurrenceIntervalWeeks());
    }

    private static ApiException invalid(Lesson lesson) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OCCURRENCE_DATE",
                "Дата не соответствует вхождению события");
    }
}
