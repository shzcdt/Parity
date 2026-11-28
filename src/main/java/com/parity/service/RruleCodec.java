package com.parity.service;

import com.parity.domain.RecurrenceKind;

import java.time.DayOfWeek;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Сборка/разбор строк RRULE (RFC 5545) для наших структурных типов повторений.
 * Строка — каноническое хранилище паттерна (без DTSTART; якорь — start_date мастера).
 * CUSTOM-правила (из импорта, фаза 5) сюда не попадают: структурно их не разбираем.
 */
public final class RruleCodec {

    public record Pattern(String freq, int interval, Set<DayOfWeek> weekdays) {
    }

    private static final Map<DayOfWeek, String> TO_ICAL = new EnumMap<>(DayOfWeek.class);
    private static final Map<String, DayOfWeek> FROM_ICAL = new HashMap<>();

    static {
        String[] ical = {"MO", "TU", "WE", "TH", "FR", "SA", "SU"};
        DayOfWeek[] days = DayOfWeek.values();
        for (int i = 0; i < ical.length; i++) {
            TO_ICAL.put(days[i], ical[i]);
            FROM_ICAL.put(ical[i], days[i]);
        }
    }

    private RruleCodec() {
    }

    public static String build(RecurrenceKind kind, Integer intervalDays, Integer intervalWeeks, Set<DayOfWeek> weekdays) {
        return switch (kind) {
            case DAILY -> "FREQ=DAILY";
            case WEEKDAYS -> "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR";
            case EVERY_N_DAYS -> "FREQ=DAILY;INTERVAL=" + positive(intervalDays, "intervalDays");
            case DAYS_EVERY_N_WEEKS -> "FREQ=WEEKLY;INTERVAL=" + positive(intervalWeeks, "intervalWeeks")
                    + ";BYDAY=" + byday(requireNonEmpty(weekdays, "weekdays"));
            default -> throw new IllegalArgumentException("Не поддерживается для сборки: " + kind);
        };
    }

    public static Pattern parse(String rrule) {
        String freq = null;
        int interval = 1;
        Set<DayOfWeek> weekdays = EnumSet.noneOf(DayOfWeek.class);
        for (String part : rrule.split(";")) {
            int eq = part.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            switch (key) {
                case "FREQ" -> freq = value;
                case "INTERVAL" -> interval = Integer.parseInt(value);
                case "BYDAY" -> {
                    for (String token : value.split(",")) {
                        DayOfWeek day = FROM_ICAL.get(token.trim());
                        if (day != null) {
                            weekdays.add(day);
                        }
                    }
                }
                default -> {
                }
            }
        }
        if (freq == null) {
            throw new IllegalArgumentException("Некорректный RRULE: " + rrule);
        }
        return new Pattern(freq, interval, weekdays);
    }

    /** Дни недели в ISO-порядке (MO, TU, ...), как их генерирует expand. */
    public static Set<DayOfWeek> ordered(Set<DayOfWeek> weekdays) {
        Set<DayOfWeek> ordered = new LinkedHashSet<>();
        for (DayOfWeek day : DayOfWeek.values()) {
            if (weekdays.contains(day)) {
                ordered.add(day);
            }
        }
        return ordered;
    }

    public static Set<DayOfWeek> allWeekdays() {
        return EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                DayOfWeek.THURSDAY, DayOfWeek.FRIDAY);
    }

    private static String byday(Set<DayOfWeek> weekdays) {
        StringBuilder builder = new StringBuilder();
        for (DayOfWeek day : ordered(weekdays)) {
            if (!builder.isEmpty()) {
                builder.append(',');
            }
            builder.append(TO_ICAL.get(day));
        }
        return builder.toString();
    }

    private static int positive(Integer value, String field) {
        if (value == null || value < 1) {
            throw new IllegalArgumentException("Некорректное значение " + field + ": " + value);
        }
        return value;
    }

    private static Set<DayOfWeek> requireNonEmpty(Set<DayOfWeek> weekdays, String field) {
        if (weekdays == null || weekdays.isEmpty()) {
            throw new IllegalArgumentException("Пустое значение " + field);
        }
        return weekdays;
    }
}
