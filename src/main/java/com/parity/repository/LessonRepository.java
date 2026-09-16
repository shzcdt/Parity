package com.parity.repository;

import com.parity.domain.Lesson;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface LessonRepository extends JpaRepository<Lesson, Long> {

    List<Lesson> findByScheduleId(Long scheduleId);

    long deleteByScheduleId(Long scheduleId);
}
