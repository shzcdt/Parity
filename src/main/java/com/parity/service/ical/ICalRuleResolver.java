package com.parity.service.ical;

import com.parity.domain.RecurrenceKind;
import com.parity.service.RruleCodec;

import java.util.UUID;

import java.time.DayOfWeek;
import java.util.EnumSet;
import java.util.Set;

/**
 * Обратный резолвер: raw-RRULE → наши типы повторений (PROJECT.md §13).
 * В отличие от RruleCodec.parse (который молча игнорирует незнакомые ключи)
 * ЗДЕСЬ незнакомый ключ = CUSTOM: молчаливая аппроксимация запрещена (§13).
 */
public final class ICalRuleResolver {

    /** Разрешённые ключи RRULE в наших 5 типах (UNTIL обрабатывается отдельно как seriesEndDate). */
    private static final Set<String> ALLOWED_KEYS = Set.of("FREQ", "INTERVAL", "BYDAY", "UNTIL");

    public record Resolved(RecurrenceKind kind, Integer intervalDays, Integer intervalWeeks,
                           Set<DayOfWeek> weekdays) {
    }

    private ICalRuleResolver() {
    }

    public static boolean isCustom(String rrule) {
        for (String part : rrule.split(";")) {
            int eq = part.indexOf('=');
            String key = (eq < 0 ? part : part.substring(0, eq)).trim();
            if (!key.isEmpty() && !ALLOWED_KEYS.contains(key)) {
                return true; // COUNT, BYSETPOS, BYMONTH, порядковые BYDAY и т.п.
            }
        }
        return false;
    }

    /** Только для правил, которые mapper отнёс к OK (иначе вернёт CUSTOM). */
    public static Resolved resolve(String rrule) {
        RruleCodec.Pattern pattern = RruleCodec.parse(rrule);
        Set<DayOfWeek> weekdays = pattern.weekdays() == null ? EnumSet.noneOf(DayOfWeek.class) : pattern.weekdays();
        return switch (pattern.freq()) {
            case "DAILY" -> pattern.interval() <= 1
                    ? new Resolved(RecurrenceKind.DAILY, null, null, null)
                    : new Resolved(RecurrenceKind.EVERY_N_DAYS, pattern.interval(), null, null);
            case "WEEKLY" -> {
                boolean workweek = !weekdays.isEmpty()
                        && weekdays.equals(EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY,
                                DayOfWeek.THURSDAY, DayOfWeek.FRIDAY));
                if (pattern.interval() <= 1 && workweek) {
                    yield new Resolved(RecurrenceKind.WEEKDAYS, null, null, null);
                }
                if (pattern.interval() > 1 && !weekdays.isEmpty()) {
                    yield new Resolved(RecurrenceKind.DAYS_EVERY_N_WEEKS, null, pattern.interval(), weekdays);
                }
                yield new Resolved(RecurrenceKind.CUSTOM, null, null, null);
            }
            default -> new Resolved(RecurrenceKind.CUSTOM, null, null, null);
        };
    }

    /** UID экспорта `event-{uuid}@parity` → uuid; иной формат → новый случайный. */
    public static UUID uidFromIcsUid(String icsUid) {
        if (icsUid == null) {
            return UUID.randomUUID();
        }
        var matcher = java.util.regex.Pattern
                .compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
                .matcher(icsUid);
        try {
            return matcher.find() ? UUID.fromString(matcher.group()) : UUID.randomUUID();
        } catch (IllegalArgumentException ex) {
            return UUID.randomUUID();
        }
    }
}
