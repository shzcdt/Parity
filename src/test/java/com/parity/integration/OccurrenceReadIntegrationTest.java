package com.parity.integration;

import com.parity.api.EventDtos.EventResponse;
import com.parity.domain.OccurrenceStatus;
import com.parity.domain.RecurrenceKind;
import com.parity.service.OccurrenceService.Occurrence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class OccurrenceReadIntegrationTest extends AbstractIntegrationTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 30);

    private Long admin;
    private Long scheduleId;

    @BeforeEach
    void setUp() {
        admin = newUser();
        scheduleId = newScheduleWithAdmin(admin);
    }

    private List<Occurrence> occurrences(String from, String to) {
        return eventService.occurrences(admin, scheduleId, from, to);
    }

    @Test
    void biweeklyGridExposedThroughRange() {
        createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, null));

        List<Occurrence> december = occurrences("2026-12-01", "2026-12-31");
        assertThat(december).extracting(Occurrence::occurrenceDate).containsExactly(
                LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 28));

        List<Occurrence> january = occurrences("2027-01-01", "2027-01-31");
        assertThat(january).extracting(Occurrence::occurrenceDate).containsExactly(
                LocalDate.of(2027, 1, 11), LocalDate.of(2027, 1, 25));
    }

    @Test
    void seriesEndDateLimitsExpansion() {
        createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, LocalDate.of(2026, 12, 14)));

        assertThat(occurrences("2026-12-20", "2027-01-31")).isEmpty();
        assertThat(occurrences("2026-11-30", "2026-12-14"))
                .extracting(Occurrence::occurrenceDate)
                .containsExactly(LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 14));
    }

    @Test
    void allDayOccurrencesCarryNullTimes() {
        createEvent(admin, scheduleId,
                allDaySingle("Поездка", LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 6)));

        List<Occurrence> december = occurrences("2026-12-01", "2026-12-31");
        assertThat(december).hasSize(1);
        Occurrence occurrence = december.get(0);
        assertThat(occurrence.allDay()).isTrue();
        assertThat(occurrence.startTime()).isNull();
        assertThat(occurrence.endTime()).isNull();
        assertThat(occurrence.status()).isEqualTo(OccurrenceStatus.NORMAL);
    }

    @Test
    void multipleEventsSortedByStartDate() {
        createEvent(admin, scheduleId, timedSingle("Позднее", LocalDate.of(2026, 12, 10)));
        createEvent(admin, scheduleId, timedSingle("Раннее", LocalDate.of(2026, 12, 2)));

        List<Occurrence> december = occurrences("2026-12-01", "2026-12-31");
        assertThat(december).extracting(Occurrence::startDate).containsExactly(
                LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 10));
    }

    @Test
    void cancelledOccurrenceHiddenFromRange() {
        EventResponse series = createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, null));
        eventEditService.cancel(admin, series.id(), "2026-12-14");

        List<Occurrence> december = occurrences("2026-12-01", "2026-12-31");
        assertThat(december).extracting(Occurrence::occurrenceDate)
                .containsExactly(LocalDate.of(2026, 12, 28));
    }

    @Test
    void movedExceptionVisibleEvenWhenMasterOutsideWindow() {
        // Серия с единственным экземпляром 30.11; переносим его на 20.12.
        EventResponse series = createEvent(admin, scheduleId, new com.parity.api.EventDtos.CreateEventRequest(
                "Разовая", null, null, null, false,
                MON, LocalTime.of(10, 0), MON, LocalTime.of(11, 30),
                null, RecurrenceKind.DAILY, null, null, null, MON));
        eventEditService.edit(admin, series.id(), "2026-11-30",
                new com.parity.api.EventEditDtos.OccurrenceEditRequest("THIS_OCCURRENCE",
                        java.util.Map.of("startDate", "2026-12-20", "startTime", "09:00")));

        // Окно 01–31.12 не пересекает мастера, но перенесённый экземпляр должен быть виден
        List<Occurrence> december = occurrences("2026-12-01", "2026-12-31");
        assertThat(december).hasSize(1);
        Occurrence moved = december.get(0);
        assertThat(moved.status()).isEqualTo(OccurrenceStatus.MOVED);
        assertThat(moved.startDate()).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(moved.startTime()).isEqualTo(LocalTime.of(9, 0));
    }

    @Test
    void modifiedOccurrenceExposesChangedFields() {
        EventResponse series = createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, null));
        eventEditService.edit(admin, series.id(), "2026-12-14",
                new com.parity.api.EventEditDtos.OccurrenceEditRequest("THIS_OCCURRENCE",
                        java.util.Map.of("startTime", "12:00", "location", "ауд. 412")));

        List<Occurrence> december = occurrences("2026-12-01", "2026-12-31");
        Occurrence modified = december.stream()
                .filter(o -> o.occurrenceDate().equals(LocalDate.of(2026, 12, 14)))
                .findFirst().orElseThrow();
        assertThat(modified.status()).isEqualTo(OccurrenceStatus.MODIFIED);
        assertThat(modified.changedFields()).contains("START", "LOCATION");
        assertThat(modified.startTime()).isEqualTo(LocalTime.of(12, 0));
        assertThat(modified.location()).isEqualTo("ауд. 412");

        // соседний экземпляр не задет
        Occurrence untouched = december.stream()
                .filter(o -> o.occurrenceDate().equals(LocalDate.of(2026, 12, 28)))
                .findFirst().orElseThrow();
        assertThat(untouched.status()).isEqualTo(OccurrenceStatus.NORMAL);
        assertThat(untouched.location()).isEqualTo("ауд. 305");
    }
}
