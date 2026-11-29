package com.parity.service;

import com.parity.domain.Event;
import com.parity.domain.RecurrenceKind;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RecurrenceExpanderTest {

    /** Понедельник — якорь большинства фикстур. */
    private static final LocalDate MON = LocalDate.of(2026, 11, 30);

    private Event series(RecurrenceKind kind, String rrule, LocalDate startDate, LocalDate seriesEnd) {
        Event event = new Event();
        event.setRecurrenceKind(kind);
        event.setRrule(rrule);
        event.setStartDate(startDate);
        event.setSeriesEndDate(seriesEnd);
        return event;
    }

    private Event biweeklyMonday() {
        return series(RecurrenceKind.DAYS_EVERY_N_WEEKS,
                "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO", MON, null);
    }

    @Test
    void biweeklyMondayHitsEveryOtherWeek() {
        Event event = biweeklyMonday();
        List<LocalDate> dates = RecurrenceExpander.expand(event, MON, LocalDate.of(2026, 12, 31));
        assertThat(dates).containsExactly(
                LocalDate.of(2026, 11, 30),
                LocalDate.of(2026, 12, 14),
                LocalDate.of(2026, 12, 28));
        assertThat(dates).doesNotContain(
                LocalDate.of(2026, 12, 7),
                LocalDate.of(2026, 12, 21));
    }

    @Test
    void biweeklyGridAnchoredToStartWeek() {
        Event event = series(RecurrenceKind.DAYS_EVERY_N_WEEKS,
                "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO", LocalDate.of(2026, 12, 7), null);
        List<LocalDate> dates = RecurrenceExpander.expand(event, MON, LocalDate.of(2026, 12, 31));
        assertThat(dates).containsExactly(LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 21));
    }

    @Test
    void matchesRespectsAnchorAndSeriesEnd() {
        Event event = series(RecurrenceKind.DAYS_EVERY_N_WEEKS,
                "FREQ=WEEKLY;INTERVAL=2;BYDAY=MO", MON, LocalDate.of(2026, 12, 14));
        assertThat(RecurrenceExpander.matches(event, LocalDate.of(2026, 11, 23))).isFalse();
        assertThat(RecurrenceExpander.matches(event, MON)).isTrue();
        assertThat(RecurrenceExpander.matches(event, LocalDate.of(2026, 12, 7))).isFalse();
        assertThat(RecurrenceExpander.matches(event, LocalDate.of(2026, 12, 14))).isTrue();
        assertThat(RecurrenceExpander.matches(event, LocalDate.of(2026, 12, 28))).isFalse();
    }

    @Test
    void everyNDaysStepsFromAnchor() {
        Event event = series(RecurrenceKind.EVERY_N_DAYS,
                "FREQ=DAILY;INTERVAL=3", MON, null);
        assertThat(RecurrenceExpander.expand(event, MON, LocalDate.of(2026, 12, 10))).containsExactly(
                LocalDate.of(2026, 11, 30),
                LocalDate.of(2026, 12, 3),
                LocalDate.of(2026, 12, 6),
                LocalDate.of(2026, 12, 9));
        assertThat(RecurrenceExpander.matches(event, LocalDate.of(2026, 12, 5))).isFalse();
        assertThat(RecurrenceExpander.matches(event, LocalDate.of(2026, 12, 6))).isTrue();
    }

    @Test
    void weekdaysSeriesProducesWorkdaysOnly() {
        Event event = series(RecurrenceKind.WEEKDAYS,
                "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR", MON, null);
        List<LocalDate> dates = RecurrenceExpander.expand(event, MON, LocalDate.of(2026, 12, 6));
        assertThat(dates).containsExactly(
                LocalDate.of(2026, 11, 30),
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 2),
                LocalDate.of(2026, 12, 3),
                LocalDate.of(2026, 12, 4));
    }

    @Test
    void twoWeekdaysWeeklyProduceBothDaysInIsoOrder() {
        Event event = series(RecurrenceKind.DAYS_EVERY_N_WEEKS,
                "FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,TH", MON, null);
        assertThat(RecurrenceExpander.expand(event, MON, LocalDate.of(2026, 12, 11))).containsExactly(
                LocalDate.of(2026, 11, 30),
                LocalDate.of(2026, 12, 3),
                LocalDate.of(2026, 12, 7),
                LocalDate.of(2026, 12, 10));
    }

    @Test
    void windowInsideSeriesEqualsFilterOfFullExpansion() {
        Event event = biweeklyMonday();
        List<LocalDate> full = RecurrenceExpander.expand(event, MON, LocalDate.of(2027, 3, 1));
        LocalDate from = LocalDate.of(2027, 1, 1);
        LocalDate to = LocalDate.of(2027, 2, 15);
        List<LocalDate> windowed = RecurrenceExpander.expand(event, from, to);
        List<LocalDate> filtered = full.stream()
                .filter(d -> !d.isBefore(from) && !d.isAfter(to))
                .toList();
        assertThat(windowed).isEqualTo(filtered);
    }

    @Test
    void singleEventExpandsToItsDateInsideWindowOnly() {
        Event event = series(RecurrenceKind.NONE, null, LocalDate.of(2026, 12, 5), null);
        assertThat(RecurrenceExpander.expand(event, MON, LocalDate.of(2026, 12, 31)))
                .containsExactly(LocalDate.of(2026, 12, 5));
        assertThat(RecurrenceExpander.expand(event, LocalDate.of(2026, 12, 6), LocalDate.of(2026, 12, 31)))
                .isEmpty();
        assertThat(RecurrenceExpander.matches(event, LocalDate.of(2026, 12, 5))).isTrue();
        assertThat(RecurrenceExpander.matches(event, LocalDate.of(2026, 12, 4))).isFalse();
    }

    @Test
    void expansionClipsToSeriesEndDate() {
        Event event = series(RecurrenceKind.DAILY,
                "FREQ=DAILY", MON, LocalDate.of(2026, 12, 2));
        assertThat(RecurrenceExpander.expand(event, MON, LocalDate.of(2026, 12, 10))).containsExactly(
                LocalDate.of(2026, 11, 30),
                LocalDate.of(2026, 12, 1),
                LocalDate.of(2026, 12, 2));
    }

    @Test
    void emptyWindowAndInvertedRangeGiveNothing() {
        Event event = biweeklyMonday();
        assertThat(RecurrenceExpander.expand(event,
                LocalDate.of(2026, 12, 31), LocalDate.of(2026, 11, 30))).isEmpty();
        assertThat(RecurrenceExpander.expand(event,
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 20))).isEmpty();
    }
}
