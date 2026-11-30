package com.parity.api;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.List;

public interface NotificationDtos {

    record NotificationResponse(Long id, Long scheduleId, Long eventId, Long eventChangeId,
                                String title, String body, JsonNode payload,
                                Instant createdAt, Instant readAt) {
    }

    record NotificationListResponse(List<NotificationResponse> notifications, long unreadCount) {
    }
}
