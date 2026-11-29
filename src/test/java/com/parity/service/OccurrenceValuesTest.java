package com.parity.service;

import com.parity.domain.Event;
import com.parity.domain.EventException;
import com.parity.domain.OccurrenceStatus;
import com.parity.domain.RecurrenceKind;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;

import static org.assertj.core.api.Assertions.assertThat;

class OccurrenceValuesTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 30);
    private static final LocalTime TEN = LocalTime.of(10, 0);
    private static final LocalTime ELEVEN_THIRTY = LocalTime.of(11, 30);

    private Event master(String title, LocalDate start, LocalDate end) {
        Event event = new Event();
        event.setTitle(title);
        event.setRecurrenceKind(RecurrenceKind.DAYS_EVERY_N_WEEKS);
        event.setRrule("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO");
        event.setStartDate(start);
        event.setEndDate(end);
        event.setStartTime(TEN);
        event.setEndTime(ELEVEN_THIRTY);
        event.setLocation("ауд. 305");
        event.setColor("#FF0000");
        return event;
    }

    private EventException exception(LocalDate occurrenceDate) {
        EventException ex = new EventException();
        ex.setOccurrenceDate(occurrenceDate);
        return ex;
    }

    @Test
    void noExceptionIsNormalWithInheritedEnd() {
        Event event = master("Матанализ", MON, MON);
        OccurrenceValues values = OccurrenceValues.of(event, LocalDate.of(2026, 12, 14), null);
        assertThat(values.status).isEqualTo(OccurrenceStatus.NORMAL);
        assertThat(values.changedFields).isEmpty();
        assertThat(values.startDate).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(values.startTime).isEqualTo(TEN);
        assertThat(values.endDate).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(values.endTime).isEqualTo(ELEVEN_THIRTY);
        assertThat(values.title).isEqualTo("Матанализ");
        assertThat(values.location).isEqualTo("ауд. 305");
        assertThat(values.color).isEqualTo("#FF0000");
    }

    @Test
    void multiDayDurationShiftsWithOccurrence() {
        Event event = master("Конференция", MON, LocalDate.of(2026, 12, 2));
        OccurrenceValues values = OccurrenceValues.of(event, LocalDate.of(2026, 12, 14), null);
        assertThat(values.startDate).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(values.endDate).isEqualTo(LocalDate.of(2026, 12, 16));
    }

    @Test
    void modifiedExceptionMarksChangedFields() {
        Event event = master("Матанализ", MON, MON);
        EventException ex = exception(LocalDate.of(2026, 12, 14));
        ex.setTitle("Матанализ (замена)");
        ex.setStartTime(LocalTime.of(12, 0));
        OccurrenceValues values = OccurrenceValues.of(event, LocalDate.of(2026, 12, 14), ex);
        assertThat(values.status).isEqualTo(OccurrenceStatus.MODIFIED);
        assertThat(values.changedFields).contains("TITLE", "START");
        assertThat(values.title).isEqualTo("Матанализ (замена)");
        assertThat(values.startTime).isEqualTo(LocalTime.of(12, 0));
        assertThat(values.endDate).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(values.endTime).isEqualTo(ELEVEN_THIRTY);
    }

    @Test
    void movedExceptionMarksMovedAndKeepsOccurrenceAnchor() {
        Event event = master("Матанализ", MON, MON);
        EventException ex = exception(LocalDate.of(2026, 12, 14));
        ex.setStartDate(LocalDate.of(2026, 12, 15));
        ex.setStartTime(LocalTime.of(9, 0));
        OccurrenceValues values = OccurrenceValues.of(event, LocalDate.of(2026, 12, 14), ex);
        assertThat(values.status).isEqualTo(OccurrenceStatus.MOVED);
        assertThat(values.startDate).isEqualTo(LocalDate.of(2026, 12, 15));
        assertThat(ex.getOccurrenceDate()).isEqualTo(LocalDate.of(2026, 12, 14));
    }

    @Test
    void cancelledExceptionKeepsResolvedValuesForDisplay() {
        Event event = master("Матанализ", MON, MON);
        EventException ex = exception(LocalDate.of(2026, 12, 14));
        ex.setCancelled(true);
        OccurrenceValues values = OccurrenceValues.of(event, LocalDate.of(2026, 12, 14), ex);
        assertThat(values.status).isEqualTo(OccurrenceStatus.CANCELLED);
        assertThat(values.startDate).isEqualTo(LocalDate.of(2026, 12, 14));
    }

    @Test
    void exceptionMatchingMasterIsRedundant() {
        Event event = master("Матанализ", MON, MON);
        EventException same = exception(LocalDate.of(2026, 12, 14));
        same.setTitle("Матанализ");
        assertThat(OccurrenceValues.redundant(event, same)).isTrue();

        EventException other = exception(LocalDate.of(2026, 12, 14));
        other.setStartTime(LocalTime.of(12, 0));
        assertThat(OccurrenceValues.redundant(event, other)).isFalse();

        EventException cancelled = exception(LocalDate.of(2026, 12, 14));
        cancelled.setCancelled(true);
        assertThat(OccurrenceValues.redundant(event, cancelled)).isFalse();
    }

    @Test
    void nullOverridesMeanInheritance() {
        Event event = master("Матанализ", MON, MON);
        EventException ex = exception(LocalDate.of(2026, 12, 14));
        OccurrenceValues values = OccurrenceValues.of(event, LocalDate.of(2026, 12, 14), ex);
        assertThat(values.status).isEqualTo(OccurrenceStatus.NORMAL);
        assertThat(values.title).isEqualTo("Матанализ");
    }
}
