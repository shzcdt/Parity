package com.parity.repository;

import com.parity.domain.SyncState;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SyncStateRepository extends JpaRepository<SyncState, UUID> {

    List<SyncState> findByUserId(Long userId);

    Optional<SyncState> findByDeviceIdAndUserId(UUID deviceId, Long userId);
}
