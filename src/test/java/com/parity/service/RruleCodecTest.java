package com.parity.service;

import com.parity.domain.RecurrenceKind;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.util.EnumSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RruleCodecTest {

    @Test
    void buildDaily() {
        assertThat(RruleCodec.build(RecurrenceKind.DAILY, null, null, null)).isEqualTo("FREQ=DAILY");
    }

    @Test
    void buildEveryNDays() {
        assertThat(RruleCodec.build(RecurrenceKind.EVERY_N_DAYS, 3, null, null))
                .isEqualTo("FREQ=DAILY;INTERVAL=3");
    }

    @Test
    void buildWeekdays() {
        assertThat(RruleCodec.build(RecurrenceKind.WEEKDAYS, null, null, null))
                .isEqualTo("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR");
    }

    @Test
    void buildDaysEveryNWeeks_singleDay() {
        assertThat(RruleCodec.build(RecurrenceKind.DAYS_EVERY_N_WEEKS, null, 2, EnumSet.of(DayOfWeek.MONDAY)))
                .isEqualTo("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO");
    }

    @Test
    void buildDaysEveryNWeeks_daysOrderedIso() {
        String rrule = RruleCodec.build(RecurrenceKind.DAYS_EVERY_N_WEEKS, null, 1,
                EnumSet.of(DayOfWeek.THURSDAY, DayOfWeek.MONDAY));
        assertThat(rrule).isEqualTo("FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,TH");
    }

    @Test
    void parseRoundTrip() {
        for (RecurrenceKind kind : Set.of(RecurrenceKind.DAILY, RecurrenceKind.WEEKDAYS,
                RecurrenceKind.EVERY_N_DAYS, RecurrenceKind.DAYS_EVERY_N_WEEKS)) {
            String rrule = switch (kind) {
                case DAILY -> RruleCodec.build(kind, null, null, null);
                case EVERY_N_DAYS -> RruleCodec.build(kind, 5, null, null);
                case WEEKDAYS -> RruleCodec.build(kind, null, null, null);
                default -> RruleCodec.build(kind, null, 3, EnumSet.of(DayOfWeek.MONDAY, DayOfWeek.FRIDAY));
            };
            RruleCodec.Pattern pattern = RruleCodec.parse(rrule);
            switch (kind) {
                case DAILY -> {
                    assertThat(pattern.freq()).isEqualTo("DAILY");
                    assertThat(pattern.interval()).isEqualTo(1);
                    assertThat(pattern.weekdays()).isEmpty();
                }
                case EVERY_N_DAYS -> {
                    assertThat(pattern.freq()).isEqualTo("DAILY");
                    assertThat(pattern.interval()).isEqualTo(5);
                }
                case WEEKDAYS -> assertThat(pattern.weekdays()).isEqualTo(RruleCodec.allWeekdays());
                default -> {
                    assertThat(pattern.freq()).isEqualTo("WEEKLY");
                    assertThat(pattern.interval()).isEqualTo(3);
                    assertThat(pattern.weekdays()).containsExactly(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);
                }
            }
        }
    }

    @Test
    void parseToleratesUnknownPartsAndDefaultsInterval() {
        RruleCodec.Pattern pattern = RruleCodec.parse("FREQ=WEEKLY;WKST=MO;BYDAY=SU");
        assertThat(pattern.interval()).isEqualTo(1);
        assertThat(pattern.weekdays()).containsExactly(DayOfWeek.SUNDAY);
    }

    @Test
    void parseWithoutFreqThrows() {
        assertThatThrownBy(() -> RruleCodec.parse("INTERVAL=2"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void buildRejectsBadIntervals() {
        assertThatThrownBy(() -> RruleCodec.build(RecurrenceKind.EVERY_N_DAYS, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RruleCodec.build(RecurrenceKind.EVERY_N_DAYS, 0, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RruleCodec.build(RecurrenceKind.DAYS_EVERY_N_WEEKS, null, 0, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void buildRejectsEmptyWeekdays() {
        assertThatThrownBy(() -> RruleCodec.build(RecurrenceKind.DAYS_EVERY_N_WEEKS, null, 2, EnumSet.noneOf(DayOfWeek.class)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void allWeekdaysAreMondayToFriday() {
        assertThat(RruleCodec.allWeekdays()).containsExactly(
                DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY);
    }
}
