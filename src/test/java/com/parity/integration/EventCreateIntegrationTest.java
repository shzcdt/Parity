package com.parity.integration;

import com.parity.api.EventDtos.CreateEventRequest;
import com.parity.api.EventDtos.EventResponse;
import com.parity.domain.RecurrenceKind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class EventCreateIntegrationTest extends AbstractIntegrationTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 30);

    private Long admin;
    private Long scheduleId;

    @BeforeEach
    void setUp() {
        admin = newUser();
        scheduleId = newScheduleWithAdmin(admin);
    }

    @Test
    void timedSingleEventDefaultsTimezoneFromSchedule() {
        EventResponse response = createEvent(admin, scheduleId, timedSingle("Событие", LocalDate.of(2026, 12, 5)));

        assertThat(response.id()).isNotNull();
        assertThat(response.recurrenceKind()).isEqualTo("NONE");
        assertThat(response.rrule()).isNull();
        assertThat(response.seriesEndDate()).isNull();
        assertThat(response.tzId()).isEqualTo("Europe/Moscow"); // дефолт из расписания
        assertThat(eventService.list(admin, scheduleId)).hasSize(1);
    }

    @Test
    void biweeklyMondaySeriesAssemblesRrule() {
        EventResponse response = createEvent(admin, scheduleId,
                biweeklyMonday("Матанализ", MON, LocalDate.of(2027, 1, 31)));

        assertThat(response.rrule()).isEqualTo("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO");
        assertThat(response.seriesEndDate()).isEqualTo(LocalDate.of(2027, 1, 31));
        assertThat(response.recurrenceKind()).isEqualTo("DAYS_EVERY_N_WEEKS");
    }

    @Test
    void dailySeriesWithoutEndIsInfinite() {
        CreateEventRequest request = new CreateEventRequest("Дежурство", null, null, null, false,
                MON, LocalTime.of(9, 0), MON, LocalTime.of(10, 0),
                null, RecurrenceKind.DAILY, null, null, null, null);
        EventResponse response = createEvent(admin, scheduleId, request);

        assertThat(response.rrule()).isEqualTo("FREQ=DAILY");
        assertThat(response.seriesEndDate()).isNull();
    }

    @Test
    void allDayEventAcceptsDateRange() {
        EventResponse response = createEvent(admin, scheduleId,
                allDaySingle("Поездка", LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 6)));

        assertThat(response.allDay()).isTrue();
        assertThat(response.startTime()).isNull();
        assertThat(response.endTime()).isNull();
        assertThat(response.tzId()).isNull();
    }

    @Test
    void customKindIsRejected() {
        CreateEventRequest request = new CreateEventRequest("Импорт", null, null, null, false,
                MON, LocalTime.of(10, 0), MON, LocalTime.of(11, 30),
                null, RecurrenceKind.CUSTOM, null, null, null, null);
        assertApiCode(() -> createEvent(admin, scheduleId, request), "INVALID_RECURRENCE");
    }

    @Test
    void allDayForbidsTimeFields() {
        CreateEventRequest request = new CreateEventRequest("Поездка", null, null, null, true,
                MON, LocalTime.of(10, 0), MON, LocalTime.of(11, 30),
                null, RecurrenceKind.NONE, null, null, null, null);
        assertApiCode(() -> createEvent(admin, scheduleId, request), "ALL_DAY_FIELDS_FORBIDDEN");
    }

    @Test
    void timedEventRequiresTimeFields() {
        CreateEventRequest request = new CreateEventRequest("Событие", null, null, null, false,
                MON, null, MON, LocalTime.of(11, 30),
                null, RecurrenceKind.NONE, null, null, null, null);
        assertApiCode(() -> createEvent(admin, scheduleId, request), "TIME_FIELDS_REQUIRED");
    }

    @Test
    void weekdaysSeriesRequiresWorkdayAnchor() {
        // 28.11.2026 — суббота
        CreateEventRequest request = new CreateEventRequest("Работа", null, null, null, false,
                LocalDate.of(2026, 11, 28), LocalTime.of(10, 0), LocalDate.of(2026, 11, 28), LocalTime.of(11, 30),
                null, RecurrenceKind.WEEKDAYS, null, null, null, null);
        assertApiCode(() -> createEvent(admin, scheduleId, request), "START_DATE_NOT_MATCH_PATTERN");
    }

    @Test
    void daysEveryNWeeksRequiresAnchorInWeekdaySet() {
        // старт — вторник, а серия только по понедельникам
        CreateEventRequest request = new CreateEventRequest("Матанализ", null, null, null, false,
                LocalDate.of(2026, 12, 1), LocalTime.of(10, 0), LocalDate.of(2026, 12, 1), LocalTime.of(11, 30),
                null, RecurrenceKind.DAYS_EVERY_N_WEEKS, null, 2,
                EnumSet.of(DayOfWeek.MONDAY), null);
        assertApiCode(() -> createEvent(admin, scheduleId, request), "START_DATE_NOT_MATCH_PATTERN");
    }

    @Test
    void seriesEndBeforeStartRejected() {
        CreateEventRequest request = new CreateEventRequest("Матанализ", null, null, null, false,
                MON, LocalTime.of(10, 0), MON, LocalTime.of(11, 30),
                null, RecurrenceKind.DAILY, null, null, null, LocalDate.of(2026, 11, 1));
        assertApiCode(() -> createEvent(admin, scheduleId, request), "SERIES_END_BEFORE_START");
    }

    @Test
    void singleEventForbidsSeriesFields() {
        CreateEventRequest request = new CreateEventRequest("Событие", null, null, null, false,
                MON, LocalTime.of(10, 0), MON, LocalTime.of(11, 30),
                null, RecurrenceKind.NONE, null, null, null, LocalDate.of(2026, 12, 31));
        assertApiCode(() -> createEvent(admin, scheduleId, request), "INVALID_RECURRENCE");
    }

    @Test
    void everyNDaysRequiresPositiveInterval() {
        CreateEventRequest request = new CreateEventRequest("Событие", null, null, null, false,
                MON, LocalTime.of(10, 0), MON, LocalTime.of(11, 30),
                null, RecurrenceKind.EVERY_N_DAYS, 0, null, null, null);
        assertApiCode(() -> createEvent(admin, scheduleId, request), "INVALID_RECURRENCE");
    }

    @Test
    void invertedDateRangeRejected() {
        CreateEventRequest request = new CreateEventRequest("Событие", null, null, null, false,
                LocalDate.of(2026, 12, 5), LocalTime.of(10, 0), LocalDate.of(2026, 12, 4), LocalTime.of(11, 30),
                null, RecurrenceKind.NONE, null, null, null, null);
        assertApiCode(() -> createEvent(admin, scheduleId, request), "INVALID_DATE_RANGE");
    }

    @Test
    void sameDayEndTimeNotAfterStartTimeRejected() {
        CreateEventRequest request = new CreateEventRequest("Событие", null, null, null, false,
                MON, LocalTime.of(11, 30), MON, LocalTime.of(10, 0),
                null, RecurrenceKind.NONE, null, null, null, null);
        assertApiCode(() -> createEvent(admin, scheduleId, request), "INVALID_DATE_RANGE");
    }

    @Test
    void badTimezoneRejected() {
        CreateEventRequest request = new CreateEventRequest("Событие", null, null, null, false,
                MON, LocalTime.of(10, 0), MON, LocalTime.of(11, 30),
                "Mars/Olympus", RecurrenceKind.NONE, null, null, null, null);
        assertApiCode(() -> createEvent(admin, scheduleId, request), "INVALID_TIMEZONE");
    }

    @Test
    void scheduleVersionBumpedOnCreate() {
        long before = eventService.occurrences(admin, scheduleId, "2026-11-01", "2026-12-31").size();
        createEvent(admin, scheduleId, timedSingle("Событие", LocalDate.of(2026, 12, 20)));
        List<?> after = eventService.occurrences(admin, scheduleId, "2026-11-01", "2026-12-31");
        assertThat(after.size()).isEqualTo(before + 1);
    }
}
