package com.parity.repository;

import com.parity.domain.EventException;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;

import java.util.Optional;
import java.util.UUID;

public interface EventExceptionRepository extends JpaRepository<EventException, Long> {

    Optional<EventException> findByEventIdAndOccurrenceDate(Long eventId, LocalDate occurrenceDate);

    /** Sync-адресация строки по клиентскому UUID (PROJECT.md §8/§9) — путь push-пайплайна. */
    Optional<EventException> findByUid(UUID uid);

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

    /** Pull-видимость через расписание события (как у Event). */
    @org.springframework.data.jpa.repository.Query("SELECT x FROM EventException x WHERE x.changeSeq > :cursor " +
            "AND x.changeSeq <= :boundary AND (x.event.schedule.owner.id = :userId OR EXISTS " +
            "(SELECT m.id FROM Membership m WHERE m.schedule = x.event.schedule AND m.user.id = :userId AND m.leftAt IS NULL))")
    List<EventException> findSyncWindow(@org.springframework.data.repository.query.Param("userId") Long userId,
                                        @org.springframework.data.repository.query.Param("cursor") long cursor,
                                        @org.springframework.data.repository.query.Param("boundary") long boundary);
}
