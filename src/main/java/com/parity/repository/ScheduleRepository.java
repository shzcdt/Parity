package com.parity.repository;

import com.parity.domain.Schedule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ScheduleRepository extends JpaRepository<Schedule, Long> {

    List<Schedule> findByOwnerId(Long ownerId);

    /** Sync-адресация строки по клиентскому UUID (PROJECT.md §8/§9) — путь push-пайплайна. */
    Optional<Schedule> findByUid(UUID uid);

    /** Pull-видимость: владелец личного или активный участник группы (tombstone-строки тоже идут в выдачу). */
    @Query("SELECT s FROM Schedule s WHERE s.changeSeq > :cursor AND s.changeSeq <= :boundary AND " +
            "(s.owner.id = :userId OR EXISTS (SELECT m.id FROM Membership m WHERE m.schedule = s " +
            "AND m.user.id = :userId AND m.leftAt IS NULL))")
    List<Schedule> findSyncWindow(@Param("userId") Long userId, @Param("cursor") long cursor, @Param("boundary") long boundary);

    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM Schedule s WHERE s.id = :id")
    Optional<Schedule> findByIdForUpdate(Long id);

    @Modifying
    @Query("UPDATE Schedule s SET s.version = s.version + 1 WHERE s.id = :id")
    void bumpVersion(Long id);
}
