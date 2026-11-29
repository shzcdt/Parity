package com.parity.repository;

import com.parity.domain.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;

@Repository
public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username);

    boolean existsByUsername(String username);

    /**
     * TTL-чистка неактивных гостей. Личные расписания, membership-и, refresh-токены
     * и уведомления удаляются каскадами FK (ON DELETE CASCADE).
     */
    @Modifying
    @Query("DELETE FROM User u WHERE u.anonymous = true AND u.lastActiveAt < :cutoff")
    int deleteInactiveGuests(@Param("cutoff") Instant cutoff);
}
