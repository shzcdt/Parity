package com.parity.repository;

import com.parity.domain.EventChange;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface EventChangeRepository extends JpaRepository<EventChange, Long> {

    // выборка воркером: новые изменения расписания по порядку
    List<EventChange> findByScheduleIdOrderByCreatedAtAsc(Long scheduleId);

    // история удалённого события не имеет смысла: чистим строки, ссылающиеся на event,
    // до удаления самого event (иначе pending-строки в контексте роняют flush)
    List<EventChange> findByEventId(Long eventId);

    List<EventChange> findByScheduleIdAndProcessedAtIsNullOrderByCreatedAtAsc(Long scheduleId);

    // спят только расписания с необработанными изменениями; зрелость окна/порога
    // решает DigestWorker.flushSchedule (там же транзакция доставки)
    @org.springframework.data.jpa.repository.Query("SELECT DISTINCT c.schedule.id FROM EventChange c WHERE c.processedAt IS NULL")
    List<Long> findScheduleIdsWithUnprocessed();
}
