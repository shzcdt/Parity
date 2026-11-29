package com.parity.service;

import com.parity.domain.Event;
import com.parity.domain.EventException;
import com.parity.domain.OccurrenceStatus;
import com.parity.repository.EventExceptionRepository;
import com.parity.repository.EventRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class OccurrenceService {

    public record Occurrence(
            Long eventId,
            LocalDate occurrenceDate,
            String title,
            LocalDate startDate,
            Object startTime,
            LocalDate endDate,
            Object endTime,
            String location,
            String color,
            boolean allDay,
            String tzId,
            String recurrenceKind,
            OccurrenceStatus status,
            List<String> changedFields) {
    }

    private final EventRepository eventRepository;
    private final EventExceptionRepository exceptionRepository;
    private final ScheduleRepository scheduleRepository;

    public OccurrenceService(EventRepository eventRepository,
                              EventExceptionRepository exceptionRepository,
                              ScheduleRepository scheduleRepository) {
        this.eventRepository = eventRepository;
        this.exceptionRepository = exceptionRepository;
        this.scheduleRepository = scheduleRepository;
    }

    @Transactional(readOnly = true)
    public List<Occurrence> range(Long scheduleId, LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RANGE", "Конец диапазона раньше начала");
        }
        List<Event> events = eventRepository.findOverlapping(scheduleId, from, to);

        // Готовим исключения всех событий одной пачкой (без N+1)
        Map<Long, Map<LocalDate, EventException>> exceptionsByEvent = new HashMap<>();
        Set<Long> eventIds = new HashSet<>();
        for (Event event : events) {
            eventIds.add(event.getId());
        }
        if (!eventIds.isEmpty()) {
            for (EventException exception : exceptionRepository.findByEventIdIn(List.copyOf(eventIds))) {
                exceptionsByEvent
                        .computeIfAbsent(exception.getEvent().getId(), id -> new HashMap<>())
                        .put(exception.getOccurrenceDate(), exception);
            }
        }

        List<Occurrence> result = new ArrayList<>();
        for (Event event : events) {
            Map<LocalDate, EventException> exceptions = exceptionsByEvent.getOrDefault(event.getId(), Map.of());
            for (LocalDate date : RecurrenceExpander.expand(event, from, to)) {
                EventException exception = exceptions.get(date);
                if (exception != null && exception.isCancelled()) {
                    continue;
                }
                result.add(toOccurrence(event, date, exception));
            }
        }

        // Перенесённые в диапазон исключения серий, чьи мастера не пересекают диапазон.
        for (EventException exception : exceptionRepository.findMovedIntoRange(scheduleId, from, to)) {
            Event event = exception.getEvent();
            result.add(toOccurrence(event, exception.getOccurrenceDate(), exception));
        }

        result.sort((a, b) -> {
            int byDate = a.startDate().compareTo(b.startDate());
            if (byDate != 0) {
                return byDate;
            }
            return a.eventId().compareTo(b.eventId());
        });
        return result;
    }

    @Transactional(readOnly = true)
    public LocalDate today(Long scheduleId) {
        String timezone = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SCHEDULE_NOT_FOUND", "Расписание не найдено"))
                .getTimezone();
        return LocalDate.now(java.time.ZoneId.of(timezone));
    }

    @Transactional(readOnly = true)
    public List<Occurrence> todayOccurrences(Long scheduleId) {
        LocalDate today = today(scheduleId);
        return range(scheduleId, today, today);
    }

    private Occurrence toOccurrence(Event event, LocalDate date, EventException exception) {
        OccurrenceValues values = OccurrenceValues.of(event, date, exception);
        return new Occurrence(
                event.getId(),
                date,
                values.title,
                values.startDate,
                event.isAllDay() ? null : values.startTime,
                values.endDate,
                event.isAllDay() ? null : values.endTime,
                values.location,
                values.color,
                event.isAllDay(),
                event.getTzId(),
                event.getRecurrenceKind().name(),
                values.status,
                values.changedFields);
    }
}
