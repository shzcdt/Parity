package com.parity.service.ical;

import com.parity.service.ical.ICalImportMapper.EventReport;
import com.parity.service.ical.ICalImportMapper.ImportPreview;
import com.parity.service.ical.ICalImportMapper.ParsedEvent;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ICalImportMapperTest {

    private static final ZoneId ZONE = ZoneId.of("Europe/Moscow");

    private static String wrap(String events) {
        return "BEGIN:VCALENDAR\r\n"
                + "VERSION:2.0\r\n"
                + "PRODID:-//Test//RU\r\n"
                + "X-WR-TIMEZONE:" + ZONE.getId() + "\r\n"
                + events
                + "END:VCALENDAR\r\n";
    }

    private static String timedEvent(String extra) {
        return "BEGIN:VEVENT\r\n"
                + "UID:e1@test\r\n"
                + "DTSTAMP:20260101T000000Z\r\n"
                + "SUMMARY:Встреча\r\n"
                + "DTSTART;TZID=Europe/Moscow:20260105T100000\r\n"
                + "DTEND;TZID=Europe/Moscow:20260105T110000\r\n"
                + extra
                + "END:VEVENT\r\n";
    }

    // --- round-trip: single events ---

    @Test
    void singleTimedEvent_parsesFields() {
        ImportPreview preview = ICalImportMapper.preview(wrap(timedEvent("")), ZONE);
        assertThat(preview.okCount()).isEqualTo(1);
        assertThat(preview.skippedCount()).isZero();
        assertThat(preview.customCount()).isZero();

        ParsedEvent event = preview.reports().get(0).parsed();
        assertThat(event.uid()).isEqualTo("e1@test");
        assertThat(event.summary()).isEqualTo("Встреча");
        assertThat(event.allDay()).isFalse();
        assertThat(event.startDate()).isEqualTo(LocalDate.of(2026, 1, 5));
        assertThat(event.startTime()).isEqualTo(LocalTime.of(10, 0));
        assertThat(event.endDate()).isEqualTo(LocalDate.of(2026, 1, 5));
        assertThat(event.endTime()).isEqualTo(LocalTime.of(11, 0));
        assertThat(event.tzId()).isEqualTo("Europe/Moscow");
        assertThat(event.rrule()).isNull();
        assertThat(event.hasRecurrenceId()).isFalse();
    }

    @Test
    void singleAllDayEvent_parsesExclusiveEndDate() {
        String body = wrap("""
                BEGIN:VEVENT
                UID:ad@test
                DTSTAMP:20260101T000000Z
                SUMMARY:Отпуск
                DTSTART;VALUE=DATE:20260201
                DTEND;VALUE=DATE:20260208
                END:VEVENT
                """);
        ImportPreview preview = ICalImportMapper.preview(body, ZONE);
        assertThat(preview.okCount()).isEqualTo(1);
        ParsedEvent event = preview.reports().get(0).parsed();
        assertThat(event.allDay()).isTrue();
        assertThat(event.startDate()).isEqualTo(LocalDate.of(2026, 2, 1));
        assertThat(event.startTime()).isNull();
        assertThat(event.endDate()).isEqualTo(LocalDate.of(2026, 2, 8));
        assertThat(event.endTime()).isNull();
        assertThat(event.tzId()).isNull();
    }

    // --- recurrence classification ---

    @Test
    void recurringWeeklyByday_isOk() {
        ImportPreview preview = ICalImportMapper.preview(
                wrap(timedEvent("RRULE:FREQ=WEEKLY;BYDAY=MO,WE\r\n")), ZONE);
        assertThat(preview.okCount()).isEqualTo(1);
        ParsedEvent event = preview.reports().get(0).parsed();
        assertThat(event.rrule()).isEqualTo("FREQ=WEEKLY;BYDAY=MO,WE");
        assertThat(event.seriesEndDate()).isNull();
    }

    @Test
    void bysetposLastFridayOfMonth_isCustom() {
        ImportPreview preview = ICalImportMapper.preview(
                wrap(timedEvent("RRULE:FREQ=MONTHLY;BYDAY=FR;BYSETPOS=-1\r\n")), ZONE);
        assertThat(preview.okCount()).isZero();
        assertThat(preview.customCount()).isEqualTo(1);
        EventReport report = preview.reports().get(0);
        assertThat(report.status()).isEqualTo(ICalImportMapper.Status.CUSTOM);
        assertThat(report.reason()).isNotBlank();
        // raw RRULE сохранён (round-trip и аудит)
        assertThat(report.parsed().rrule()).isEqualTo("FREQ=MONTHLY;BYDAY=FR;BYSETPOS=-1");
    }

    @Test
    void untilInRrule_becomesSeriesEndDate() {
        ImportPreview preview = ICalImportMapper.preview(
                wrap(timedEvent("RRULE:FREQ=DAILY;UNTIL=20260601T235959Z\r\n")), ZONE);
        assertThat(preview.okCount()).isEqualTo(1);
        assertThat(preview.reports().get(0).parsed().seriesEndDate())
                .isEqualTo(LocalDate.of(2026, 6, 1));
    }

    // --- overrides and cancellations ---

    @Test
    void recurrenceIdMoveAndCancelledGroupIntoMaster() {
        String body = wrap(timedEvent("RRULE:FREQ=DAILY\r\n")
                + "BEGIN:VEVENT\r\n"
                + "UID:e1@test\r\n"
                + "DTSTAMP:20260101T000000Z\r\n"
                + "RECURRENCE-ID;TZID=Europe/Moscow:20260106T100000\r\n"
                + "SUMMARY:Встреча (перенос)\r\n"
                + "DTSTART;TZID=Europe/Moscow:20260106T140000\r\n"
                + "DTEND;TZID=Europe/Moscow:20260106T150000\r\n"
                + "END:VEVENT\r\n"
                + "BEGIN:VEVENT\r\n"
                + "UID:e1@test\r\n"
                + "DTSTAMP:20260101T000000Z\r\n"
                + "RECURRENCE-ID;TZID=Europe/Moscow:20260107T100000\r\n"
                + "SUMMARY:Встреча\r\n"
                + "DTSTART;TZID=Europe/Moscow:20260107T100000\r\n"
                + "STATUS:CANCELLED\r\n"
                + "END:VEVENT\r\n");
        ImportPreview preview = ICalImportMapper.preview(body, ZONE);
        assertThat(preview.skippedCount()).isZero();

        List<ParsedEvent> events = preview.reports().stream().map(EventReport::parsed).toList();
        assertThat(events).hasSize(3);
        assertThat(events.stream().filter(e -> !e.hasRecurrenceId())).hasSize(1);

        ParsedEvent moved = events.stream()
                .filter(e -> e.hasRecurrenceId())
                .filter(e -> LocalTime.of(14, 0).equals(e.startTime()))
                .findFirst().orElseThrow();
        assertThat(moved.recurrenceId()).isEqualTo(LocalDate.of(2026, 1, 6));
        assertThat(moved.recurrenceTime()).isEqualTo(LocalTime.of(10, 0));
        assertThat(moved.cancelled()).isFalse();
        assertThat(moved.uid()).isEqualTo("e1@test");

        ParsedEvent cancelled = events.stream()
                .filter(ParsedEvent::cancelled).findFirst().orElseThrow();
        assertThat(cancelled.recurrenceId()).isEqualTo(LocalDate.of(2026, 1, 7));
    }

    // --- TZID resolution ---

    @Test
    void tzIdWithProviderPrefix_resolvesToIana() {
        String body = wrap(timedEvent("")
                .replace("TZID=Europe/Moscow", "TZID=/freeassociation.sourceforge.net/Europe/Moscow"));
        ImportPreview preview = ICalImportMapper.preview(body, ZONE);
        assertThat(preview.warnings()).isEmpty();
        assertThat(preview.reports().get(0).parsed().tzId()).isEqualTo("Europe/Moscow");
    }

    @Test
    void unknownTzId_warnsAndFallsBackToCalendarZone() {
        String body = wrap(timedEvent("")
                .replace("TZID=Europe/Moscow", "TZID=Custom/Not_A_Zone"));
        ImportPreview preview = ICalImportMapper.preview(body, ZONE);
        assertThat(preview.reports().get(0).parsed().tzId()).isEqualTo("Europe/Moscow");
        assertThat(preview.warnings()).anyMatch(w -> w.contains("Custom/Not_A_Zone"));
    }

    @Test
    void nonIanaFixedOffsetTzId_warnsAndKeptAsIs() {
        String body = wrap(timedEvent("")
                .replace("TZID=Europe/Moscow", "TZID=Etc/GMT+5"));
        ImportPreview preview = ICalImportMapper.preview(body, ZONE);
        ParsedEvent event = preview.reports().get(0).parsed();
        assertThat(event.tzId()).isEqualTo("Etc/GMT+5");
        assertThat(preview.warnings()).anyMatch(w -> w.contains("Etc/GMT+5"));
    }

    // --- floating / missing DTEND / DURATION ---

    @Test
    void floatingTime_usesCalendarZone() {
        String body = wrap("""
                BEGIN:VEVENT
                UID:f@test
                DTSTAMP:20260101T000000Z
                SUMMARY:Floating
                DTSTART:20260105T090000
                END:VEVENT
                """);
        ImportPreview preview = ICalImportMapper.preview(body, ZONE);
        ParsedEvent event = preview.reports().get(0).parsed();
        assertThat(event.tzId()).isEqualTo("Europe/Moscow");
        assertThat(event.startTime()).isEqualTo(LocalTime.of(9, 0));
        assertThat(preview.warnings()).isEmpty();
    }

    @Test
    void noDtEnd_endEqualsStart() {
        String body = wrap("""
                BEGIN:VEVENT
                UID:m@test
                DTSTAMP:20260101T000000Z
                SUMMARY:Мгновенное
                DTSTART;TZID=Europe/Moscow:20260105T120000
                END:VEVENT
                """);
        ParsedEvent event = ICalImportMapper.preview(body, ZONE).reports().get(0).parsed();
        assertThat(event.endDate()).isEqualTo(event.startDate());
        assertThat(event.endTime()).isEqualTo(LocalTime.of(12, 0));
    }

    @Test
    void durationComputesEnd() {
        String body = wrap("""
                BEGIN:VEVENT
                UID:d@test
                DTSTAMP:20260101T000000Z
                SUMMARY:С длительностью
                DTSTART;TZID=Europe/Moscow:20260105T100000
                DURATION:PT1H30M
                END:VEVENT
                """);
        ParsedEvent event = ICalImportMapper.preview(body, ZONE).reports().get(0).parsed();
        assertThat(event.endTime()).isEqualTo(LocalTime.of(11, 30));
        assertThat(event.endDate()).isEqualTo(LocalDate.of(2026, 1, 5));
    }

    // --- skipped ---

    @Test
    void missingSummaryAndDtStart_skipped() {
        String body = wrap("""
                BEGIN:VEVENT
                UID:bad@test
                DTSTAMP:20260101T000000Z
                END:VEVENT
                """);
        ImportPreview preview = ICalImportMapper.preview(body, ZONE);
        assertThat(preview.skippedCount()).isEqualTo(1);
        assertThat(preview.reports().get(0).reason()).isNotBlank();
    }

    @Test
    void invalidDtStart_skipped() {
        String body = wrap("""
                BEGIN:VEVENT
                UID:bad2@test
                DTSTAMP:20260101T000000Z
                SUMMARY:Плохая дата
                DTSTART:не-дата
                END:VEVENT
                """);
        ImportPreview preview = ICalImportMapper.preview(body, ZONE);
        assertThat(preview.skippedCount()).isEqualTo(1);
        assertThat(preview.okCount()).isZero();
    }

    // --- unicode / escaping ---

    @Test
    void escapedCommaAndNewline_unescapedIntoValues() {
        String body = wrap("""
                BEGIN:VEVENT
                UID:esc@test
                DTSTAMP:20260101T000000Z
                SUMMARY:Задача\\, важная
                DESCRIPTION:первая строка\\nвторая строка
                LOCATION:Каб. 12\\, этаж 3
                DTSTART;TZID=Europe/Moscow:20260105T100000
                END:VEVENT
                """);
        ImportPreview preview = ICalImportMapper.preview(body, ZONE);
        assertThat(preview.skippedCount()).isZero();
        ParsedEvent event = preview.reports().get(0).parsed();
        assertThat(event.summary()).isEqualTo("Задача, важная");
        assertThat(event.description()).isEqualTo("первая строка\nвторая строка");
        assertThat(event.location()).isEqualTo("Каб. 12, этаж 3");
    }

    // --- invalid file ---

    @Test
    void garbageBody_throwsIllegalArgument() {
        assertThatThrownBy(() -> ICalImportMapper.preview("это не iCal", ZONE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Не удалось разобрать");
        assertThatThrownBy(() -> ICalImportMapper.preview(null, ZONE))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
