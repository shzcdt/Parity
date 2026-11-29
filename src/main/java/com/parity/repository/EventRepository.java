package com.parity.repository;

import com.parity.domain.Event;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface EventRepository extends JpaRepository<Event, Long> {

    List<Event> findByScheduleIdOrderByIdAsc(Long scheduleId);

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
}
