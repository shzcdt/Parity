package com.parity.repository;

import com.parity.domain.Invite;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface InviteRepository extends JpaRepository<Invite, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Invite i WHERE i.tokenHash = :tokenHash")
    Optional<Invite> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT i FROM Invite i WHERE i.code = :code")
    Optional<Invite> findByCodeForUpdate(@Param("code") String code);

    Optional<Invite> findByCode(String code);

    List<Invite> findByScheduleIdAndRevokedAtIsNull(Long scheduleId);

    /** Pull: инвайты видны их создателю (управление через REST, в sync — для консистентности снапшота). */
    @org.springframework.data.jpa.repository.Query("SELECT i FROM Invite i WHERE i.createdBy.id = :userId " +
            "AND i.changeSeq > :cursor AND i.changeSeq <= :boundary")
    List<Invite> findSyncWindow(@org.springframework.data.repository.query.Param("userId") Long userId,
                                @org.springframework.data.repository.query.Param("cursor") long cursor,
                                @org.springframework.data.repository.query.Param("boundary") long boundary);
}
