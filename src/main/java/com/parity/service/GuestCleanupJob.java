package com.parity.service;

import com.parity.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * TTL-чистка неактивных гостевых учёток (PROJECT.md 5.3): reinstall сервер напрямую не видит,
 * поэтому гости, не проявлявшие активности N дней, удаляются со всеми данными (каскады FK).
 */
@Component
public class GuestCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(GuestCleanupJob.class);

    private final UserRepository userRepository;
    private final long ttlDays;

    public GuestCleanupJob(UserRepository userRepository,
                           @Value("${app.guest.ttl-days:90}") long ttlDays) {
        this.userRepository = userRepository;
        this.ttlDays = ttlDays;
    }

    @Scheduled(cron = "${app.guest.cleanup-cron:0 0 4 * * *}")
    @Transactional
    public void cleanupInactiveGuests() {
        Instant cutoff = Instant.now().minus(java.time.Duration.ofDays(ttlDays));
        int removed = userRepository.deleteInactiveGuests(cutoff);
        if (removed > 0) {
            log.info("Guest cleanup: removed {} inactive guest accounts (older than {} days)", removed, ttlDays);
        }
    }
}
