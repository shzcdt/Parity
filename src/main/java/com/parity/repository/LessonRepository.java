package com.parity.repository;

import com.parity.domain.Lesson;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LessonRepository extends JpaRepository<Lesson, Long> {

    long deleteByScheduleId(Long scheduleId);
}
