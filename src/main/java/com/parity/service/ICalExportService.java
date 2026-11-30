package com.parity.service;

import com.parity.domain.Event;
import com.parity.domain.EventException;
import com.parity.domain.RecurrenceKind;
import com.parity.domain.Schedule;
import com.parity.domain.ScheduleKind;
import com.parity.repository.EventExceptionRepository;
import com.parity.repository.EventRepository;
import com.parity.repository.MembershipRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Экспорт расписания в iCal (RFC 5545) — подфаза 5a.
 * Чистая генерация строк (без ical4j; он добавляется в 5b для парсинга).
 *
 * Каждая строка events — отдельный VEVENT (разрез серий уже даёт два независимых
 * мастера, поэтому «разрезанная серия — двумя независимыми VEVENT» выполняется
 * само собой). Исключения (event_exceptions) — VEVENT с тем же UID и RECURRENCE-ID.
 */
@Service
public class ICalExportService {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.BASIC_ISO_DATE;
    private static final DateTimeFormatter DATE_TIME_FMT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
    private static final DateTimeFormatter STAMP_FMT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
            .withZone(ZoneOffset.UTC);

    private final ScheduleRepository scheduleRepository;
    private final MembershipRepository membershipRepository;
    private final EventRepository eventRepository;
    private final EventExceptionRepository eventExceptionRepository;

    public ICalExportService(ScheduleRepository scheduleRepository,
                             MembershipRepository membershipRepository,
                             EventRepository eventRepository,
                             EventExceptionRepository eventExceptionRepository) {
        this.scheduleRepository = scheduleRepository;
        this.membershipRepository = membershipRepository;
        this.eventRepository = eventRepository;
        this.eventExceptionRepository = eventExceptionRepository;
    }

    /** Доступ «видеть расписание»: активный участник группы или владелец личного. */
    @Transactional(readOnly = true)
    public String export(Long userId, Long scheduleId) {
        Schedule schedule = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> scheduleNotFound());
        requireViewAccess(userId, schedule);

        List<Event> events = eventRepository.findByScheduleIdOrderByIdAsc(scheduleId);
        List<Long> eventIds = events.stream().map(Event::getId).toList();
        Map<Long, List<EventException>> exceptionsByEventId = eventIds.isEmpty()
                ? Map.of()
                : eventExceptionRepository.findByEventIdIn(eventIds).stream()
                        .filter(ex -> ex.getDeletedAt() == null)
                        .collect(Collectors.groupingBy(ex -> ex.getEvent().getId()));

        return generate(schedule, events, exceptionsByEventId);
    }

    /** Чистая генерация VCALENDAR из данных (без Spring-зависимостей по данным). */
    public String generate(Schedule schedule, List<Event> events,
                           Map<Long, List<EventException>> exceptionsByEventId) {
        StringBuilder sb = new StringBuilder();
        appendCalendarHeader(sb, schedule);
        for (Event event : events) {
            if (event.getDeletedAt() != null) {
                continue;
            }
            eventToVEvent(sb, event);
            List<EventException> exceptions = exceptionsByEventId.getOrDefault(event.getId(), List.of());
            for (EventException ex : exceptions) {
                exceptionToVEvent(sb, event, ex);
            }
        }
        sb.append("END:VCALENDAR\r\n");
        return sb.toString();
    }

    // --- header ---

    private void appendCalendarHeader(StringBuilder sb, Schedule schedule) {
        sb.append("BEGIN:VCALENDAR\r\n");
        sb.append("VERSION:2.0\r\n");
        sb.append("PRODID:-//Parity//RU\r\n");
        sb.append("CALSCALE:GREGORIAN\r\n");
        sb.append("X-WR-CALNAME:").append(escapeText(schedule.getName())).append("\r\n");
        sb.append("X-WR-TIMEZONE:").append(sanitizeParam(schedule.getTimezone())).append("\r\n");
        if (schedule.getColor() != null && !schedule.getColor().isBlank()) {
            sb.append("COLOR:").append(escapeText(schedule.getColor())).append("\r\n");
            sb.append("X-APPLE-CALENDAR-COLOR:").append(escapeText(schedule.getColor())).append("\r\n");
        }
    }

    // --- master events ---

    private void eventToVEvent(StringBuilder sb, Event event) {
        String uid = uid(event);
        sb.append("BEGIN:VEVENT\r\n");
        sb.append("UID:").append(uid).append("\r\n");
        sb.append("DTSTAMP:").append(STAMP_FMT.format(ZonedDateTime.now(ZoneOffset.UTC))).append("\r\n");
        appendSummaryFields(sb, event.getTitle(), event.getDescription(), event.getLocation());
        appendDtStartEnd(sb, event.isAllDay(),
                effectiveTzId(event),
                event.getStartDate(), event.getStartTime(),
                event.getEndDate(), event.getEndTime());
        if (event.getRecurrenceKind() != RecurrenceKind.NONE) {
            sb.append("RRULE:").append(buildRrule(event)).append("\r\n");
        }
        sb.append("END:VEVENT\r\n");
    }

    // --- exceptions ---

    private void exceptionToVEvent(StringBuilder sb, Event master, EventException ex) {
        if (ex.getDeletedAt() != null) {
            return;
        }
        String uid = uid(master);
        boolean allDay = ex.getStartDate() != null ? master.isAllDay() && !hasTimeOverride(ex) : master.isAllDay();
        // all-day остаётся all-day, если у экземпляра нет собственного времени;
        // время мастера (для timed) берём из master.startTime/endTime.
        String tzId = effectiveTzId(master);

        LocalDate exStart = or(ex.getStartDate(), master.getStartDate());
        LocalTime exStartTime = or(ex.getStartTime(), master.getStartTime());
        LocalDate exEnd = or(ex.getEndDate(), master.getEndDate());
        LocalTime exEndTime = or(ex.getEndTime(), master.getEndTime());

        String title = or(ex.getTitle(), master.getTitle());
        String location = or(ex.getLocation(), master.getLocation());

        sb.append("BEGIN:VEVENT\r\n");
        sb.append("UID:").append(uid).append("\r\n");
        sb.append("DTSTAMP:").append(STAMP_FMT.format(ZonedDateTime.now(ZoneOffset.UTC))).append("\r\n");

        // RECURRENCE-ID — ОРИГИНАЛЬНОЕ начало экземпляра: occurrence_date + время мастера.
        appendRecurrenceId(sb, master.isAllDay(), tzId, ex.getOccurrenceDate(), master.getStartTime());

        appendSummaryFields(sb, title, master.getDescription(), location);
        appendDtStartEnd(sb, allDay, tzId, exStart, exStartTime, exEnd, exEndTime);

        if (ex.isCancelled()) {
            sb.append("STATUS:CANCELLED\r\n");
        }
        sb.append("END:VEVENT\r\n");
    }

    // --- shared property helpers ---

    private void appendSummaryFields(StringBuilder sb, String title, String description, String location) {
        if (title != null) {
            sb.append("SUMMARY:").append(escapeText(title)).append("\r\n");
        }
        if (description != null && !description.isEmpty()) {
            sb.append("DESCRIPTION:").append(escapeText(description)).append("\r\n");
        }
        if (location != null && !location.isEmpty()) {
            sb.append("LOCATION:").append(escapeText(location)).append("\r\n");
        }
    }

    private void appendDtStartEnd(StringBuilder sb, boolean allDay, String tzId,
                                  LocalDate startDate, LocalTime startTime,
                                  LocalDate endDate, LocalTime endTime) {
        if (allDay) {
            sb.append("DTSTART;VALUE=DATE:").append(DATE_FMT.format(startDate)).append("\r\n");
            if (endDate != null) {
                // DTEND эксклюзивен по RFC; наш end_date уже эксклюзивен — не сдвигаем.
                sb.append("DTEND;VALUE=DATE:").append(DATE_FMT.format(endDate)).append("\r\n");
            }
        } else {
            sb.append("DTSTART;TZID=").append(tzId).append(":").append(fmtDateTime(startDate, startTime)).append("\r\n");
            if (endDate != null) {
                sb.append("DTEND;TZID=").append(tzId).append(":").append(fmtDateTime(endDate, endTime)).append("\r\n");
            }
        }
    }

    private void appendRecurrenceId(StringBuilder sb, boolean allDay, String tzId,
                                    LocalDate occurrenceDate, LocalTime masterStartTime) {
        if (allDay) {
            sb.append("RECURRENCE-ID;VALUE=DATE:").append(DATE_FMT.format(occurrenceDate)).append("\r\n");
        } else {
            sb.append("RECURRENCE-ID;TZID=").append(tzId).append(":")
                    .append(fmtDateTime(occurrenceDate, masterStartTime)).append("\r\n");
        }
    }

    /** raw rrule + UNTIL из seriesEndDate, если его там ещё нет. */
    private String buildRrule(Event event) {
        String rrule = event.getRrule() != null ? event.getRrule() : "FREQ=DAILY";
        if (event.getSeriesEndDate() != null && !rrule.toUpperCase().contains("UNTIL=")) {
            rrule = rrule + ";UNTIL=" + DATE_FMT.format(event.getSeriesEndDate()) + "T235959Z";
        }
        return rrule;
    }

    // --- formatting / escaping ---

    private static String fmtDateTime(LocalDate date, LocalTime time) {
        LocalTime t = time != null ? time : LocalTime.MIDNIGHT;
        return DATE_TIME_FMT.format(LocalDateTime.of(date, t));
    }

    /**
     * RFC 5545 §3.3.11: экранирование backslash, точки с запятой, запятой и переводов строк.
     */
    static String escapeText(String value) {
        if (value == null) {
            return "";
        }
        return value
                .replace("\\", "\\\\")
                .replace(";", "\\;")
                .replace(",", "\\,")
                .replace("\r\n", "\\n")
                .replace("\r", "\\n")
                .replace("\n", "\\n");
    }

    /** TZID — значение параметра: без кавычек и спецсимволов. */
    static String sanitizeParam(String value) {
        if (value == null) {
            return "UTC";
        }
        return value.replace("\"", "").replace(";", "").replace(",", "").replace(":", "").trim();
    }

    // --- misc ---

    private static String uid(Event event) {
        return event.getUid() != null ? "event-" + event.getUid() + "@parity" : "event-" + event.getId() + "@parity";
    }

    private String effectiveTzId(Event event) {
        String tz = event.getTzId() != null ? event.getTzId() : event.getSchedule().getTimezone();
        return sanitizeParam(tz);
    }

    /** all-day у переопределённого экземпляра: если переопределено время — уже timed. */
    private static boolean hasTimeOverride(EventException ex) {
        return ex.getStartTime() != null || ex.getEndTime() != null;
    }

    private static <T> T or(T value, T fallback) {
        return value != null ? value : fallback;
    }

    private void requireViewAccess(Long userId, Schedule schedule) {
        if (schedule.getKind() == ScheduleKind.PERSONAL) {
            if (schedule.getOwner() == null || !schedule.getOwner().getId().equals(userId)) {
                throw scheduleNotFound();
            }
            return;
        }
        membershipRepository.findByScheduleIdAndUserIdAndLeftAtIsNull(schedule.getId(), userId)
                .orElseThrow(this::scheduleNotFound);
    }

    private ApiException scheduleNotFound() {
        // Не раскрываем существование расписания неучастнику (PROJECT.md 5.4)
        return new ApiException(HttpStatus.NOT_FOUND, "SCHEDULE_NOT_FOUND", "Расписание не найдено");
    }
}
