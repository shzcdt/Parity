package com.parity.repository;

import com.parity.domain.Membership;
import com.parity.domain.Role;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface MembershipRepository extends JpaRepository<Membership, Long> {

    Optional<Membership> findByScheduleIdAndUserIdAndLeftAtIsNull(Long scheduleId, Long userId);

    List<Membership> findByScheduleIdAndLeftAtIsNull(Long scheduleId);

    long countByScheduleIdAndRoleAndLeftAtIsNull(Long scheduleId, Role role);

    long countByScheduleIdAndLeftAtIsNull(Long scheduleId);

    /** Роль без загрузки сущности — чтобы delete расписания не тащил managed Membership в сессию. */
    @Query("SELECT m.role FROM Membership m WHERE m.schedule.id = :scheduleId AND m.user.id = :userId AND m.leftAt IS NULL")
    Optional<Role> findActiveRole(@Param("scheduleId") Long scheduleId, @Param("userId") Long userId);

    @Query("SELECT m FROM Membership m WHERE m.user.id = :userId AND m.changeSeq > :cursor AND m.changeSeq <= :boundary")
    List<Membership> findSyncWindow(@Param("userId") Long userId, @Param("cursor") long cursor, @Param("boundary") long boundary);

    @Query("SELECT m FROM Membership m JOIN FETCH m.schedule WHERE m.user.id = :userId AND m.leftAt IS NULL")
    List<Membership> findActiveByUserId(@Param("userId") Long userId);
}
