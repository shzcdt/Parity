package com.parity.integration;

import com.parity.api.EventDtos.EventResponse;
import com.parity.api.EventEditDtos.OccurrenceEditResponse;
import com.parity.domain.EventException;
import com.parity.domain.OccurrenceStatus;
import com.parity.service.OccurrenceService.Occurrence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Центральный кейс фазы: THIS_AND_FUTURE — разрез серии с переносом исключений.
 * Здесь исторически теряют данные (Google-паттерн: голова обрезается, хвост
 * стартует с реального экземпляра, исключения хвоста переезжают).
 */
@Transactional
class SeriesSplitIntegrationTest extends AbstractIntegrationTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 30);
    private static final LocalDate MID = LocalDate.of(2026, 12, 14);

    private Long admin;
    private Long scheduleId;
    private Long seriesId;

    @BeforeEach
    void setUp() {
        admin = newUser();
        scheduleId = newScheduleWithAdmin(admin);
        seriesId = createEvent(admin, scheduleId,
                biweeklyMonday("Матанализ", MON, LocalDate.of(2027, 1, 31))).id();
    }

    private List<Occurrence> range(String from, String to) {
        return eventService.occurrences(admin, scheduleId, from, to);
    }

    @Test
    void splitMigratesExceptionsAndPreservesGrid() {
        // до разреза: 14.12 — правка времени; 11.01 — отмена (обе должны пережить разрез)
        eventEditService.edit(admin, seriesId, "2026-12-14", new com.parity.api.EventEditDtos.OccurrenceEditRequest(
                "THIS_OCCURRENCE", Map.of("startTime", "12:00")));
        eventEditService.cancel(admin, seriesId, "2027-01-11");

        OccurrenceEditResponse response = eventEditService.edit(admin, seriesId, "2026-12-14",
                new com.parity.api.EventEditDtos.OccurrenceEditRequest(
                        "THIS_AND_FUTURE", Map.of("startTime", "14:00", "location", "корпус Б")));

        assertThat(response.status()).isEqualTo("SERIES_SPLIT");
        assertThat(response.headEventId()).isEqualTo(seriesId);
        Long headId = response.headEventId();
        Long tailId = response.tailEventId();
        assertThat(tailId).isNotNull().isNotEqualTo(headId);

        // Голова: обрезана до 13.12
        EventResponse head = eventService.get(admin, headId);
        assertThat(head.seriesEndDate()).isEqualTo(LocalDate.of(2026, 12, 13));

        // Хвост: стартует с реального экземпляра 14.12 с новыми значениями, сетка сохранена
        EventResponse tail = eventService.get(admin, tailId);
        assertThat(tail.startDate()).isEqualTo(LocalDate.of(2026, 12, 14));
        assertThat(tail.startTime()).isEqualTo(java.time.LocalTime.of(14, 0));
        assertThat(tail.location()).isEqualTo("корпус Б");
        assertThat(tail.rrule()).isEqualTo("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO");
        assertThat(tail.seriesEndDate()).isEqualTo(LocalDate.of(2027, 1, 31)); // унаследован от головы

        // Исключения: у головы хвостовых не осталось
        assertThat(exceptionRepository.findByEventIdAndOccurrenceDateGreaterThanEqual(headId, LocalDate.of(2026, 12, 14)))
                .isEmpty();

        // Хвост: отменённый 11.01 переехал, 14.12 «слит» (правки влиты в мастера хвоста)
        List<EventException> tailExceptions =
                exceptionRepository.findByEventIdIn(List.of(tailId));
        assertThat(tailExceptions).extracting(EventException::getOccurrenceDate)
                .containsExactly(LocalDate.of(2027, 1, 11));
        assertThat(tailExceptions.get(0).isCancelled()).isTrue();

        // Полная картина occurrences: сетка чётности не перевернулась
        assertThat(range("2026-11-30", "2026-12-31")).extracting(Occurrence::occurrenceDate).containsExactly(
                LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 14), LocalDate.of(2026, 12, 28));
        assertThat(range("2027-01-01", "2027-01-31")).extracting(Occurrence::occurrenceDate)
                .containsExactly(LocalDate.of(2027, 1, 25)); // 11.01 отменён

        // 14.12 — NORMAL с новыми значениями (эффект исключения влит в хвост)
        Occurrence mid = range("2026-12-14", "2026-12-14").get(0);
        assertThat(mid.status()).isEqualTo(OccurrenceStatus.NORMAL);
        assertThat(mid.startTime()).isEqualTo(java.time.LocalTime.of(14, 0));
        assertThat(mid.location()).isEqualTo("корпус Б");
    }

    @Test
    void splitAtFirstOccurrenceUpdatesSeriesInPlace() {
        OccurrenceEditResponse response = eventEditService.edit(admin, seriesId, "2026-11-30",
                new com.parity.api.EventEditDtos.OccurrenceEditRequest(
                        "THIS_AND_FUTURE", Map.of("title", "Матанализ 2")));

        assertThat(response.status()).isEqualTo("SERIES_UPDATED");
        assertThat(response.eventId()).isEqualTo(seriesId);
        // новых событий не появилось
        assertThat(eventService.list(admin, scheduleId)).hasSize(1);
        assertThat(eventService.get(admin, seriesId).title()).isEqualTo("Матанализ 2");
    }

    @Test
    void splitAtCancelledOccurrenceRejected() {
        eventEditService.cancel(admin, seriesId, "2026-12-14");
        assertApiCode(() -> eventEditService.edit(admin, seriesId, "2026-12-14",
                        new com.parity.api.EventEditDtos.OccurrenceEditRequest(
                                "THIS_AND_FUTURE", Map.of("startTime", "14:00"))),
                "CANCELLED_OCCURRENCE_CANNOT_START_SERIES");
        // серия не пострадала
        assertThat(eventService.list(admin, scheduleId)).hasSize(1);
    }

    @Test
    void weekdayChangeOnSplitRebuildsRrule() {
        // перенос хвоста на вторники: BYDAY должен стать TU, сетка — по вторникам
        OccurrenceEditResponse response = eventEditService.edit(admin, seriesId, "2026-12-14",
                new com.parity.api.EventEditDtos.OccurrenceEditRequest(
                        "THIS_AND_FUTURE", Map.of("startDate", "2026-12-15", "startTime", "14:00")));

        assertThat(response.status()).isEqualTo("SERIES_SPLIT");
        EventResponse tail = eventService.get(admin, response.tailEventId());
        assertThat(tail.rrule()).isEqualTo("FREQ=WEEKLY;INTERVAL=2;BYDAY=TU");
        assertThat(tail.startDate()).isEqualTo(LocalDate.of(2026, 12, 15));

        assertThat(range("2026-12-14", "2027-01-05")).extracting(Occurrence::startDate).containsExactly(
                LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 29));
    }

    @Test
    void nonInstanceSplitDateRejected() {
        assertApiCode(() -> eventEditService.edit(admin, seriesId, "2026-12-15",
                        new com.parity.api.EventEditDtos.OccurrenceEditRequest(
                                "THIS_AND_FUTURE", Map.of("startTime", "14:00"))),
                "OCCURRENCE_NOT_FOUND");
    }

    @Test
    void singleEventCannotBeSplit() {
        Long singleId = createEvent(admin, scheduleId, timedSingle("Разовое", LocalDate.of(2026, 12, 5))).id();
        assertApiCode(() -> eventEditService.edit(admin, singleId, "2026-12-05",
                        new com.parity.api.EventEditDtos.OccurrenceEditRequest(
                                "THIS_AND_FUTURE", Map.of("startTime", "14:00"))),
                "NOT_A_SERIES");
    }
}
