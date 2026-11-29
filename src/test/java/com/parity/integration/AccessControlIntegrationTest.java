package com.parity.integration;

import com.parity.api.EventEditDtos.OccurrenceEditRequest;
import com.parity.domain.OccurrenceStatus;
import com.parity.service.OccurrenceService.Occurrence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class AccessControlIntegrationTest extends AbstractIntegrationTest {

    private Long admin;
    private Long student;
    private Long outsider;
    private Long scheduleId;
    private Long seriesId;

    @BeforeEach
    void setUp() {
        admin = newUser();
        scheduleId = newScheduleWithAdmin(admin);
        student = newUser();
        addStudent(scheduleId, student);
        outsider = newUser(); // не вступал в расписание
        seriesId = createEvent(admin, scheduleId, biweeklyMonday("Матанализ", LocalDate.of(2026, 11, 30), null)).id();
    }

    @Test
    void studentCanReadButNotMutate() {
        // чтение доступно
        List<Occurrence> occurrences = eventService.occurrences(student, scheduleId, "2026-12-01", "2026-12-31");
        assertThat(occurrences).hasSize(2);

        // мутации — нет
        assertApiCode(() -> eventService.create(student, scheduleId, timedSingle("X", LocalDate.of(2026, 12, 5))),
                "ADMIN_REQUIRED");
        assertApiCode(() -> eventService.update(student, seriesId,
                new com.parity.api.EventDtos.UpdateEventRequest(Map.of("title", "Взлом"))),
                "ADMIN_REQUIRED");
        assertApiCode(() -> eventEditService.edit(student, seriesId, "2026-12-14",
                new OccurrenceEditRequest("THIS_OCCURRENCE", Map.of("startTime", "12:00"))),
                "ADMIN_REQUIRED");
        assertApiCode(() -> eventEditService.cancel(student, seriesId, "2026-12-14"),
                "ADMIN_REQUIRED");
        assertApiCode(() -> eventService.delete(student, seriesId), "ADMIN_REQUIRED");
    }

    @Test
    void outsiderSeesNothingBut404() {
        // существование расписания не раскрывается: 404 вместо 403
        assertApiCode(() -> eventService.get(outsider, seriesId), "SCHEDULE_NOT_FOUND");
        assertApiCode(() -> eventService.occurrences(outsider, scheduleId, "2026-12-01", "2026-12-31"),
                "SCHEDULE_NOT_FOUND");
        assertApiCode(() -> eventService.list(outsider, scheduleId), "SCHEDULE_NOT_FOUND");
        assertApiCode(() -> eventService.create(outsider, scheduleId, timedSingle("X", LocalDate.of(2026, 12, 5))),
                "SCHEDULE_NOT_FOUND");
        assertApiCode(() -> eventEditService.cancel(outsider, seriesId, "2026-12-14"),
                "SCHEDULE_NOT_FOUND");
    }

    @Test
    void nonExistingEventGivesEventNotFoundForMember() {
        assertApiCode(() -> eventService.get(student, 999_999L), "EVENT_NOT_FOUND");
    }

    @Test
    void adminDeleteRemovesSeriesWithExceptions() {
        eventEditService.cancel(admin, seriesId, "2026-12-14");
        eventService.delete(admin, seriesId);

        assertApiCode(() -> eventService.get(admin, seriesId), "EVENT_NOT_FOUND");
        assertThat(exceptionRepository.findByEventIdIn(List.of(seriesId))).isEmpty();
        assertThat(eventService.occurrences(admin, scheduleId, "2026-11-01", "2027-01-31")).isEmpty();
    }

    @Test
    void afterLeavingStudentLosesReadAccess() {
        scheduleService.leave(student, scheduleId);
        assertApiCode(() -> eventService.occurrences(student, scheduleId, "2026-12-01", "2026-12-31"),
                "SCHEDULE_NOT_FOUND");
    }
}
