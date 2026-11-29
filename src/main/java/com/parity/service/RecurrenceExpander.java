package com.parity.service;

import com.parity.domain.Event;
import com.parity.domain.RecurrenceKind;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Разворот серий в даты экземпляров. Чистые функции, без БД и Spring.
 *
 * Сетка WEEKLY-правил с INTERVAL=N (в т.ч. чёт/нечёт при N=2) якорится к ISO-неделе,
 * содержащей start_date мастера: start_date — гарантированный экземпляр
 * (проверяется при создании), поэтому разрез серии в любой экземпляр сохраняет сетку.
 */
public final class RecurrenceExpander {

    private RecurrenceExpander() {
    }

    /** Является ли дата экземпляром серии (без учёта исключений). */
    public static boolean matches(Event event, LocalDate date) {
        if (event.getRecurrenceKind() == RecurrenceKind.NONE) {
            return date.equals(event.getStartDate());
        }
        if (date.isBefore(event.getStartDate())) {
            return false;
        }
        if (event.getSeriesEndDate() != null && date.isAfter(event.getSeriesEndDate())) {
            return false;
        }
        RruleCodec.Pattern pattern = RruleCodec.parse(event.getRrule());
        if ("DAILY".equals(pattern.freq())) {
            long days = ChronoUnit.DAYS.between(event.getStartDate(), date);
            return days % pattern.interval() == 0;
        }
        if (!pattern.weekdays().contains(date.getDayOfWeek())) {
            return false;
        }
        long weeks = ChronoUnit.WEEKS.between(weekStart(event.getStartDate()), weekStart(date));
        return weeks % pattern.interval() == 0;
    }

    /**
     * Даты экземпляров серии в диапазоне [from, to] с прямым прыжком к началу диапазона
     * (без итерирования всей истории серии). Для NONE возвращает start_date, если он в диапазоне.
     */
    public static List<LocalDate> expand(Event event, LocalDate from, LocalDate to) {
        List<LocalDate> result = new ArrayList<>();
        if (to.isBefore(from)) {
            return result;
        }
        if (event.getRecurrenceKind() == RecurrenceKind.NONE) {
            if (!from.isAfter(event.getStartDate()) && !to.isBefore(event.getStartDate())) {
                result.add(event.getStartDate());
            }
            return result;
        }
        LocalDate last = to;
        if (event.getSeriesEndDate() != null && event.getSeriesEndDate().isBefore(last)) {
            last = event.getSeriesEndDate();
        }
        if (last.isBefore(from)) {
            return result;
        }
        RruleCodec.Pattern pattern = RruleCodec.parse(event.getRrule());
        if ("DAILY".equals(pattern.freq())) {
            long offset = ChronoUnit.DAYS.between(event.getStartDate(), from);
            long step = Math.max(0, ceilDiv(offset, pattern.interval())) * pattern.interval();
            for (LocalDate date = event.getStartDate().plusDays(step);
                 !date.isAfter(last);
                 date = date.plusDays(pattern.interval())) {
                result.add(date);
            }
            return result;
        }
        LocalDate anchorWeek = weekStart(event.getStartDate());
        long offset = ChronoUnit.WEEKS.between(anchorWeek, weekStart(from));
        long step = Math.max(0, ceilDiv(offset, pattern.interval())) * pattern.interval();
        for (LocalDate week = anchorWeek.plusWeeks(step);
             !week.isAfter(last);
             week = week.plusWeeks(pattern.interval())) {
            for (DayOfWeek day : RruleCodec.ordered(pattern.weekdays())) {
                LocalDate date = week.with(day);
                if (!date.isBefore(event.getStartDate()) && !date.isBefore(from) && !date.isAfter(last)) {
                    result.add(date);
                }
            }
        }
        return result;
    }

    private static LocalDate weekStart(LocalDate date) {
        return date.with(DayOfWeek.MONDAY);
    }

    private static long ceilDiv(long value, long divisor) {
        return (value + divisor - 1) / divisor;
    }
}
