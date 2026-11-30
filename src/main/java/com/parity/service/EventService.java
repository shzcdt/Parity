package com.parity.service;

import com.parity.api.EventDtos.CreateEventRequest;
import com.parity.api.EventDtos.EventResponse;
import com.parity.api.EventDtos.UpdateEventRequest;
import com.parity.domain.Event;
import com.parity.domain.EventException;
import com.parity.domain.Membership;
import com.parity.domain.RecurrenceKind;
import com.parity.domain.Schedule;
import com.parity.repository.EventExceptionRepository;
import com.parity.repository.EventRepository;
import com.parity.repository.MembershipRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CRUD мастеров событий. PATCH /events/{id} меняет всю серию целиком.
 *
 * Семантика changes (как в v1): ключ отсутствует = не трогать;
 * значение null = очистить (для nullable полей); значение = установить.
 * allDay неизменяем; изменение recurrenceKind/intervalDays/intervalWeeks/weekdays
 * пересобирает rrule от эффективного startDate; переход серии в NONE
 * удаляет все exceptions события.
 */
@Service
public class EventService {

    private static final Set<String> PATCHABLE_FIELDS = Set.of(
            "title", "description", "location", "color",
            "startDate", "startTime", "endDate", "endTime", "tzId",
            "seriesEndDate", "recurrenceKind", "intervalDays", "intervalWeeks", "weekdays");

    private final EventRepository eventRepository;
    private final EventExceptionRepository exceptionRepository;
    private final MembershipRepository membershipRepository;
    private final ScheduleRepository scheduleRepository;
    private final ScheduleService scheduleService;
    private final OccurrenceService occurrenceService;
    private final EventChangeRecorder changeRecorder;

    public EventService(EventRepository eventRepository,
                        EventExceptionRepository exceptionRepository,
                        MembershipRepository membershipRepository,
                        ScheduleRepository scheduleRepository,
                        ScheduleService scheduleService,
                        OccurrenceService occurrenceService,
                        EventChangeRecorder changeRecorder) {
        this.eventRepository = eventRepository;
        this.exceptionRepository = exceptionRepository;
        this.membershipRepository = membershipRepository;
        this.scheduleRepository = scheduleRepository;
        this.scheduleService = scheduleService;
        this.occurrenceService = occurrenceService;
        this.changeRecorder = changeRecorder;
    }

    @Transactional
    public EventResponse create(Long userId, Long scheduleId, CreateEventRequest request) {
        Schedule schedule = scheduleService.requireAdminAccess(userId, scheduleId).schedule();

        boolean allDay = request.allDay();
        LocalTime startTime = null;
        LocalTime endTime = null;
        String tzId = null;
        if (allDay) {
            if (request.startTime() != null || request.endTime() != null || request.tzId() != null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "ALL_DAY_FIELDS_FORBIDDEN",
                        "Для события на весь день поля startTime, endTime и tzId не допускаются");
            }
        } else {
            if (request.startTime() == null || request.endTime() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "TIME_FIELDS_REQUIRED",
                        "Для события с временем поля startTime и endTime обязательны");
            }
            startTime = request.startTime();
            endTime = request.endTime();
            tzId = request.tzId() != null ? request.tzId() : schedule.getTimezone();
            requireValidTimezone(tzId);
        }

        RecurrenceKind kind = request.recurrenceKind();
        if (kind == RecurrenceKind.CUSTOM) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                    "Тип повторения CUSTOM недоступен при создании через API");
        }
        String rrule = null;
        if (kind != RecurrenceKind.NONE) {
            rrule = buildRrule(kind, request.intervalDays(), request.intervalWeeks(), request.weekdays());
            requirePatternMatch(kind, request.startDate(), request.weekdays());
        } else if (request.seriesEndDate() != null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                    "seriesEndDate допустим только для серий");
        }

        requireValidRange(allDay, request.startDate(), startTime, request.endDate(), endTime);

        LocalDate seriesEndDate = kind == RecurrenceKind.NONE ? null : request.seriesEndDate();
        if (seriesEndDate != null && seriesEndDate.isBefore(request.startDate())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SERIES_END_BEFORE_START",
                    "Дата окончания серии не может быть раньше даты начала");
        }

        Event event = new Event();
        event.setSchedule(schedule);
        event.setTitle(request.title());
        event.setDescription(request.description());
        event.setLocation(request.location());
        event.setColor(request.color());
        event.setAllDay(allDay);
        event.setStartDate(request.startDate());
        event.setStartTime(startTime);
        event.setEndDate(request.endDate());
        event.setEndTime(endTime);
        event.setTzId(tzId);
        event.setRecurrenceKind(kind);
        event.setRrule(rrule);
        event.setSeriesEndDate(seriesEndDate);
        event.setCreatedBy(scheduleService.getUser(userId));

        Event saved = eventRepository.save(event);
        scheduleRepository.bumpVersion(scheduleId);

        Map<String, Object> createdDiff = new java.util.LinkedHashMap<>();
        createdDiff.put("created", true);
        createdDiff.put("title", saved.getTitle());
        createdDiff.put("start_date", saved.getStartDate());
        createdDiff.put("start_time", saved.getStartTime());
        createdDiff.put("end_date", saved.getEndDate());
        createdDiff.put("end_time", saved.getEndTime());
        createdDiff.put("all_day", saved.isAllDay());
        createdDiff.put("recurrence_kind", saved.getRecurrenceKind() != null ? saved.getRecurrenceKind().name() : null);
        changeRecorder.record(saved, userId, com.parity.domain.NotificationAction.CREATED, createdDiff, null);
        return EventResponse.of(saved);
    }

    @Transactional(readOnly = true)
    public List<EventResponse> list(Long userId, Long scheduleId) {
        requireActiveMembership(userId, scheduleId);
        return eventRepository.findByScheduleIdOrderByIdAsc(scheduleId).stream()
                .map(EventResponse::of)
                .toList();
    }

    @Transactional(readOnly = true)
    public EventResponse get(Long userId, Long eventId) {
        return EventResponse.of(getEventForUser(userId, eventId));
    }

    @Transactional
    public EventResponse update(Long userId, Long eventId, UpdateEventRequest request) {
        Event event = getEventForAdmin(userId, eventId);
        Map<String, Object> changes = request.changes();
        if (changes == null || changes.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMPTY_CHANGES",
                    "Пустой объект changes не допускается");
        }
        for (String key : changes.keySet()) {
            if ("allDay".equals(key)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "ALL_DAY_IMMUTABLE",
                        "Поле allDay не может быть изменено");
            }
            if (!PATCHABLE_FIELDS.contains(key)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "UNKNOWN_FIELD",
                        "Неизвестное поле: " + key);
            }
        }

        boolean allDay = event.isAllDay();

        String title = event.getTitle();
        if (changes.containsKey("title")) {
            title = parseString(changes, "title");
            if (title == null || title.isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FIELD_VALUE",
                        "Поле title обязательно и не может быть пустым");
            }
            requireLength("title", title, 200);
        }
        String description = event.getDescription();
        if (changes.containsKey("description")) {
            description = parseString(changes, "description");
            if (description != null) {
                requireLength("description", description, 2000);
            }
        }
        String location = event.getLocation();
        if (changes.containsKey("location")) {
            location = parseString(changes, "location");
            if (location != null) {
                requireLength("location", location, 200);
            }
        }
        String color = event.getColor();
        if (changes.containsKey("color")) {
            color = parseString(changes, "color");
            if (color != null) {
                requireLength("color", color, 20);
            }
        }

        LocalDate startDate = event.getStartDate();
        if (changes.containsKey("startDate")) {
            startDate = parseLocalDate(changes, "startDate");
            if (startDate == null) {
                throw invalidNull("startDate");
            }
        }
        LocalDate endDate = event.getEndDate();
        if (changes.containsKey("endDate")) {
            endDate = parseLocalDate(changes, "endDate");
            if (endDate == null) {
                throw invalidNull("endDate");
            }
        }

        LocalTime startTime = event.getStartTime();
        LocalTime endTime = event.getEndTime();
        String tzId = event.getTzId();
        if (allDay) {
            if (changes.containsKey("startTime") || changes.containsKey("endTime") || changes.containsKey("tzId")) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "ALL_DAY_FIELDS_FORBIDDEN",
                        "Для события на весь день поля startTime, endTime и tzId не допускаются");
            }
        } else {
            if (changes.containsKey("startTime")) {
                startTime = parseLocalTime(changes, "startTime");
                if (startTime == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "TIME_FIELDS_REQUIRED",
                            "Поле startTime обязательно для события с временем");
                }
            }
            if (changes.containsKey("endTime")) {
                endTime = parseLocalTime(changes, "endTime");
                if (endTime == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "TIME_FIELDS_REQUIRED",
                            "Поле endTime обязательно для события с временем");
                }
            }
            if (changes.containsKey("tzId")) {
                tzId = parseString(changes, "tzId");
                if (tzId == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "TIME_FIELDS_REQUIRED",
                            "Поле tzId обязательно для события с временем");
                }
                requireLength("tzId", tzId, 64);
                requireValidTimezone(tzId);
            }
        }
        requireValidRange(allDay, startDate, startTime, endDate, endTime);

        RecurrenceKind currentKind = event.getRecurrenceKind();
        RecurrenceKind kind = currentKind;
        boolean kindChanged = changes.containsKey("recurrenceKind");
        if (kindChanged) {
            Object value = changes.get("recurrenceKind");
            if (value == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                        "Поле recurrenceKind не может быть null");
            }
            try {
                kind = RecurrenceKind.valueOf(value.toString());
            } catch (IllegalArgumentException ex) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                        "Неизвестный тип повторения: " + value);
            }
            if (kind == RecurrenceKind.CUSTOM) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                        "Тип повторения CUSTOM недоступен через API");
            }
        }
        boolean structureChanged = kindChanged
                || changes.containsKey("intervalDays")
                || changes.containsKey("intervalWeeks")
                || changes.containsKey("weekdays");

        // Текущие параметры паттерна из rrule — наследуются, если не переданы в changes
        Integer intervalDays = null;
        Integer intervalWeeks = null;
        Set<DayOfWeek> weekdays = null;
        if (currentKind != RecurrenceKind.NONE && currentKind != RecurrenceKind.CUSTOM) {
            RruleCodec.Pattern current = RruleCodec.parse(event.getRrule());
            if (currentKind == RecurrenceKind.DAILY || currentKind == RecurrenceKind.EVERY_N_DAYS) {
                intervalDays = current.interval();
            } else {
                intervalWeeks = current.interval();
                weekdays = current.weekdays();
            }
        }
        if (changes.containsKey("intervalDays")) {
            intervalDays = parsePositiveInterval(changes, "intervalDays");
        }
        if (changes.containsKey("intervalWeeks")) {
            intervalWeeks = parsePositiveInterval(changes, "intervalWeeks");
        }
        if (changes.containsKey("weekdays")) {
            weekdays = parseWeekdays(changes.get("weekdays"));
        }

        LocalDate seriesEndDate = event.getSeriesEndDate();
        boolean seriesEndDateProvided = changes.containsKey("seriesEndDate");
        if (seriesEndDateProvided) {
            seriesEndDate = parseLocalDate(changes, "seriesEndDate");
        }

        String rrule = event.getRrule();
        if (kind == RecurrenceKind.NONE) {
            if (seriesEndDateProvided && seriesEndDate != null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                        "seriesEndDate допустим только для серий");
            }
            rrule = null;
            seriesEndDate = null;
        } else if (structureChanged) {
            if (currentKind == RecurrenceKind.CUSTOM && !kindChanged) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                        "Структуру повторения CUSTOM изменить нельзя; укажите структурный recurrenceKind");
            }
            rrule = buildRrule(kind, intervalDays, intervalWeeks, weekdays);
        }

        if (kind != RecurrenceKind.NONE && kind != RecurrenceKind.CUSTOM
                && (structureChanged || changes.containsKey("startDate"))) {
            requirePatternMatch(kind, startDate, weekdays);
        }
        if (kind != RecurrenceKind.NONE && seriesEndDate != null && seriesEndDate.isBefore(startDate)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SERIES_END_BEFORE_START",
                    "Дата окончания серии не может быть раньше даты начала");
        }

        Map<String, Object> oldValues = eventSnapshot(event);

        event.setTitle(title);
        event.setDescription(description);
        event.setLocation(location);
        event.setColor(color);
        event.setStartDate(startDate);
        event.setStartTime(startTime);
        event.setEndDate(endDate);
        event.setEndTime(endTime);
        event.setTzId(tzId);
        event.setRecurrenceKind(kind);
        event.setRrule(rrule);
        event.setSeriesEndDate(seriesEndDate);

        if (currentKind != RecurrenceKind.NONE && kind == RecurrenceKind.NONE) {
            for (EventException exception : exceptionRepository.findByEventIdIn(List.of(eventId))) {
                exceptionRepository.delete(exception);
            }
        }

        Event saved = eventRepository.save(event);
        scheduleRepository.bumpVersion(saved.getSchedule().getId());

        var diff = changeRecorder.fieldDiff(oldValues, eventSnapshot(saved));
        changeRecorder.recordNode(saved, userId, changeRecorder.resolveAction(diff), diff, null);
        return EventResponse.of(saved);
    }

    @Transactional
    public void delete(Long userId, Long eventId) {
        Event event = getEventForAdmin(userId, eventId);
        Long scheduleId = event.getSchedule().getId();
        // Явное удаление исключений (не полагаемся на DB-каскад): снимает pending-insert'ы
        // из контекста и не оставляет ссылок на удаляемый мастер
        List<com.parity.domain.EventException> exceptions =
                exceptionRepository.findByEventIdIn(List.of(eventId));
        exceptionRepository.deleteAll(exceptions);
        // сначала чистим историю изменений события (pending-строки этой же транзакции
        // держат ссылку на entity — после delete() flush упал бы с TransientPropertyValueException)
        changeRecorder.deleteForEvent(eventId);
        eventRepository.delete(event);
        scheduleRepository.bumpVersion(scheduleId);
        changeRecorder.recordDeleted(event, userId);
    }

    @Transactional(readOnly = true)
    public List<OccurrenceService.Occurrence> occurrences(Long userId, Long scheduleId, String from, String to) {
        requireActiveMembership(userId, scheduleId);
        LocalDate effectiveFrom = from != null ? parseDateParam("from", from)
                : occurrenceService.today(scheduleId);
        LocalDate effectiveTo = to != null ? parseDateParam("to", to)
                : effectiveFrom.plusMonths(1);
        return occurrenceService.range(scheduleId, effectiveFrom, effectiveTo);
    }

    @Transactional(readOnly = true)
    public List<OccurrenceService.Occurrence> todayOccurrences(Long userId, Long scheduleId) {
        requireActiveMembership(userId, scheduleId);
        return occurrenceService.todayOccurrences(scheduleId);
    }

    /** Снимок значений события по белому списку diff-полей (snake_case, как в sync). */
    private Map<String, Object> eventSnapshot(Event event) {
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

    private Event getEventForUser(Long userId, Long eventId) {
        Event event = requireEvent(eventId);
        requireActiveMembership(userId, event.getSchedule().getId());
        return event;
    }

    private Event getEventForAdmin(Long userId, Long eventId) {
        Event event = requireEvent(eventId);
        scheduleService.requireAdminAccess(userId, event.getSchedule().getId());
        return event;
    }

    private Event requireEvent(Long eventId) {
        return eventRepository.findById(eventId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Событие не найдено"));
    }

    private Membership requireActiveMembership(Long userId, Long scheduleId) {
        return membershipRepository.findByScheduleIdAndUserIdAndLeftAtIsNull(scheduleId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SCHEDULE_NOT_FOUND", "Расписание не найдено"));
    }

    private String buildRrule(RecurrenceKind kind, Integer intervalDays, Integer intervalWeeks, Set<DayOfWeek> weekdays) {
        try {
            return RruleCodec.build(kind, intervalDays, intervalWeeks, weekdays);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE", ex.getMessage());
        }
    }

    private void requirePatternMatch(RecurrenceKind kind, LocalDate startDate, Set<DayOfWeek> weekdays) {
        boolean matches = switch (kind) {
            case DAILY, EVERY_N_DAYS -> true;
            case WEEKDAYS -> RruleCodec.allWeekdays().contains(startDate.getDayOfWeek());
            case DAYS_EVERY_N_WEEKS -> weekdays != null && weekdays.contains(startDate.getDayOfWeek());
            default -> true;
        };
        if (!matches) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "START_DATE_NOT_MATCH_PATTERN",
                    "Дата начала не соответствует паттерну повторения");
        }
    }

    private void requireValidRange(boolean allDay, LocalDate startDate, LocalTime startTime,
                                   LocalDate endDate, LocalTime endTime) {
        boolean valid;
        if (allDay) {
            valid = !endDate.isBefore(startDate);
        } else {
            valid = endDate.isAfter(startDate)
                    || (endDate.isEqual(startDate) && endTime.isAfter(startTime));
        }
        if (!valid) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DATE_RANGE",
                    "Конец события не может быть раньше его начала");
        }
    }

    private void requireValidTimezone(String tzId) {
        try {
            ZoneId.of(tzId);
        } catch (DateTimeException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIMEZONE",
                    "Некорректный часовой пояс: " + tzId);
        }
    }

    private void requireLength(String field, String value, int max) {
        if (value.length() > max) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FIELD_VALUE",
                    "Поле " + field + " длиннее " + max + " символов");
        }
    }

    private ApiException invalidNull(String field) {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FIELD_VALUE",
                "Поле " + field + " не может быть null");
    }

    private String parseString(Map<String, Object> changes, String field) {
        Object value = changes.get(field);
        return value != null ? value.toString() : null;
    }

    private LocalDate parseLocalDate(Map<String, Object> changes, String field) {
        Object value = changes.get(field);
        if (value == null) {
            return null;
        }
        try {
            return LocalDate.parse(value.toString());
        } catch (DateTimeParseException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FIELD_VALUE",
                    "Некорректное значение поля " + field + ": " + value);
        }
    }

    private LocalTime parseLocalTime(Map<String, Object> changes, String field) {
        Object value = changes.get(field);
        if (value == null) {
            return null;
        }
        try {
            return LocalTime.parse(value.toString());
        } catch (DateTimeParseException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FIELD_VALUE",
                    "Некорректное значение поля " + field + ": " + value);
        }
    }

    private LocalDate parseDateParam(String field, String value) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FIELD_VALUE",
                    "Некорректное значение параметра " + field + ": " + value);
        }
    }

    private Integer parsePositiveInterval(Map<String, Object> changes, String field) {
        Object value = changes.get(field);
        if (value == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                    "Значение " + field + " не может быть null");
        }
        int parsed;
        try {
            parsed = value instanceof Number number ? number.intValue() : Integer.parseInt(value.toString());
        } catch (NumberFormatException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                    "Некорректное значение " + field + ": " + value);
        }
        if (parsed < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                    "Значение " + field + " должно быть не меньше 1");
        }
        return parsed;
    }

    private Set<DayOfWeek> parseWeekdays(Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Collection<?> items)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                    "weekdays должен быть списком дней недели");
        }
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        for (Object item : items) {
            if (item == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                        "weekdays не может содержать null");
            }
            try {
                days.add(DayOfWeek.valueOf(item.toString()));
            } catch (IllegalArgumentException ex) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RECURRENCE",
                        "Некорректный день недели: " + item);
            }
        }
        return days;
    }
}
