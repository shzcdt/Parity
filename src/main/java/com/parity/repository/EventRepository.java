package com.parity.repository;

import com.parity.domain.Event;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EventRepository extends JpaRepository<Event, Long> {

    List<Event> findByScheduleIdOrderByIdAsc(Long scheduleId);

    /** Sync-адресация строки по клиентскому UUID (PROJECT.md §8/§9) — путь push-пайплайна. */
    Optional<Event> findByUid(UUID uid);

    Optional<Event> findByIdAndScheduleId(Long id, Long scheduleId);

    /**
     * Мастера, пересекающие диапазон [from, to]:
     * одиночные — по интервалу [start_date, end_date];
     * серии — start_date <= to и (series_end_date IS NULL или series_end_date >= from).
     * Серии, чьи исключения перенесены В диапазон, но сами мастера вне его,
     * достаются отдельно через EventExceptionRepository.findMovedIntoRange.
     */
    @Query("SELECT e FROM Event e WHERE e.schedule.id = :scheduleId AND (" +
            "(e.recurrenceKind = com.parity.domain.RecurrenceKind.NONE AND e.startDate <= :to AND e.endDate >= :from) OR " +
            "(e.recurrenceKind <> com.parity.domain.RecurrenceKind.NONE AND e.startDate <= :to AND (e.seriesEndDate IS NULL OR e.seriesEndDate >= :from)))")
    List<Event> findOverlapping(@Param("scheduleId") Long scheduleId,
                                @Param("from") LocalDate from,
                                @Param("to") LocalDate to);


    /** Pull-видимость: активный участник расписания или владелец личного. */
    @org.springframework.data.jpa.repository.Query("SELECT e FROM Event e WHERE e.changeSeq > :cursor " +
            "AND e.changeSeq <= :boundary AND (e.schedule.owner.id = :userId OR EXISTS " +
            "(SELECT m.id FROM Membership m WHERE m.schedule = e.schedule AND m.user.id = :userId AND m.leftAt IS NULL))")
    List<Event> findSyncWindow(@org.springframework.data.repository.query.Param("userId") Long userId,
                               @org.springframework.data.repository.query.Param("cursor") long cursor,
                               @org.springframework.data.repository.query.Param("boundary") long boundary);
}
