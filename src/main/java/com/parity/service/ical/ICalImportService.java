package com.parity.service.ical;

import com.parity.api.ICalDtos.*;
import com.parity.domain.*;
import com.parity.repository.EventExceptionRepository;
import com.parity.repository.EventRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.service.EventChangeRecorder;
import com.parity.service.ScheduleService;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.*;

/**
 * Импорт расписания: validate → preview → confirm (PROJECT.md §13).
 * Preview и confirm пересчитывают один и тот же файл — состояние между ними
 * не хранится (stateless). Apply атомарен: файл применён целиком или не применён.
 * Ошибки per-event собираются mapper'ом (не fail-fast), SKIPPED не применяются.
 * Импорт — всегда дайджест: все созданные события получают общий edit_batch_id (§12).
 */
@Service
public class ICalImportService {

    private final ScheduleService scheduleService;
    private final EventRepository eventRepository;
    private final EventExceptionRepository eventExceptionRepository;
    private final ScheduleRepository scheduleRepository;
    private final EventChangeRecorder changeRecorder;

    public ICalImportService(ScheduleService scheduleService,
                             EventRepository eventRepository,
                             EventExceptionRepository eventExceptionRepository,
                             ScheduleRepository scheduleRepository,
                             EventChangeRecorder changeRecorder) {
        this.scheduleService = scheduleService;
        this.scheduleRepository = scheduleRepository;
        this.eventRepository = eventRepository;
        this.eventExceptionRepository = eventExceptionRepository;
        this.changeRecorder = changeRecorder;
    }

    @Transactional(readOnly = true)
    public PreviewResponse preview(Long userId, Long scheduleId, byte[] bodyBytes) {
        requireAdmin(userId, scheduleId);
        ZoneId zone = calendarZone(scheduleId);
        ICalImportMapper.ImportPreview preview =
                ICalImportMapper.preview(new String(bodyBytes, StandardCharsets.UTF_8), zone);
        List<PreviewReport> reports = preview.reports().stream()
                .map(r -> new PreviewReport(
                        r.parsed() == null ? null : r.parsed().uid(),
                        r.parsed() == null ? null : r.parsed().summary(),
                        r.status().name(),
                        r.reason()))
                .toList();
        return new PreviewResponse(preview.okCount(), preview.customCount(), preview.skippedCount(),
                reports, preview.warnings());
    }

    @Transactional
    public ConfirmResponse confirm(Long userId, Long scheduleId, byte[] bodyBytes) {
        ScheduleService.ScheduleAccess access = requireAdmin(userId, scheduleId);
        Schedule schedule = access.schedule();
        ZoneId zone = calendarZone(scheduleId);
        ICalImportMapper.ParsedCalendar parsed =
                ICalImportMapper.parse(new String(bodyBytes, StandardCharsets.UTF_8), zone);

        UUID batchId = UUID.randomUUID();
        List<ConfirmReport> reports = new ArrayList<>();
        int created = 0;
        int skipped = 0;
        int exceptionCount = 0;

        // группировка: uid ICS → мастер + его модификации
        Map<String, List<ICalImportMapper.ParsedEvent>> groups = new LinkedHashMap<>();
        for (ICalImportMapper.ParsedEvent e : parsed.events()) {
            groups.computeIfAbsent(e.uid(), k -> new ArrayList<>()).add(e);
        }

        for (Map.Entry<String, List<ICalImportMapper.ParsedEvent>> entry : groups.entrySet()) {
            List<ICalImportMapper.ParsedEvent> group = entry.getValue();
            ICalImportMapper.ParsedEvent master = group.stream()
                    .filter(e -> !e.hasRecurrenceId()).findFirst().orElse(null);
            List<ICalImportMapper.ParsedEvent> modifications =
                    group.stream().filter(ICalImportMapper.ParsedEvent::hasRecurrenceId).toList();

            if (master == null) {
                // mapper уже предупредил о группе без мастера; пропускаем
                skipped++;
                reports.add(new ConfirmReport(entry.getKey(), null, "SKIPPED",
                        "есть RECURRENCE-ID, но нет мастер-события"));
                continue;
            }
            UUID uid = ICalRuleResolver.uidFromIcsUid(master.uid());

            var existing = eventRepository.findByUid(uid);
            if (existing.isPresent() && existing.get().getDeletedAt() == null
                    && existing.get().getSchedule().getId().equals(schedule.getId())) {
                skipped++;
                reports.add(new ConfirmReport(master.uid(), master.summary(), "SKIPPED",
                        "событие уже существует в расписании"));
                continue;
            }

            Event event = toMasterEvent(master, schedule, uid, userId);
            Event saved = eventRepository.save(event);
            changeRecorder.record(saved, userId, NotificationAction.CREATED,
                    Map.of("created", true, "import", true, "title", saved.getTitle()), batchId);
            created++;

            for (ICalImportMapper.ParsedEvent modification : modifications) {
                EventException exception = toException(saved, master, modification);
                eventExceptionRepository.save(exception);
                exceptionCount++;
            }
            reports.add(new ConfirmReport(master.uid(), master.summary(),
                    saved.getRecurrenceKind() == RecurrenceKind.CUSTOM ? "CUSTOM" : "CREATED", null));
        }

        scheduleRepository.bumpVersion(scheduleId);
        return new ConfirmResponse(created, skipped, exceptionCount, reports, parsed.warnings());
    }

    // --- helpers ---

    private Event toMasterEvent(ICalImportMapper.ParsedEvent parsed, Schedule schedule, UUID uid, Long userId) {
        Event event = new Event();
        event.setUid(uid);
        event.setSchedule(schedule);
        // автор импорта — админ, выполняющий confirm
        event.setCreatedBy(scheduleService.getUser(userId));
        event.setTitle(parsed.summary() == null ? "Без названия" : parsed.summary());
        event.setDescription(parsed.description());
        event.setLocation(parsed.location());
        event.setAllDay(parsed.allDay());
        event.setStartDate(parsed.startDate());
        event.setEndDate(parsed.endDate());
        if (parsed.allDay()) {
            event.setTzId(null);
        } else {
            event.setStartTime(parsed.startTime());
            event.setEndTime(parsed.endTime());
            event.setTzId(parsed.tzId() != null ? parsed.tzId() : schedule.getTimezone());
        }
        if (parsed.rrule() != null && !parsed.rrule().isBlank()) {
            ICalRuleResolver.Resolved resolved = ICalRuleResolver.resolve(parsed.rrule());
            if (ICalRuleResolver.isCustom(parsed.rrule()) || resolved.kind() == RecurrenceKind.CUSTOM) {
                event.setRecurrenceKind(RecurrenceKind.CUSTOM);
            } else {
                // параметры (интервалы/дни) уже «вшиты» в raw-rrule — отдельных колонок у Event нет
                event.setRecurrenceKind(resolved.kind());
            }
            event.setRrule(parsed.rrule());
            event.setSeriesEndDate(parsed.seriesEndDate());
        } else {
            event.setRecurrenceKind(RecurrenceKind.NONE);
        }
        return event;
    }

    private EventException toException(Event master, ICalImportMapper.ParsedEvent masterParsed,
                                       ICalImportMapper.ParsedEvent modification) {
        EventException exception = new EventException();
        exception.setUid(UUID.randomUUID());
        exception.setEvent(master);
        exception.setOccurrenceDate(modification.recurrenceId());
        exception.setCancelled(modification.cancelled());
        // NULL = наследовать от мастера (§13: перекрытия только по заданным полям)
        if (modification.summary() != null) {
            exception.setTitle(modification.summary());
        }
        if (modification.startDate() != null) {
            exception.setStartDate(modification.startDate());
        }
        if (modification.endDate() != null) {
            exception.setEndDate(modification.endDate());
        }
        if (!modification.allDay()) {
            if (modification.startTime() != null) {
                exception.setStartTime(modification.startTime());
            }
            if (modification.endTime() != null) {
                exception.setEndTime(modification.endTime());
            }
        }
        if (modification.location() != null) {
            exception.setLocation(modification.location());
        }
        return exception;
    }

    private ScheduleService.ScheduleAccess requireAdmin(Long userId, Long scheduleId) {
        return scheduleService.requireAdminAccess(userId, scheduleId);
    }

    private ZoneId calendarZone(Long scheduleId) {
        String tz = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SCHEDULE_NOT_FOUND", "Расписание не найдено"))
                .getTimezone();
        return ZoneId.of(tz);
    }
}
