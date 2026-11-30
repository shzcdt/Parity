package com.parity.service.ical;

import net.fortuna.ical4j.data.CalendarBuilder;
import net.fortuna.ical4j.data.CalendarParserFactory;
import net.fortuna.ical4j.data.ContentHandlerContext;
import net.fortuna.ical4j.model.Calendar;
import net.fortuna.ical4j.model.Component;
import net.fortuna.ical4j.model.Property;
import net.fortuna.ical4j.model.TimeZone;
import net.fortuna.ical4j.model.TimeZoneRegistry;
import net.fortuna.ical4j.model.TimeZoneRegistryFactory;
import net.fortuna.ical4j.model.component.VEvent;

import java.io.StringReader;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Парсинг и маппинг iCal-импорта (RFC 5545) в POJO-результаты — подфаза 5b.
 *
 * Чистые функции без Spring/БД: текст .ics → ImportPreview (группировка по UID,
 * TZID-резолюция, классификация OK/CUSTOM/SKIPPED по PROJECT.md §13).
 * Интеграция с REST (validate → preview → confirm) — подфаза 5c.
 */
public final class ICalImportMapper {

    public enum Status { OK, CUSTOM, SKIPPED }

    /**
     * Мастер — все поля события. Модификация (RECURRENCE-ID) — не заданные поля null
     * (наследование на уровне EventException), recurrenceId/recurrenceTime обязательны.
     */
    public record ParsedEvent(String uid, String summary, String description, String location,
                              boolean allDay, LocalDate startDate, LocalTime startTime,
                              LocalDate endDate, LocalTime endTime, String tzId,
                              String rrule, LocalDate seriesEndDate, boolean cancelled,
                              LocalDate recurrenceId, LocalTime recurrenceTime, boolean hasRecurrenceId) {
    }

    public record ParsedCalendar(List<ParsedEvent> events, List<String> warnings) {
    }

    public record EventReport(ParsedEvent parsed, Status status, String reason) {
    }

    public record ImportPreview(int okCount, int customCount, int skippedCount,
                                List<EventReport> reports, List<String> warnings) {
    }

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter DATE_TIME_FMT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
    private static final Pattern UNTIL_PATTERN =
            Pattern.compile("UNTIL=(\\d{8})(?:T(\\d{6})Z?)?", Pattern.CASE_INSENSITIVE);

    private ICalImportMapper() {
    }

    // --- public entry points ---

    /** Полный разбор файла: парсинг → группировка по UID → классификация. */
    public static ImportPreview preview(String body, ZoneId defaultZone) {
        ParsedCalendar parsed = parse(body, defaultZone);
        // Мастера — без recurrenceId; модификации уже сгруппированы в masters при parse.
        List<EventReport> reports = new ArrayList<>();
        int ok = 0;
        int custom = 0;
        int skipped = 0;
        for (ParsedEvent event : parsed.events()) {
            Status status;
            String reason = null;
            if (event.startDate() == null) {
                status = Status.SKIPPED;
                reason = "VEVENT без DTSTART";
            } else if (event.summary() == null || event.summary().isBlank()) {
                status = Status.SKIPPED;
                reason = "VEVENT без SUMMARY";
            } else if (event.hasRecurrenceId()) {
                status = Status.OK;
            } else {
                Verdict classif = classify(event.rrule());
                status = classif.status;
                reason = classif.reason;
            }
            switch (status) {
                case OK -> ok++;
                case CUSTOM -> custom++;
                case SKIPPED -> skipped++;
            }
            reports.add(new EventReport(event, status, reason));
        }
        return new ImportPreview(ok, custom, skipped, List.copyOf(reports), parsed.warnings());
    }

    /** Парсинг + группировка по UID без классификации. */
    public static ParsedCalendar parse(String body, ZoneId defaultZone) {
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("Пустое тело iCal-файла");
        }
        Calendar calendar;
        List<String> warnings = new ArrayList<>();
        try {
            // TZID-параметры санируются ДО ical4j: его статический глобальный реестр
            // (TimeZoneRegistry.getGlobalZoneId) падает на неизвестных/префиксованных
            // TZID, и это нельзя перехватить через TimeZoneRegistry — TemporalAdapter
            // кэширует исходный TzId-инстанс. Невалидные свойства пропускаются
            // (станут SKIPPED-отчётами, не fail-fast).
            String sanitized = sanitizeTzParams(body, defaultZone, warnings);
            ContentHandlerContext context = new ContentHandlerContext().withSupressInvalidProperties(true);
            calendar = new CalendarBuilder(CalendarParserFactory.getInstance().get(),
                    context, lenientRegistry(defaultZone)).build(new StringReader(sanitized));
        } catch (Exception e) {
            throw new IllegalArgumentException("Не удалось разобрать iCal-файл: " + e.getMessage(), e);
        }
        if (calendar == null || calendar.getComponents() == null) {
            throw new IllegalArgumentException("Файл не содержит VCALENDAR");
        }

        ZoneId calendarZone = calendarZone(calendar, defaultZone, warnings);

        // Группировка по UID: мастер + модификации в порядке появления.
        Map<String, Master> masters = new LinkedHashMap<>();
        int synthetic = 0;
        for (Component component : calendar.getComponents()) {
            if (!(component instanceof VEvent vevent)) {
                continue;
            }
            String uid = propertyValue(vevent, Property.UID);
            if (uid == null || uid.isBlank()) {
                synthetic++;
                uid = "imported-" + synthetic + "@parity";
                warnings.add("VEVENT без UID получил синтетический uid " + uid);
            }
            Master master = masters.computeIfAbsent(uid, u -> new Master());
            try {
                ParsedEvent parsedEvent = mapEvent(vevent, uid, calendarZone, warnings);
                if (parsedEvent == null) {
                    continue;
                }
                if (parsedEvent.hasRecurrenceId()) {
                    master.overrides.add(parsedEvent);
                } else if (master.master == null) {
                    master.master = parsedEvent;
                } else {
                    warnings.add("Повторный мастер с UID " + uid + " пропущен");
                }
            } catch (IllegalArgumentException e) {
                // Невалидные даты и прочие per-event проблемы — SKIPPED-отчёт, не fail-fast.
                // Плейсхолдер попадёт в отчёт, точная причина — в warnings.
                master.skippedEvents.add(new ParsedEvent(uid, null, null, null, false,
                        null, null, null, null, null, null, null, false,
                        null, null, false));
                String reason = "UID " + uid + ": " + e.getMessage();
                master.skippedReasons.add(reason);
                warnings.add(reason);
            }
        }

        List<ParsedEvent> events = new ArrayList<>();
        for (Map.Entry<String, Master> entry : masters.entrySet()) {
            Master master = entry.getValue();
            if (master.master != null) {
                events.add(master.master);
            } else if (!master.overrides.isEmpty() || !master.skippedReasons.isEmpty()) {
                // Серия без мастера: модификации без базы — предупреждение, пропускаем группу.
                warnings.add("UID " + entry.getKey() + ": нет мастер-VEVENT, модификации пропущены");
            }
            events.addAll(master.overrides);
            events.addAll(master.skippedEvents);
        }
        return new ParsedCalendar(List.copyOf(events), List.copyOf(warnings));
    }

    // --- event mapping ---

    /** null → VEVENT нельзя смапить как событие (нет DTSTART). */
    private static ParsedEvent mapEvent(VEvent vevent, String uid, ZoneId calendarZone,
                                        List<String> warnings) {
        Property dtStartRaw = vevent.getProperty(Property.DTSTART).orElse(null);
        if (dtStartRaw == null) {
            throw new IllegalArgumentException("VEVENT без DTSTART");
        }
        // TZID читаем как сырую строку и удаляем из свойства: DateProperty.getValue()
        // в ical4j 4.x резолвит зону через статический глобальный реестр и падает
        // на неизвестных/префиксованных TZID; наша резолюция — своя (§13).
        String tzParam = rawTzParam(dtStartRaw);
        Property dtStart = stripTzIdParam(dtStartRaw);
        boolean allDay = isAllDay(dtStart);
        LocalDateTime start = parseDateTime(dtStart, allDay);
        if (start == null) {
            throw new IllegalArgumentException("Невалидный DTSTART: " + dtStart.getValue());
        }
        String tzId = resolveTzId(dtStart, tzParam, calendarZone, warnings);

        LocalDateTime end = parseEnd(vevent, allDay, calendarZone, warnings, start);
        LocalDate endDate = end.toLocalDate();
        LocalTime endTime = allDay ? null : end.toLocalTime();
        if (allDay && endDate.equals(start.toLocalDate())) {
            // Один день: endDate = startDate (наша семантика), endTime не хранится.
            endTime = null;
        }

        String rrule = propertyValue(vevent, Property.RRULE);
        LocalDate seriesEndDate = rrule == null ? null : untilDate(rrule);

        Property recurrenceIdRaw = vevent.getProperty(Property.RECURRENCE_ID).orElse(null);
        LocalDate recurrenceDate = null;
        LocalTime recurrenceTime = null;
        boolean hasRecurrenceId = recurrenceIdRaw != null;
        if (hasRecurrenceId) {
            Property recurrenceId = stripTzIdParam(recurrenceIdRaw);
            boolean ridAllDay = isAllDay(recurrenceId);
            LocalDateTime rid = parseDateTime(recurrenceId, ridAllDay);
            if (rid == null) {
                throw new IllegalArgumentException("Невалидный RECURRENCE-ID: " + recurrenceId.getValue());
            }
            recurrenceDate = rid.toLocalDate();
            recurrenceTime = ridAllDay ? null : rid.toLocalTime();
        }

        boolean cancelled = "CANCELLED".equalsIgnoreCase(propertyValue(vevent, Property.STATUS));

        return new ParsedEvent(
                uid,
                propertyValue(vevent, Property.SUMMARY),
                propertyValue(vevent, Property.DESCRIPTION),
                propertyValue(vevent, Property.LOCATION),
                allDay,
                start.toLocalDate(),
                allDay ? null : start.toLocalTime(),
                endDate,
                endTime,
                tzId,
                rrule,
                seriesEndDate,
                cancelled,
                recurrenceDate,
                recurrenceTime,
                hasRecurrenceId);
    }

    /** DTEND → DURATION → end = start («мгновенное» событие). */
    private static LocalDateTime parseEnd(VEvent vevent, boolean allDay, ZoneId calendarZone,
                                          List<String> warnings, LocalDateTime start) {
        Property dtEndRaw = vevent.getProperty(Property.DTEND).orElse(null);
        if (dtEndRaw != null) {
            Property dtEnd = stripTzIdParam(dtEndRaw);
            boolean endAllDay = isAllDay(dtEnd);
            LocalDateTime end = parseDateTime(dtEnd, endAllDay);
            if (end != null) {
                return end;
            }
            warnings.add("Невалидный DTEND проигнорирован: " + dtEnd.getValue());
        }
        String duration = propertyValue(vevent, Property.DURATION);
        if (duration != null && !duration.isBlank()) {
            try {
                // RFC 5545 DURATION совместим с ISO-8601 (PT1H30M / P1D / P1DT1H).
                String iso = duration.startsWith("+") || duration.startsWith("-") ? duration.substring(1) : duration;
                return start.plus(Duration.parse(iso));
            } catch (DateTimeParseException e) {
                warnings.add("Невалидный DURATION проигнорирован: " + duration);
            }
        }
        return start;
    }

    // --- datetime / tz helpers ---

    /** All-day: VALUE=DATE или значение из 8 цифр. */
    private static boolean isAllDay(Property property) {
        String value = property.getValue();
        if (property.getParameter("VALUE").map(p -> "DATE".equalsIgnoreCase(p.getValue())).orElse(false)) {
            return true;
        }
        return value != null && value.matches("\\d{8}");
    }

    /**
     * Парсинг даты/времени в wall-clock LocalDateTime:
     * VALUE=DATE → полночь; с TZID → локальное время в этой зоне (wall-clock);
     * с 'Z' → UTC; без TZID (floating) → привязка к календарной зоне (норма, без warning).
     */
    private static LocalDateTime parseDateTime(Property property, boolean allDay) {
        String value = property.getValue();
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            if (allDay) {
                return LocalDate.parse(value, DATE_FMT).atStartOfDay();
            }
            boolean utc = value.endsWith("Z");
            String local = utc ? value.substring(0, value.length() - 1) : value;
            LocalDateTime result = LocalDateTime.parse(local, DATE_TIME_FMT);
            if (utc) {
                // wall-clock в UTC-зоне: храним как есть, tzId = UTC.
                return result;
            }
            return result;
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /**
     * TZID-резолюция (§13): префикс провайдера отрезается, IANA-зона с правилами
     * используется как есть; фиксированный offset (Etc/GMT+5) — warning, хранится как есть;
     * неизвестная зона — warning + fallback на календарную зону.
     */
    private static String resolveTzId(Property property, String tzParam, ZoneId calendarZone,
                                      List<String> warnings) {
        if (isAllDay(property)) {
            return null;
        }
        String value = property.getValue();
        if (value != null && value.endsWith("Z")) {
            return "UTC";
        }
        if (tzParam == null || tzParam.isBlank()) {
            // Floating: календарная зона, warning не нужен.
            return calendarZone.getId();
        }
        String iana = ianaSuffix(tzParam);
        if (iana != null) {
            if (ZoneId.of(iana, ZoneId.SHORT_IDS).getRules().isFixedOffset()) {
                warnings.add("TZID " + tzParam + " не является IANA-зоной с правилами "
                        + "(фиксированный offset), используется offset");
                return tzParam;
            }
            return iana;
        }
        warnings.add("TZID " + tzParam + " не является IANA-зоной, используется зона календаря " + calendarZone.getId());
        return calendarZone.getId();
    }

    /** Календарная зона: X-WR-TIMEZONE (если IANA) → defaultZone. */
    private static ZoneId calendarZone(Calendar calendar, ZoneId defaultZone, List<String> warnings) {
        String xWrTz = calendar.getProperty("X-WR-TIMEZONE")
                .map(Property::getValue)
                .map(String::trim)
                .orElse(null);
        if (xWrTz == null || xWrTz.isBlank()) {
            return defaultZone;
        }
        String iana = ianaSuffix(xWrTz);
        if (iana != null) {
            return ZoneId.of(iana, ZoneId.SHORT_IDS);
        }
        warnings.add("X-WR-TIMEZONE " + xWrTz + " не является IANA-зоной, используется " + defaultZone.getId());
        return defaultZone;
    }

    private static String rawTzParam(Property property) {
        return property.getParameter("TZID").map(param -> param.getValue().replace("\"", "")).orElse(null);
    }

    private static Property stripTzIdParam(Property property) {
        var param = property.getParameter("TZID").orElse(null);
        return param == null ? property : property.remove(param);
    }

    /**
     * Самый длинный валидный IANA-суффикс id: "/prov/Europe/Moscow" → "Europe/Moscow",
     * "Europe/Moscow" → "Europe/Moscow", "Etc/GMT+5" → "Etc/GMT+5", null — не IANA-зона
     * с правилами. Фиксированный offset ("Etc/GMT+5") тоже возвращается (решение — у caller'а).
     */
    private static String ianaSuffix(String tzId) {
        List<String> candidates = new ArrayList<>();
        candidates.add(tzId);
        for (int i = tzId.indexOf('/'); i >= 0; i = tzId.indexOf('/', i + 1)) {
            candidates.add(tzId.substring(i + 1));
        }
        for (String candidate : candidates) {
            if (candidate.isEmpty() || candidate.charAt(0) == '+' || candidate.charAt(0) == '-'
                    || candidate.matches("\\d.*")) {
                continue;
            }
            try {
                ZoneId zone = ZoneId.of(candidate, ZoneId.SHORT_IDS);
                if (ZoneId.getAvailableZoneIds().contains(zone.getId())) {
                    return zone.getId();
                }
            } catch (Exception e) {
                // не зона — пробуем следующий суффикс
            }
        }
        return null;
    }

    private static final Pattern TZID_PARAM_PATTERN =
            Pattern.compile("TZID=(\"[^\"]*\"|[^:;\\r\\n]*)");

    /**
     * Переписывает TZID-параметры в сыром тексте на резолвнутые id (§13):
     * "/provider/Zone" → "Zone", "Etc/GMT+5" (фиксированный offset) — как есть + warning,
     * неизвестная зона → зона календаря + warning. Иначе ical4j падает на таких TZID.
     * Значение берётся с учётом X-WR-TIMEZONE из сырого текста (календарная зона).
     */
    private static String sanitizeTzParams(String body, ZoneId defaultZone, List<String> warnings) {
        ZoneId calendarZone = calendarZoneFromRaw(body, defaultZone);
        Matcher matcher = TZID_PARAM_PATTERN.matcher(body);
        StringBuffer sb = new StringBuffer();
        Map<String, String> resolved = new LinkedHashMap<>();
        while (matcher.find()) {
            String raw = matcher.group(1);
            if (raw.startsWith("\"") && raw.endsWith("\"") && raw.length() >= 2) {
                raw = raw.substring(1, raw.length() - 1);
            }
            String mapped = resolved.computeIfAbsent(raw, r -> resolveRawTz(r, calendarZone, warnings));
            matcher.appendReplacement(sb, "TZID=" + Matcher.quoteReplacement(mapped));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String resolveRawTz(String raw, ZoneId calendarZone, List<String> warnings) {
        String iana = ianaSuffix(raw);
        if (iana != null) {
            if (ZoneId.of(iana, ZoneId.SHORT_IDS).getRules().isFixedOffset()) {
                warnings.add("TZID " + raw + " не является IANA-зоной с правилами "
                        + "(фиксированный offset), используется offset");
                return raw;
            }
            return iana;
        }
        warnings.add("TZID " + raw + " не является IANA-зоной, используется зона календаря "
                + calendarZone.getId());
        return calendarZone.getId();
    }

    /** Календарная зона из сырого текста (X-WR-TIMEZONE), до ical4j-парсинга. */
    private static ZoneId calendarZoneFromRaw(String body, ZoneId defaultZone) {
        Matcher matcher = Pattern.compile("^X-WR-TIMEZONE[,:]([^\\r\\n]*)", Pattern.MULTILINE).matcher(body);
        if (!matcher.find()) {
            return defaultZone;
        }
        String xWrTz = matcher.group(1).trim();
        if (xWrTz.isBlank()) {
            return defaultZone;
        }
        String iana = ianaSuffix(xWrTz);
        return iana != null ? ZoneId.of(iana, ZoneId.SHORT_IDS) : defaultZone;
    }

    /**
     * Registry, который не роняет парсинг на неизвестных/префиксованных TZID:
     * пытается резолвить как есть, затем без префикса, затем fallback-зона.
     */
    private static TimeZoneRegistry lenientRegistry(ZoneId fallback) {
        TimeZoneRegistry base = TimeZoneRegistryFactory.getInstance().createRegistry();
        return new TimeZoneRegistry() {
            @Override
            public void register(TimeZone timeZone) {
                base.register(timeZone);
            }

            @Override
            public void register(TimeZone timeZone, boolean overwrite) {
                base.register(timeZone, overwrite);
            }

            @Override
            public void clear() {
                base.clear();
            }

            private ZoneId resolve(String tzId) {
                String iana = ianaSuffix(tzId);
                return iana != null ? ZoneId.of(iana, ZoneId.SHORT_IDS) : fallback;
            }

            @Override
            public TimeZone getTimeZone(String tzId) {
                try {
                    TimeZone tz = base.getTimeZone(tzId);
                    if (tz != null) {
                        return tz;
                    }
                } catch (Exception e) {
                    // fallback ниже
                }
                return base.getTimeZone(resolve(tzId).getId());
            }

            @Override
            public java.util.Map<String, java.time.zone.ZoneRules> getZoneRules() {
                return base.getZoneRules();
            }

            @Override
            public ZoneId getZoneId(String tzId) {
                return resolve(tzId);
            }

            @Override
            public String getTzId(String tzId) {
                return resolve(tzId).getId();
            }
        };
    }

    private static String propertyValue(VEvent vevent, String name) {
        return vevent.getProperty(name).map(Property::getValue).orElse(null);
    }

    /** UNTIL=YYYYMMDD(THHMMSSZ)? → дата окончания серии. */
    private static LocalDate untilDate(String rrule) {
        Matcher matcher = UNTIL_PATTERN.matcher(rrule);
        if (!matcher.find()) {
            return null;
        }
        try {
            return LocalDate.parse(matcher.group(1), DATE_FMT);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    // --- classification (наши 5 типов, без БД) ---

    private record Verdict(Status status, String reason) {
    }

    private static final Verdict OK = new Verdict(Status.OK, null);
    private static final Verdict NO_RULE = new Verdict(Status.OK, null);

    /**
     * OK — FREQ=DAILY (±INTERVAL=1), FREQ=WEEKLY;BYDAY=MO-FR, FREQ=DAILY;INTERVAL=N,
     * FREQ=WEEKLY;INTERVAL=N;BYDAY (без модификаторов дня). CUSTOM — валидный RFC,
     * но вне наших типов (BYSETPOS, BYMONTHDAY, COUNT, MONTHLY и т.п.).
     */
    private static Verdict classify(String rrule) {
        if (rrule == null || rrule.isBlank()) {
            // Рекуррентность без RRULE (или одиночное событие) — OK.
            return NO_RULE;
        }
        String freq = null;
        Integer interval = null;
        List<String> byday = new ArrayList<>();
        boolean hasCount = false;
        boolean hasUnknownPart = false;
        boolean hasOrdinalByday = false;
        for (String part : rrule.split(";")) {
            int eq = part.indexOf('=');
            if (eq < 0) {
                continue;
            }
            String key = part.substring(0, eq).trim().toUpperCase();
            String value = part.substring(eq + 1).trim();
            switch (key) {
                case "FREQ" -> freq = value.toUpperCase();
                case "INTERVAL" -> {
                    try {
                        interval = Integer.parseInt(value);
                    } catch (NumberFormatException e) {
                        return new Verdict(Status.CUSTOM, "Невалидный INTERVAL: " + value);
                    }
                }
                case "BYDAY" -> {
                    for (String token : value.split(",")) {
                        String t = token.trim().toUpperCase();
                        if (t.matches("\\d{1,2}[A-Z]{2}|-\\d{1,2}[A-Z]{2}")) {
                            hasOrdinalByday = true;
                        } else if (t.matches("[A-Z]{2}")) {
                            byday.add(t);
                        } else {
                            return new Verdict(Status.CUSTOM, "Невалидный BYDAY: " + token);
                        }
                    }
                }
                case "UNTIL" -> { }
                case "COUNT" -> hasCount = true;
                default -> hasUnknownPart = true;
            }
        }
        if (freq == null) {
            return new Verdict(Status.CUSTOM, "RRULE без FREQ");
        }
        if (hasCount) {
            return new Verdict(Status.CUSTOM, "COUNT не поддерживается (нет в нашей модели серий)");
        }
        if (hasOrdinalByday) {
            return new Verdict(Status.CUSTOM, "BYDAY с порядковым модификатором (например, -1FR)");
        }
        if (hasUnknownPart) {
            return new Verdict(Status.CUSTOM, "RRULE содержит части вне нашей модели (BYSETPOS/BYMONTHDAY и т.п.)");
        }
        int n = interval == null ? 1 : interval;
        if (n < 1) {
            return new Verdict(Status.CUSTOM, "Невалидный INTERVAL: " + n);
        }
        switch (freq) {
            case "DAILY" -> {
                if (byday.isEmpty()) {
                    return OK; // DAILY (±INTERVAL=N) — EVERY_N_DAYS
                }
                return new Verdict(Status.CUSTOM, "FREQ=DAILY с BYDAY");
            }
            case "WEEKLY" -> {
                if (byday.isEmpty()) {
                    return new Verdict(Status.CUSTOM, "FREQ=WEEKLY без BYDAY");
                }
                if (n == 1 && byday.size() == 5 && byday.containsAll(List.of("MO", "TU", "WE", "TH", "FR"))) {
                    return OK; // WEEKDAYS
                }
                return OK; // DAYS_EVERY_N_WEEKS (включая N=1)
            }
            case "SECONDLY", "MINUTELY", "HOURLY", "MONTHLY", "YEARLY" -> {
                return new Verdict(Status.CUSTOM, "FREQ=" + freq + " не поддерживается");
            }
            default -> {
                return new Verdict(Status.CUSTOM, "Неизвестный FREQ=" + freq);
            }
        }
    }

    /** Аккумулирующая структура группы по UID. */
    private static final class Master {
        ParsedEvent master;
        final List<ParsedEvent> overrides = new ArrayList<>();
        final List<ParsedEvent> skippedEvents = new ArrayList<>();
        final List<String> skippedReasons = new ArrayList<>();
    }
}
