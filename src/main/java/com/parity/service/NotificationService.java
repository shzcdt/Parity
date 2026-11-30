package com.parity.service;

import com.parity.api.NotificationDtos.*;
import com.parity.domain.Notification;
import com.parity.repository.NotificationRepository;
import com.parity.service.exception.ApiException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
public class NotificationService {

    private final NotificationRepository notificationRepository;

    public NotificationService(NotificationRepository notificationRepository) {
        this.notificationRepository = notificationRepository;
    }

    @Transactional(readOnly = true)
    public NotificationListResponse list(Long userId, int limit) {
        List<Notification> rows = notificationRepository.findByUserIdOrderByCreatedAtDesc(
                userId, PageRequest.of(0, limit, Sort.by(Sort.Direction.DESC, "createdAt")));
        long unread = notificationRepository.countByUserIdAndReadAtIsNull(userId);
        return new NotificationListResponse(rows.stream().map(n -> new NotificationResponse(
                n.getId(),
                n.getSchedule() == null ? null : n.getSchedule().getId(),
                n.getEvent() == null ? null : n.getEvent().getId(),
                n.getEventChange() == null ? null : n.getEventChange().getId(),
                n.getTitle(), n.getBody(), n.getPayload(), n.getCreatedAt(), n.getReadAt()
        )).toList(), unread);
    }

    @Transactional
    public void markRead(Long userId, Long id) {
        Notification n = notificationRepository.findById(id)
                .filter(x -> x.getUser().getId().equals(userId))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND", "Уведомление не найдено"));
        if (n.getReadAt() == null) {
            n.setReadAt(Instant.now());
        }
    }

    @Transactional
    public void markAllRead(Long userId) {
        Instant now = Instant.now();
        notificationRepository.findByUserIdOrderByCreatedAtDesc(userId, PageRequest.ofSize(500))
                .forEach(n -> {
                    if (n.getReadAt() == null) {
                        n.setReadAt(now);
                    }
                });
    }
}
