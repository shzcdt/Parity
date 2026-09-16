package com.parity.repository;

import com.parity.domain.Lesson;
import com.parity.domain.LessonOverride;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface LessonOverrideRepository extends JpaRepository<LessonOverride, Long> {

    List<LessonOverride> findByLessonIdIn(Collection<Long> lessonIds);

    Optional<LessonOverride> findByLessonAndOccurrenceDate(Lesson lesson, LocalDate occurrenceDate);

    List<LessonOverride> findByLessonIdAndOccurrenceDateGreaterThanEqual(Long lessonId, LocalDate occurrenceDate);

    long deleteByScheduleId(Long scheduleId);
}
