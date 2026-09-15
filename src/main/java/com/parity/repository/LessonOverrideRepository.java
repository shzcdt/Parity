package com.parity.repository;

import com.parity.domain.LessonOverride;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LessonOverrideRepository extends JpaRepository<LessonOverride, Long> {

    long deleteByScheduleId(Long scheduleId);
}
