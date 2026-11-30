package com.parity.repository;

import com.parity.domain.EventChange;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface EventChangeRepository extends JpaRepository<EventChange, Long> {

    // выборка воркером: новые изменения расписания по порядку
    List<EventChange> findByScheduleIdOrderByCreatedAtAsc(Long scheduleId);
}
