package com.parity.integration;

import com.parity.api.EventDtos.EventResponse;
import com.parity.api.EventEditDtos.OccurrenceEditRequest;
import com.parity.api.EventEditDtos.OccurrenceEditResponse;
import com.parity.domain.OccurrenceStatus;
import com.parity.service.OccurrenceService.Occurrence;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class EventEditIntegrationTest extends AbstractIntegrationTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 30);

    private Long admin;
    private Long scheduleId;
    private Long seriesId;

    @BeforeEach
    void setUp() {
        admin = newUser();
        scheduleId = newScheduleWithAdmin(admin);
        seriesId = createEvent(admin, scheduleId, biweeklyMonday("Матанализ", MON, null)).id();
    }

    private OccurrenceEditResponse edit(String date, String scope, Map<String, Object> changes) {
        return eventEditService.edit(admin, seriesId, date, new OccurrenceEditRequest(scope, changes));
    }

    private Occurrence occurrenceOn(LocalDate date) {
        return eventService.occurrences(admin, scheduleId, date.toString(), date.toString()).stream()
                .filter(o -> o.startDate().equals(date))
                .findFirst().orElse(null);
    }

    @Test
    void thisOccurrenceEditAppliesException() {
        OccurrenceEditResponse response = edit("2026-12-14", "THIS_OCCURRENCE", Map.of("startTime", "12:00"));

        assertThat(response.status()).isEqualTo("EXCEPTION_APPLIED");
        assertThat(response.eventId()).isEqualTo(seriesId);
        assertThat(occurrenceOn(LocalDate.of(2026, 12, 14)).startTime()).isEqualTo(java.time.LocalTime.of(12, 0));
    }

    @Test
    void revertingToMasterValuesRemovesException() {
        edit("2026-12-14", "THIS_OCCURRENCE", Map.of("startTime", "12:00"));
        OccurrenceEditResponse response =
                edit("2026-12-14", "THIS_OCCURRENCE", Map.of("startTime", "10:00"));

        assertThat(response.status()).isEqualTo("EXCEPTION_REMOVED");
        assertThat(exceptionRepository.findByEventIdAndOccurrenceDate(seriesId, LocalDate.of(2026, 12, 14)))
                .isEmpty();
        Occurrence restored = occurrenceOn(LocalDate.of(2026, 12, 14));
        assertThat(restored.status()).isEqualTo(OccurrenceStatus.NORMAL);
    }

    @Test
    void movingOccurrenceHidesOriginalDate() {
        edit("2026-12-14", "THIS_OCCURRENCE",
                Map.of("startDate", "2026-12-15", "startTime", "09:00"));

        assertThat(occurrenceOn(LocalDate.of(2026, 12, 14))).isNull();
        Occurrence moved = occurrenceOn(LocalDate.of(2026, 12, 15));
        assertThat(moved).isNotNull();
        assertThat(moved.status()).isEqualTo(OccurrenceStatus.MOVED);
        // мастер не тронут
        assertThat(eventService.get(admin, seriesId).startDate()).isEqualTo(MON);
    }

    @Test
    void cancelIsIdempotentAndRestorable() {
        eventEditService.cancel(admin, seriesId, "2026-12-14");
        var second = eventEditService.cancel(admin, seriesId, "2026-12-14");

        assertThat(second.status()).isEqualTo("CANCELLED");
        assertThat(occurrenceOn(LocalDate.of(2026, 12, 14))).isNull();

        eventEditService.deleteException(admin, seriesId, "2026-12-14");
        eventEditService.deleteException(admin, seriesId, "2026-12-14"); // идемпотентно

        Occurrence restored = occurrenceOn(LocalDate.of(2026, 12, 14));
        assertThat(restored.status()).isEqualTo(OccurrenceStatus.NORMAL);
    }

    @Test
    void editingCancelledOccurrenceRejected() {
        eventEditService.cancel(admin, seriesId, "2026-12-14");
        assertApiCode(() -> edit("2026-12-14", "THIS_OCCURRENCE", Map.of("startTime", "12:00")),
                "CANCELLED_OCCURRENCE_CANNOT_EDIT");
    }

    @Test
    void nonInstanceDateRejected() {
        // 15.12 — вторник, в сетке понедельничной серии его нет
        assertApiCode(() -> edit("2026-12-15", "THIS_OCCURRENCE", Map.of("startTime", "12:00")),
                "OCCURRENCE_NOT_FOUND");
    }

    @Test
    void malformedDateRejected() {
        assertApiCode(() -> edit("31.12.2026", "THIS_OCCURRENCE", Map.of("startTime", "12:00")),
                "INVALID_DATE");
        assertApiCode(() -> edit("2026-13-40", "THIS_OCCURRENCE", Map.of("startTime", "12:00")),
                "INVALID_DATE");
    }

    @Test
    void singleEventCannotBeEditedPerOccurrence() {
        Long singleId = createEvent(admin, scheduleId, timedSingle("Разовое", LocalDate.of(2026, 12, 5))).id();

        assertApiCode(() -> eventEditService.edit(admin, singleId, "2026-12-05",
                new OccurrenceEditRequest("THIS_OCCURRENCE", Map.of("startTime", "12:00"))), "NOT_A_SERIES");
        assertApiCode(() -> eventEditService.cancel(admin, singleId, "2026-12-05"), "NOT_A_SERIES");
    }

    @Test
    void emptyAndUnknownChangesRejected() {
        assertApiCode(() -> edit("2026-12-14", "THIS_OCCURRENCE", Map.of()),
                "EMPTY_CHANGES");
        assertApiCode(() -> edit("2026-12-14", "THIS_OCCURRENCE", Map.of("recurrenceKind", "DAILY")),
                "UNKNOWN_FIELD");
        assertApiCode(() -> edit("2026-12-14", "WHOLE_SERIES", Map.of("startTime", "12:00")),
                "INVALID_SCOPE");
    }

    @Test
    void timeOrderValidatedOnException() {
        assertApiCode(() -> edit("2026-12-14", "THIS_OCCURRENCE",
                        Map.of("startTime", "12:00", "endTime", "11:00")),
                "INVALID_TIME_RANGE");
    }

    @Test
    void masterStaysUntouchedByThisOccurrenceEdits() {
        edit("2026-12-14", "THIS_OCCURRENCE",
                Map.of("title", "Замена", "location", "корпус Б", "color", "#00FF00"));

        EventResponse master = eventService.get(admin, seriesId);
        assertThat(master.title()).isEqualTo("Матанализ");
        assertThat(master.location()).isEqualTo("ауд. 305");
        assertThat(master.color()).isNull();
    }
}
