package com.parity.integration;

import com.parity.api.EventDtos.EventResponse;
import com.parity.api.EventDtos.UpdateEventRequest;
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
class MasterPatchIntegrationTest extends AbstractIntegrationTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 30);

    private Long admin;
    private Long scheduleId;

    @BeforeEach
    void setUp() {
        admin = newUser();
        scheduleId = newScheduleWithAdmin(admin);
    }

    private EventResponse patch(Long eventId, Map<String, Object> changes) {
        return eventService.update(admin, eventId, new UpdateEventRequest(changes));
    }

    @Test
    void changesSemanticsSetClearAndAbsent() {
        Long eventId = createEvent(admin, scheduleId, new com.parity.api.EventDtos.CreateEventRequest(
                "Событие", "описание", "ауд. 305", null, false,
                MON, java.time.LocalTime.of(10, 0), MON, java.time.LocalTime.of(11, 30),
                null, com.parity.domain.RecurrenceKind.NONE, null, null, null, null)).id();

        Map<String, Object> changes = new java.util.HashMap<>();
        changes.put("title", "Новое название");
        changes.put("description", null); // null = очистить
        EventResponse updated = patch(eventId, changes);

        assertThat(updated.title()).isEqualTo("Новое название");
        assertThat(updated.description()).isNull();           // null = очистить
        assertThat(updated.location()).isEqualTo("ауд. 305"); // отсутствует = не трогать
    }

    @Test
    void emptyAndUnknownAndImmutableChangesRejected() {
        Long eventId = createEvent(admin, scheduleId, timedSingle("Событие", MON)).id();

        assertApiCode(() -> patch(eventId, Map.of()), "EMPTY_CHANGES");
        assertApiCode(() -> patch(eventId, Map.of("foo", "bar")), "UNKNOWN_FIELD");
        assertApiCode(() -> patch(eventId, Map.of("allDay", true)), "ALL_DAY_IMMUTABLE");
        assertApiCode(() -> patch(eventId, Map.of("startDate", "31.12.2026")), "INVALID_FIELD_VALUE");
    }

    @Test
    void recurrenceChangeRebuildsRrule() {
        Long eventId = createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, null)).id();

        EventResponse updated = patch(eventId, Map.of(
                "intervalWeeks", 1,
                "weekdays", List.of("MONDAY", "THURSDAY")));

        assertThat(updated.rrule()).isEqualTo("FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,TH");
        List<Occurrence> december = eventService.occurrences(admin, scheduleId, "2026-12-01", "2026-12-31");
        assertThat(december).extracting(Occurrence::occurrenceDate).containsExactly(
                LocalDate.of(2026, 12, 3), LocalDate.of(2026, 12, 7),
                LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 14),
                LocalDate.of(2026, 12, 17), LocalDate.of(2026, 12, 21),
                LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 28), LocalDate.of(2026, 12, 31));
    }

    @Test
    void recurrenceChangeRequiresAnchorInNewPattern() {
        Long eventId = createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, null)).id();
        assertApiCode(() -> patch(eventId, Map.of("weekdays", List.of("FRIDAY"))),
                "START_DATE_NOT_MATCH_PATTERN");
    }

    @Test
    void seriesToNoneDropsExceptions() {
        Long eventId = createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, null)).id();
        eventEditService.edit(admin, eventId, "2026-12-14", new com.parity.api.EventEditDtos.OccurrenceEditRequest(
                "THIS_OCCURRENCE", Map.of("startTime", "12:00")));
        eventEditService.cancel(admin, eventId, "2026-12-28");

        EventResponse updated = patch(eventId, Map.of("recurrenceKind", "NONE"));

        assertThat(updated.recurrenceKind()).isEqualTo("NONE");
        assertThat(updated.rrule()).isNull();
        assertThat(updated.seriesEndDate()).isNull();
        assertThat(exceptionRepository.findByEventIdIn(List.of(eventId))).isEmpty();

        // единственный экземпляр на startDate, статусы NORMAL
        List<Occurrence> occurrences = eventService.occurrences(admin, scheduleId, "2026-11-01", "2027-01-31");
        assertThat(occurrences).hasSize(1);
        assertThat(occurrences.get(0).occurrenceDate()).isEqualTo(MON);
        assertThat(occurrences.get(0).status()).isEqualTo(OccurrenceStatus.NORMAL);
    }

    @Test
    void noneToSeriesBuildsRruleFromCurrentStart() {
        Long eventId = createEvent(admin, scheduleId, timedSingle("Разовое", MON)).id();

        EventResponse updated = patch(eventId, Map.of(
                "recurrenceKind", "DAILY", "seriesEndDate", "2026-12-03"));

        assertThat(updated.rrule()).isEqualTo("FREQ=DAILY");
        List<Occurrence> occurrences = eventService.occurrences(admin, scheduleId, "2026-11-30", "2026-12-05");
        assertThat(occurrences).extracting(Occurrence::occurrenceDate).containsExactly(
                LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 3));
    }

    @Test
    void patchAffectsWholeSeriesIncludingExceptionInheritance() {
        Long eventId = createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, null)).id();
        // 14.12 переопределён только по времени — title наследуется
        eventEditService.edit(admin, eventId, "2026-12-14", new com.parity.api.EventEditDtos.OccurrenceEditRequest(
                "THIS_OCCURRENCE", Map.of("startTime", "12:00")));

        patch(eventId, Map.of("title", "Матанализ 2", "color", "#00FF00"));

        List<Occurrence> december = eventService.occurrences(admin, scheduleId, "2026-12-01", "2026-12-31");
        assertThat(december).extracting(Occurrence::title)
                .containsOnly("Матанализ 2");
        assertThat(december).extracting(Occurrence::color).containsOnly("#00FF00");
        // исключение по времени осталось
        Occurrence modified = december.stream()
                .filter(o -> o.occurrenceDate().equals(LocalDate.of(2026, 12, 14)))
                .findFirst().orElseThrow();
        assertThat(modified.startTime()).isEqualTo(java.time.LocalTime.of(12, 0));
    }

    @Test
    void seriesEndShrinksExpansion() {
        Long eventId = createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, null)).id();

        patch(eventId, Map.of("seriesEndDate", "2026-12-14"));

        List<Occurrence> occurrences = eventService.occurrences(admin, scheduleId, "2026-11-30", "2027-01-31");
        assertThat(occurrences).extracting(Occurrence::occurrenceDate)
                .containsExactly(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 14));
    }
}
