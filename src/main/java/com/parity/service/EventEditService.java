package com.parity.service;

import com.parity.api.EventEditDtos.*;
import com.parity.domain.Event;
import com.parity.domain.EventException;
import com.parity.domain.RecurrenceKind;
import com.parity.repository.EventExceptionRepository;
import com.parity.repository.EventRepository;
import com.parity.repository.MembershipRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Правка, отмена и восстановление отдельных экземпляров серий,
 * а также редактирование хвоста серии (THIS_AND_FUTURE), включая разрез серии.
 *
 * Инварианты: occurrence_date — ОРИГИНАЛЬНАЯ дата экземпляра (якорь навсегда,
 * не меняется при переносе startDate'ом); исключения хранят только отличия от
 * мастера (NULL = наследование, см. OccurrenceValues); новый мастер хвоста
 * всегда стартует с реального экземпляра своей сетки.
 */
@Service
public class EventEditService {

    private static final String SCOPE_THIS_OCCURRENCE = "THIS_OCCURRENCE";
    private static final String SCOPE_THIS_AND_FUTURE = "THIS_AND_FUTURE";

    private static final String STATUS_EXCEPTION_APPLIED = "EXCEPTION_APPLIED";
    private static final String STATUS_EXCEPTION_REMOVED = "EXCEPTION_REMOVED";
    private static final String STATUS_SERIES_UPDATED = "SERIES_UPDATED";
    private static final String STATUS_SERIES_SPLIT = "SERIES_SPLIT";
    private static final String STATUS_CANCELLED = "CANCELLED";

    private static final Set<String> OCCURRENCE_FIELDS =
            Set.of("title", "startDate", "startTime", "endDate", "endTime", "location", "color");
    private static final Set<String> RECURRENCE_FIELDS = Set.of("recurrenceKind", "weekdays", "interval");

    private final EventRepository eventRepository;
    private final EventExceptionRepository exceptionRepository;
    private final MembershipRepository membershipRepository;
    private final ScheduleRepository scheduleRepository;
    private final ScheduleService scheduleService;
    private final EventChangeRecorder changeRecorder;

    public EventEditService(EventRepository eventRepository,
                            EventExceptionRepository exceptionRepository,
                            MembershipRepository membershipRepository,
                            ScheduleRepository scheduleRepository,
                            ScheduleService scheduleService,
                            EventChangeRecorder changeRecorder) {
        this.eventRepository = eventRepository;
        this.exceptionRepository = exceptionRepository;
        this.membershipRepository = membershipRepository;
        this.scheduleRepository = scheduleRepository;
        this.scheduleService = scheduleService;
        this.changeRecorder = changeRecorder;
    }

    // ------------------------------------------------------------------ edit

    @Transactional
    public OccurrenceEditResponse edit(Long userId, Long eventId, String rawDate, OccurrenceEditRequest request) {
        LocalDate date = parsePathDate(rawDate);
        String scope = requireScope(request.scope());
        Map<String, Object> changes = request.changes();
        if (changes == null || changes.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMPTY_CHANGES", "Список изменений пуст");
        }
        validateFieldNames(scope, changes);

        Event event = requireManagedEvent(userId, eventId);
        requireSeries(event);
        requireOccurrence(event, date);

        EventException existing = exceptionRepository.findByEventIdAndOccurrenceDate(eventId, date).orElse(null);
        if (existing != null && existing.isCancelled()) {
            if (SCOPE_THIS_OCCURRENCE.equals(scope)) {
                throw new ApiException(HttpStatus.CONFLICT, "CANCELLED_OCCURRENCE_CANNOT_EDIT",
                        "Отменённый экземпляр нельзя редактировать");
            }
            throw new ApiException(HttpStatus.CONFLICT, "CANCELLED_OCCURRENCE_CANNOT_START_SERIES",
                    "Хвост серии не может начинаться с отменённого экземпляра");
        }

        if (SCOPE_THIS_OCCURRENCE.equals(scope)) {
            return editOccurrence(userId, event, date, existing, changes);
        }
        if (date.equals(event.getStartDate())) {
            return updateSeriesHead(userId, event, date, changes);
        }
        return splitSeries(userId, event, date, existing, changes);
    }

    /** THIS_OCCURRENCE: upsert исключения на (event, date). */
    private OccurrenceEditResponse editOccurrence(Long userId, Event event, LocalDate date,
                                                  EventException existing, Map<String, Object> changes) {
        rejectTimesForAllDay(event, changes);

        OccurrenceValues before = OccurrenceValues.of(event, date, existing);
        EventException exception = existing != null ? existing : newException(event, date);
        if (changes.containsKey("title")) {
            exception.setTitle(textValue(changes.get("title"), "title"));
        }
        if (changes.containsKey("location")) {
            exception.setLocation(textValue(changes.get("location"), "location"));
        }
        if (changes.containsKey("color")) {
            exception.setColor(textValue(changes.get("color"), "color"));
        }
        if (changes.containsKey("startDate")) {
            exception.setStartDate(dateValue(changes.get("startDate"), "startDate"));
        }
        if (changes.containsKey("startTime")) {
            exception.setStartTime(timeValue(changes.get("startTime"), "startTime"));
        }
        if (changes.containsKey("endDate")) {
            exception.setEndDate(dateValue(changes.get("endDate"), "endDate"));
        }
        if (changes.containsKey("endTime")) {
            exception.setEndTime(timeValue(changes.get("endTime"), "endTime"));
        }

        // Перенос начала без явного конца сохраняет длительность события
        // (как в Google Calendar): end = start + duration(master).
        // Заодно гарантирует согласованность пары times для CHECK ck_event_exceptions_times.
        if (changes.containsKey("startTime") && !changes.containsKey("endTime")
                && exception.getStartTime() != null) {
            long durationMinutes = java.time.Duration.between(event.getStartTime(), event.getEndTime()).toMinutes();
            exception.setEndTime(exception.getStartTime().plusMinutes(durationMinutes));
        }
        if (changes.containsKey("startDate") && !changes.containsKey("endDate")
                && exception.getStartDate() != null) {
            long durationDays = java.time.temporal.ChronoUnit.DAYS.between(event.getStartDate(), event.getEndDate());
            exception.setEndDate(exception.getStartDate().plusDays(durationDays));
        }

        OccurrenceValues values = OccurrenceValues.of(event, date, exception);
        validateTimeRange(values.startDate, values.startTime, values.endDate, values.endTime, event.isAllDay());

        if (OccurrenceValues.redundant(event, exception)) {
            if (exception.getId() != null) {
                exceptionRepository.delete(exception);
            }
            scheduleRepository.bumpVersion(event.getSchedule().getId());
            recordOccurrenceDiff(userId, event, before, OccurrenceValues.of(event, date, null), date, null);
            return new OccurrenceEditResponse(STATUS_EXCEPTION_REMOVED, event.getId(), null, null, null);
        }
        exceptionRepository.save(exception);
        scheduleRepository.bumpVersion(event.getSchedule().getId());
        recordOccurrenceDiff(userId, event, before, OccurrenceValues.of(event, date, exception), date, null);
        return new OccurrenceEditResponse(STATUS_EXCEPTION_APPLIED, event.getId(), null, null, null);
    }

    /** Diff эффективных значений экземпляра (до/после) → UPDATED/RESCHEDULED event_change. */
    private void recordOccurrenceDiff(Long userId, Event event, OccurrenceValues before,
                                      OccurrenceValues after, LocalDate date, UUID editBatchId) {
        Map<String, Object> oldValues = occurrenceSnapshot(before);
        Map<String, Object> newValues = occurrenceSnapshot(after);
        var diff = changeRecorder.fieldDiff(oldValues, newValues);
        changeRecorder.recordNode(event, userId, changeRecorder.resolveAction(diff), diff, editBatchId);
    }

    private Map<String, Object> occurrenceSnapshot(OccurrenceValues values) {
        Map<String, Object> snapshot = new java.util.LinkedHashMap<>();
        snapshot.put("title", values.title);
        snapshot.put("start_date", values.startDate);
        snapshot.put("start_time", values.startTime);
        snapshot.put("end_date", values.endDate);
        snapshot.put("end_time", values.endTime);
        snapshot.put("location", values.location);
        snapshot.put("color", values.color);
        return snapshot;
    }

    /** THIS_AND_FUTURE на первом экземпляре: правки применяются к самому мастеру. */
    private OccurrenceEditResponse updateSeriesHead(Long userId, Event event, LocalDate date,
                                                    Map<String, Object> changes) {
        rejectTimesForAllDay(event, changes);

        Map<String, Object> oldValues = masterSnapshot(event);

        if (changes.containsKey("title")) {
            String title = textValue(changes.get("title"), "title");
            if (title == null) {
                throw invalidFieldValue("title", "title серии не может быть пустым");
            }
            event.setTitle(title);
        }
        if (changes.containsKey("location")) {
            event.setLocation(textValue(changes.get("location"), "location"));
        }
        if (changes.containsKey("color")) {
            event.setColor(textValue(changes.get("color"), "color"));
        }
        if (changes.containsKey("startDate")) {
            event.setStartDate(dateValue(changes.get("startDate"), "startDate"));
        }
        if (changes.containsKey("startTime")) {
            event.setStartTime(timeValue(changes.get("startTime"), "startTime"));
        }
        if (changes.containsKey("endDate")) {
            event.setEndDate(dateValue(changes.get("endDate"), "endDate"));
        }
        if (changes.containsKey("endTime")) {
            event.setEndTime(timeValue(changes.get("endTime"), "endTime"));
        }
        if (changes.containsKey("seriesEndDate")) {
            event.setSeriesEndDate(seriesEndDateValue(changes.get("seriesEndDate")));
        }

        event.setRrule(rebuildRrule(event, date, event.getStartDate()));
        if (event.getSeriesEndDate() != null && event.getSeriesEndDate().isBefore(event.getStartDate())) {
            throw invalidFieldValue("seriesEndDate", "seriesEndDate не может быть раньше startDate");
        }
        validateTimeRange(event.getStartDate(), event.getStartTime(), event.getEndDate(), event.getEndTime(),
                event.isAllDay());

        eventRepository.save(event);
        scheduleRepository.bumpVersion(event.getSchedule().getId());
        var diff = changeRecorder.fieldDiff(oldValues, masterSnapshot(event));
        changeRecorder.recordNode(event, userId, changeRecorder.resolveAction(diff), diff, null);
        return new OccurrenceEditResponse(STATUS_SERIES_UPDATED, event.getId(), null, null, null);
    }

    /** Снимок мастера по белому списку diff-полей (snake_case, как в sync). */
    private Map<String, Object> masterSnapshot(Event event) {
        Map<String, Object> snapshot = new java.util.LinkedHashMap<>();
        snapshot.put("title", event.getTitle());
        snapshot.put("description", event.getDescription());
        snapshot.put("location", event.getLocation());
        snapshot.put("color", event.getColor());
        snapshot.put("start_date", event.getStartDate());
        snapshot.put("start_time", event.getStartTime());
        snapshot.put("end_date", event.getEndDate());
        snapshot.put("end_time", event.getEndTime());
        snapshot.put("tz_id", event.getTzId());
        snapshot.put("recurrence_kind", event.getRecurrenceKind() != null ? event.getRecurrenceKind().name() : null);
        snapshot.put("rrule", event.getRrule());
        snapshot.put("series_end_date", event.getSeriesEndDate());
        snapshot.put("all_day", event.isAllDay());
        return snapshot;
    }

    /**
     * THIS_AND_FUTURE с разрезом серии (транзакционно, порядок обязателен):
     * 1) эффективные значения целевого экземпляра; 2) наложение changes и валидация времён;
     * 3) ГОЛОВА: seriesEndDate = date-1; 4) ХВОСТ: новый мастер с реального экземпляра;
     * 5) перенос исключений (occurrenceDate >= date) на хвост, выбранная дата сливается;
     * 6) один bumpVersion за операцию.
     */
    private OccurrenceEditResponse splitSeries(Long userId, Event event, LocalDate date,
                                              EventException target, Map<String, Object> changes) {
        if (changes.containsKey("seriesEndDate")) {
            throw invalidFieldValue("seriesEndDate", "seriesEndDate нельзя менять при разрезе серии");
        }
        rejectTimesForAllDay(event, changes);

        // 1. Эффективные значения целевого экземпляра (мастер + существующее исключение).
        OccurrenceValues effective = OccurrenceValues.of(event, date, target);

        // 2. Наложение changes поверх эффективных значений.
        String title = effective.title;
        if (changes.containsKey("title")) {
            title = textValue(changes.get("title"), "title");
            if (title == null) {
                throw invalidFieldValue("title", "title серии не может быть пустым");
            }
        }
        LocalDate startDate = changes.containsKey("startDate")
                ? dateValue(changes.get("startDate"), "startDate") : effective.startDate;
        LocalTime startTime = changes.containsKey("startTime")
                ? timeValue(changes.get("startTime"), "startTime") : effective.startTime;
        LocalDate endDate = changes.containsKey("endDate")
                ? dateValue(changes.get("endDate"), "endDate") : effective.endDate;
        LocalTime endTime = changes.containsKey("endTime")
                ? timeValue(changes.get("endTime"), "endTime") : effective.endTime;

        // Перенос начала без явного конца сохраняет длительность ЭФФЕКТИВНОГО экземпляра
        // (мастер + исключения), как в Google Calendar.
        if (!changes.containsKey("endTime") && !event.isAllDay()) {
            long durationMinutes = java.time.Duration.between(effective.startTime, effective.endTime).toMinutes();
            endTime = startTime.plusMinutes(durationMinutes);
        }
        if (!changes.containsKey("endDate")) {
            long durationDays = java.time.temporal.ChronoUnit.DAYS.between(effective.startDate, effective.endDate);
            endDate = startDate.plusDays(durationDays);
        }
        String location = changes.containsKey("location")
                ? textValue(changes.get("location"), "location") : effective.location;
        String color = changes.containsKey("color")
                ? textValue(changes.get("color"), "color") : effective.color;
        validateTimeRange(startDate, startTime, endDate, endTime, event.isAllDay());

        Map<String, Object> effectiveValues = occurrenceSnapshot(effective);
        Map<String, Object> targetValues = new java.util.LinkedHashMap<>();
        targetValues.put("title", title);
        targetValues.put("start_date", startDate);
        targetValues.put("start_time", event.isAllDay() ? null : startTime);
        targetValues.put("end_date", endDate);
        targetValues.put("end_time", event.isAllDay() ? null : endTime);
        targetValues.put("location", location);
        targetValues.put("color", color);

        LocalDate oldSeriesEndDate = event.getSeriesEndDate();

        // 3. ГОЛОВА: серия заканчивается за день до разреза.
        event.setSeriesEndDate(date.minusDays(1));
        eventRepository.save(event);

        // 4. ХВОСТ: новый мастер, стартующий с реального экземпляра.
        Event tail = new Event();
        tail.setSchedule(event.getSchedule());
        tail.setCreatedBy(scheduleService.getUser(userId));
        tail.setTitle(title);
        tail.setDescription(event.getDescription());
        tail.setLocation(location);
        tail.setColor(color);
        tail.setAllDay(event.isAllDay());
        tail.setTzId(event.getTzId());
        tail.setStartDate(startDate);
        tail.setStartTime(event.isAllDay() ? null : startTime);
        tail.setEndDate(endDate);
        tail.setEndTime(event.isAllDay() ? null : endTime);
        tail.setRecurrenceKind(event.getRecurrenceKind());
        tail.setRrule(rebuildRrule(event, date, startDate));
        tail.setSeriesEndDate(oldSeriesEndDate);
        // Результат save() обязательно переприсваивать: у Event есть @Version, поэтому
        // Spring Data считает новый entity «не новым» и уходит в em.merge() — в сессию
        // попадает копия, а исходный объект остаётся transient (id = null) и ломает
        // дальнейшие ссылки на него (TransientPropertyValueException на flush).
        tail = eventRepository.save(tail);

        // 5. Перенос исключений: якорь (occurrence_date) не меняется никогда;
        //    исключение ровно на date сливается с хвостом (его эффект уже влит).
        List<EventException> tailExceptions =
                exceptionRepository.findByEventIdAndOccurrenceDateGreaterThanEqual(event.getId(), date);
        for (EventException exception : tailExceptions) {
            if (exception.getOccurrenceDate().equals(date)) {
                exceptionRepository.delete(exception);
            } else {
                exception.setEvent(tail);
            }
        }

        // 6. Один bump за операцию.
        scheduleRepository.bumpVersion(event.getSchedule().getId());

        // event_change: diff наложенных изменений + маркеры разреза; batch для схлопывания в дайджесте
        var diff = changeRecorder.fieldDiff(effectiveValues, targetValues);
        diff.put("series_split", true);
        diff.put("new_series_event_id", tail.getId());
        changeRecorder.recordNode(tail, userId, com.parity.domain.NotificationAction.UPDATED,
                diff, UUID.randomUUID());
        return new OccurrenceEditResponse(STATUS_SERIES_SPLIT, null, event.getId(), tail.getId(), null);
    }

    // ---------------------------------------------------------------- cancel

    @Transactional
    public CancelResponse cancel(Long userId, Long eventId, String rawDate) {
        LocalDate date = parsePathDate(rawDate);
        Event event = requireManagedEvent(userId, eventId);
        requireSeries(event);
        requireOccurrence(event, date);

        EventException exception = exceptionRepository.findByEventIdAndOccurrenceDate(eventId, date).orElse(null);
        if (exception == null) {
            exception = newException(event, date);
        }
        exception.setCancelled(true);
        exceptionRepository.save(exception);
        scheduleRepository.bumpVersion(event.getSchedule().getId());
        changeRecorder.record(event, userId, com.parity.domain.NotificationAction.CANCELLED,
                Map.of("occurrence_date", date, "cancelled", true), null);
        return new CancelResponse(STATUS_CANCELLED, event.getId(), date);
    }

    // ------------------------------------------------- restore (delete exception)

    @Transactional
    public void deleteException(Long userId, Long eventId, String rawDate) {
        LocalDate date = parsePathDate(rawDate);
        Event event = requireManagedEvent(userId, eventId);
        requireSeries(event);
        requireOccurrence(event, date);

        EventException existing = exceptionRepository.findByEventIdAndOccurrenceDate(eventId, date).orElse(null);
        if (existing != null) {
            exceptionRepository.delete(existing);
            scheduleRepository.bumpVersion(event.getSchedule().getId());
            changeRecorder.record(event, userId, com.parity.domain.NotificationAction.UPDATED,
                    Map.of("occurrence_date", date, "cancelled", false), null);
        }
    }

    // --------------------------------------------------------------- validation

    private Event requireManagedEvent(Long userId, Long eventId) {
        Event event = eventRepository.findById(eventId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Событие не найдено"));
        Long scheduleId = event.getSchedule().getId();
        membershipRepository.findByScheduleIdAndUserIdAndLeftAtIsNull(scheduleId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SCHEDULE_NOT_FOUND",
                        "Расписание не найдено"));
        scheduleService.requireAdminAccess(userId, scheduleId);
        return event;
    }

    private void requireSeries(Event event) {
        if (event.getRecurrenceKind() == RecurrenceKind.NONE) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_A_SERIES", "Событие не является серией");
        }
    }

    private void requireOccurrence(Event event, LocalDate date) {
        boolean within = !date.isBefore(event.getStartDate())
                && (event.getSeriesEndDate() == null || !date.isAfter(event.getSeriesEndDate()));
        if (!within || !RecurrenceExpander.matches(event, date)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "OCCURRENCE_NOT_FOUND", "Экземпляр серии не найден");
        }
    }

    private String requireScope(String scope) {
        if (!SCOPE_THIS_OCCURRENCE.equals(scope) && !SCOPE_THIS_AND_FUTURE.equals(scope)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SCOPE",
                    "scope должен быть THIS_OCCURRENCE или THIS_AND_FUTURE");
        }
        return scope;
    }

    private void validateFieldNames(String scope, Map<String, Object> changes) {
        for (String field : changes.keySet()) {
            if (OCCURRENCE_FIELDS.contains(field)) {
                continue;
            }
            if (SCOPE_THIS_AND_FUTURE.equals(scope)) {
                if ("seriesEndDate".equals(field)) {
                    continue; // допустимо только для первого экземпляра (проверяется в ветке)
                }
                if (RECURRENCE_FIELDS.contains(field)) {
                    throw invalidFieldValue(field, "Структуру повторения нельзя менять через правку экземпляра");
                }
            }
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNKNOWN_FIELD", "Неизвестное поле: " + field);
        }
    }

    private void rejectTimesForAllDay(Event event, Map<String, Object> changes) {
        if (!event.isAllDay()) {
            return;
        }
        if (changes.containsKey("startTime")) {
            throw invalidFieldValue("startTime", "Событие на весь день не имеет времени");
        }
        if (changes.containsKey("endTime")) {
            throw invalidFieldValue("endTime", "Событие на весь день не имеет времени");
        }
    }

    private void validateTimeRange(LocalDate startDate, LocalTime startTime,
                                   LocalDate endDate, LocalTime endTime, boolean allDay) {
        if (endDate.isBefore(startDate)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE", "Конец раньше начала");
        }
        if (!allDay && endDate.isEqual(startDate) && startTime != null && endTime != null
                && endTime.isBefore(startTime)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE", "Конец раньше начала");
        }
    }

    /**
     * RRULE нового мастера (хвоста или обновлённой головы) при переносе начала серии
     * с oldStart на newStart. DAILY-сетка следует за якорем; DAYS_EVERY_N_WEEKS
     * заменяет день недели в множестве; WEEKDAYS не допускает выходные; тот же день
     * недели — rrule не меняется (сетка сохраняется автоматически).
     */
    private String rebuildRrule(Event master, LocalDate oldStart, LocalDate newStart) {
        if (newStart.getDayOfWeek() == oldStart.getDayOfWeek()) {
            return master.getRrule();
        }
        RecurrenceKind kind = master.getRecurrenceKind();
        switch (kind) {
            case DAILY, EVERY_N_DAYS -> {
                return master.getRrule(); // якорь = новая дата, сетка сдвигается вместе с ней
            }
            case WEEKDAYS -> {
                DayOfWeek day = newStart.getDayOfWeek();
                if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "NEW_DATE_NOT_MATCH_PATTERN",
                            "Новая дата не соответствует паттерну: серия по будням не может попадать на выходные");
                }
                return master.getRrule();
            }
            case DAYS_EVERY_N_WEEKS -> {
                RruleCodec.Pattern pattern = RruleCodec.parse(master.getRrule());
                Set<DayOfWeek> days = pattern.weekdays().isEmpty()
                        ? EnumSet.noneOf(DayOfWeek.class)
                        : EnumSet.copyOf(pattern.weekdays());
                days.remove(oldStart.getDayOfWeek());
                days.add(newStart.getDayOfWeek());
                return RruleCodec.build(kind, null, pattern.interval(), days);
            }
            case CUSTOM -> {
                RruleCodec.Pattern pattern = RruleCodec.parse(master.getRrule());
                if ("DAILY".equals(pattern.freq()) || pattern.weekdays().contains(newStart.getDayOfWeek())) {
                    return master.getRrule();
                }
                throw new ApiException(HttpStatus.BAD_REQUEST, "NEW_DATE_NOT_MATCH_PATTERN",
                        "Новая дата не соответствует паттерну повторения");
            }
            default -> {
                return master.getRrule();
            }
        }
    }

    // ----------------------------------------------------------------- parsing

    private LocalDate parsePathDate(String rawDate) {
        try {
            return LocalDate.parse(rawDate);
        } catch (DateTimeParseException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DATE", "Некорректная дата: " + rawDate);
        }
    }

    /** Строковое поле: null = сброс переопределения (наследование у исключения, очистка у мастера). */
    private String textValue(Object value, String field) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        throw invalidFieldValue(field, "Ожидается строка");
    }

    private LocalDate dateValue(Object value, String field) {
        if (value == null) {
            throw invalidFieldValue(field, "Дату нельзя очистить");
        }
        if (!(value instanceof String text)) {
            throw invalidFieldValue(field, "Ожидается дата в формате yyyy-MM-dd");
        }
        try {
            return LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw invalidFieldValue(field, "Ожидается дата в формате yyyy-MM-dd");
        }
    }

    private LocalTime timeValue(Object value, String field) {
        if (value == null) {
            throw invalidFieldValue(field, "Время нельзя очистить");
        }
        if (!(value instanceof String text)) {
            throw invalidFieldValue(field, "Ожидается время в формате HH:mm");
        }
        try {
            return LocalTime.parse(text);
        } catch (DateTimeParseException e) {
            throw invalidFieldValue(field, "Ожидается время в формате HH:mm");
        }
    }

    /** seriesEndDate: null = бесконечная серия, иначе дата конца (включительно). */
    private LocalDate seriesEndDateValue(Object value) {
        if (value == null) {
            return null;
        }
        return dateValue(value, "seriesEndDate");
    }

    private ApiException invalidFieldValue(String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FIELD_VALUE", message + " (поле " + field + ")");
    }

    private EventException newException(Event event, LocalDate date) {
        EventException exception = new EventException();
        exception.setEvent(event);
        exception.setOccurrenceDate(date);
        return exception;
    }
}
