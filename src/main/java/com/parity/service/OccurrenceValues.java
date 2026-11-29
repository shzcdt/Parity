package com.parity.service;

import com.parity.domain.Event;
import com.parity.domain.EventException;
import com.parity.domain.OccurrenceStatus;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Эффективные значения одного экземпляра серии: наследование NULL-полей исключения от мастера.
 * Используется и для сборки ответа occurrence, и для валидации при правке исключения.
 */
public final class OccurrenceValues {

    public static final String FIELD_TITLE = "TITLE";
    public static final String FIELD_START = "START";
    public static final String FIELD_END = "END";
    public static final String FIELD_LOCATION = "LOCATION";
    public static final String FIELD_COLOR = "COLOR";

    public final String title;
    public final LocalDate startDate;
    public final LocalTime startTime;
    public final LocalDate endDate;
    public final LocalTime endTime;
    public final String location;
    public final String color;
    public final OccurrenceStatus status;
    public final List<String> changedFields;

    private OccurrenceValues(String title, LocalDate startDate, LocalTime startTime,
                              LocalDate endDate, LocalTime endTime, String location, String color,
                              OccurrenceStatus status, List<String> changedFields) {
        this.title = title;
        this.startDate = startDate;
        this.startTime = startTime;
        this.endDate = endDate;
        this.endTime = endTime;
        this.location = location;
        this.color = color;
        this.status = status;
        this.changedFields = changedFields;
    }

    public static OccurrenceValues of(Event event, LocalDate occurrenceDate, EventException exception) {
        if (exception == null) {
            return normal(event, occurrenceDate);
        }
        if (exception.isCancelled()) {
            return new OccurrenceValues(
                    event.getTitle(),
                    exception.getStartDate() != null ? exception.getStartDate() : occurrenceDate,
                    orElse(exception.getStartTime(), event.getStartTime()),
                    exception.getEndDate() != null ? exception.getEndDate() : inheritedEndDate(event, occurrenceDate),
                    orElse(exception.getEndTime(), event.getEndTime()),
                    exception.getLocation() != null ? exception.getLocation() : event.getLocation(),
                    exception.getColor() != null ? exception.getColor() : event.getColor(),
                    OccurrenceStatus.CANCELLED,
                    List.of());
        }
        LocalDate startDate = exception.getStartDate() != null ? exception.getStartDate() : occurrenceDate;
        List<String> changed = new ArrayList<>();
        if (isOverridden(exception.getTitle(), event.getTitle())) {
            changed.add(FIELD_TITLE);
        }
        if (!startDate.equals(occurrenceDate) || isOverridden(exception.getStartTime(), event.getStartTime())) {
            changed.add(FIELD_START);
        }
        LocalDate endDate = exception.getEndDate() != null
                ? exception.getEndDate()
                : inheritedEndDate(event, startDate);
        if (!endDate.equals(inheritedEndDate(event, occurrenceDate))
                || isOverridden(exception.getEndTime(), event.getEndTime())) {
            changed.add(FIELD_END);
        }
        if (isOverridden(exception.getLocation(), event.getLocation())) {
            changed.add(FIELD_LOCATION);
        }
        if (isOverridden(exception.getColor(), event.getColor())) {
            changed.add(FIELD_COLOR);
        }
        boolean moved = !startDate.equals(occurrenceDate);
        OccurrenceStatus status = changed.isEmpty() ? OccurrenceStatus.NORMAL
                : moved ? OccurrenceStatus.MOVED
                : OccurrenceStatus.MODIFIED;
        return new OccurrenceValues(
                exception.getTitle() != null ? exception.getTitle() : event.getTitle(),
                startDate,
                orElse(exception.getStartTime(), event.getStartTime()),
                endDate,
                orElse(exception.getEndTime(), event.getEndTime()),
                exception.getLocation() != null ? exception.getLocation() : event.getLocation(),
                exception.getColor() != null ? exception.getColor() : event.getColor(),
                status,
                List.copyOf(changed));
    }

    /** Совпадает ли исключение с мастером настолько, что строку можно удалить (status → NORMAL). */
    public static boolean redundant(Event event, EventException exception) {
        if (exception.isCancelled()) {
            return false;
        }
        // NULL-поля = «наследовать от мастера», т.е. совпадение; сравниваем только явные override-ы
        return matchesMaster(exception.getTitle(), event.getTitle())
                && exception.getStartDate() == null
                && matchesMaster(exception.getStartTime(), event.getStartTime())
                && exception.getEndDate() == null
                && matchesMaster(exception.getEndTime(), event.getEndTime())
                && matchesMaster(exception.getLocation(), event.getLocation())
                && matchesMaster(exception.getColor(), event.getColor());
    }

    /** Поле переопределено и отличается от мастера. */
    private static boolean isOverridden(String override, String inherited) {
        return override != null && !override.equals(inherited);
    }

    private static boolean isOverridden(LocalTime override, LocalTime inherited) {
        return override != null && !override.equals(inherited);
    }

    /** Явное значение совпадает с мастером (NULL = наследование = совпадение). */
    private static boolean matchesMaster(String override, String inherited) {
        return override == null || override.equals(inherited);
    }

    private static boolean matchesMaster(LocalTime override, LocalTime inherited) {
        return override == null || override.equals(inherited);
    }

    private static OccurrenceValues normal(Event event, LocalDate occurrenceDate) {
        return new OccurrenceValues(
                event.getTitle(),
                occurrenceDate,
                event.getStartTime(),
                inheritedEndDate(event, occurrenceDate),
                event.getEndTime(),
                event.getLocation(),
                event.getColor(),
                OccurrenceStatus.NORMAL,
                List.of());
    }

    /**
     * end_date мастера — это конец ПЕРВОГО экземпляра; для остальных экземпляров
     * конец наследуется со сдвигом (durationDays), чтобы многочасовые/многодневные
     * события корректно повторялись.
     */
    private static LocalDate inheritedEndDate(Event event, LocalDate startDate) {
        long durationDays = ChronoUnit.DAYS.between(event.getStartDate(), event.getEndDate());
        return startDate.plusDays(durationDays);
    }

    private static LocalTime orElse(LocalTime override, LocalTime inherited) {
        return override != null ? override : inherited;
    }
}
