package com.parity.repository;

import com.parity.domain.EventException;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface EventExceptionRepository extends JpaRepository<EventException, Long> {

    Optional<EventException> findByEventIdAndOccurrenceDate(Long eventId, LocalDate occurrenceDate);

    List<EventException> findByEventIdIn(List<Long> eventIds);

    List<EventException> findByEventIdAndOccurrenceDateGreaterThanEqual(Long eventId, LocalDate date);

    void deleteByEventIdAndOccurrenceDateGreaterThan(Long eventId, LocalDate date);

    /**
     * Исключения, перенесённые В диапазон (start_date переопределён и попадает в [from, to]),
     * включая те, чей мастер сам не пересекает диапазон.
     */
    @Query("SELECT ex FROM EventException ex WHERE ex.event.schedule.id = :scheduleId " +
            "AND ex.startDate IS NOT NULL AND ex.startDate >= :from AND ex.startDate <= :to " +
            "AND ex.cancelled = false")
    List<EventException> findMovedIntoRange(@Param("scheduleId") Long scheduleId,
                                            @Param("from") LocalDate from,
                                            @Param("to") LocalDate to);
}
