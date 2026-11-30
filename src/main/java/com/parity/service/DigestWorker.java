package com.parity.service;

import com.parity.domain.*;
import com.parity.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Дайджест-воркер (PROJECT.md §12): буфер event_change по расписанию; сброс через
 * окно N секунд или при ≥10 необработанных изменениях; несколько изменений одного
 * события схлопываются в одну запись; жёсткий кап пушей в час на пользователя.
 *
 * Фильтрация получателей: автор правки пропускается; не-ACTIVE/ушедшие члены не
 * получают; membership.notificationEnabled=false → только лента (без пуша).
 */
@Component
public class DigestWorker {

    private static final Logger log = LoggerFactory.getLogger(DigestWorker.class);
    private static final int BATCH_FLUSH_THRESHOLD = 10;
    private static final int MAX_PUSHES_PER_HOUR = 10;

    private final EventChangeRepository eventChangeRepository;
    private final MembershipRepository membershipRepository;
    private final NotificationRepository notificationRepository;
    private final PushTokenRepository pushTokenRepository;
    private final PushSender pushSender;
    private final ObjectMapper objectMapper;

    private final long windowSeconds;
    private final long maxPushesPerHour;

    public DigestWorker(EventChangeRepository eventChangeRepository,
                        MembershipRepository membershipRepository,
                        NotificationRepository notificationRepository,
                        PushTokenRepository pushTokenRepository,
                        PushSender pushSender,
                        ObjectMapper objectMapper,
                        @Value("${app.notif.digest-window-seconds:420}") long windowSeconds,
                        @Value("${app.notif.max-push-per-hour:10}") long maxPushesPerHour) {
        this.eventChangeRepository = eventChangeRepository;
        this.membershipRepository = membershipRepository;
        this.notificationRepository = notificationRepository;
        this.pushTokenRepository = pushTokenRepository;
        this.pushSender = pushSender;
        this.objectMapper = objectMapper;
        this.windowSeconds = windowSeconds;
        this.maxPushesPerHour = maxPushesPerHour;
    }

    /** Раз в минуту: дожимаем буферы, «созревшие» по окну или порогу. */
    @Scheduled(fixedDelayString = "${app.notif.digest-poll-seconds:60}000", initialDelay = 30_000)
    public void poll() {
        List<Long> scheduleIds = eventChangeRepository.findScheduleIdsWithUnprocessed();
        for (Long scheduleId : scheduleIds) {
            try {
                flushSchedule(scheduleId);
            } catch (Exception ex) {
                log.error("Digest flush failed for schedule {}", scheduleId, ex);
            }
        }
    }

    /** Транзакция на одно расписание: батч одного flush атомарен. */
    @Transactional
    public void flushSchedule(Long scheduleId) {
        List<EventChange> batch = eventChangeRepository
                .findByScheduleIdAndProcessedAtIsNullOrderByCreatedAtAsc(scheduleId);
        if (batch.isEmpty()) {
            return;
        }
        boolean windowRipe = batch.get(batch.size() - 1).getCreatedAt()
                .isBefore(Instant.now().minusSeconds(windowSeconds));
        if (!windowRipe && batch.size() < BATCH_FLUSH_THRESHOLD) {
            return; // окно ещё открыто, порога нет
        }
        deliver(scheduleId, batch);
    }

    private void deliver(Long scheduleId, List<EventChange> batch) {
        // Схлопывание: по event_id (+ null-event CANCELLED отдельно по id строки).
        // Приоритет действия: RESCHEDULED/CANCELLED > UPDATED > CREATED; diff последнего.
        Map<Long, List<EventChange>> byEvent = batch.stream()
                .filter(c -> c.getEvent() != null)
                .collect(Collectors.groupingBy(c -> c.getEvent().getId(), LinkedHashMap::new, Collectors.toList()));
        List<EventChange> orphan = batch.stream().filter(c -> c.getEvent() == null).toList();

        Set<Long> actorIds = batch.stream().map(c -> c.getActor().getId()).collect(Collectors.toSet());
        List<Membership> recipients = membershipRepository.findByScheduleIdAndLeftAtIsNull(scheduleId).stream()
                .filter(m -> m.getStatus() == MembershipStatus.ACTIVE)
                .toList();

        int pushesInWindow = 0;
        Instant hourAgo = Instant.now().minus(Duration.ofHours(1));

        for (Membership membership : recipients) {
            Long userId = membership.getUser().getId();
            // Автор правки уведомлений не получает
            if (actorIds.contains(userId)) {
                continue;
            }
            boolean pushAllowed = membership.isNotificationEnabled()
                    && pushesInWindow < maxPushesPerHour
                    && notificationRepository.countByUserIdAndCreatedAtAfter(userId, hourAgo) < maxPushesPerHour;

            List<Notification> feed = new ArrayList<>();
            for (Map.Entry<Long, List<EventChange>> entry : byEvent.entrySet()) {
                feed.add(buildNotification(membership.getUser(), scheduleId, entry.getValue()));
            }
            for (EventChange change : orphan) {
                feed.add(buildNotification(membership.getUser(), scheduleId, List.of(change)));
            }
            notificationRepository.saveAll(feed);

            if (pushAllowed) {
                List<PushToken> tokens = pushTokenRepository.findByUserId(userId);
                if (!tokens.isEmpty()) {
                    ObjectNode hint = objectMapper.createObjectNode();
                    hint.put("schedule_id", scheduleId);
                    hint.put("change_seq", batch.get(batch.size() - 1).getId()); // id последнего event_change батча
                    pushSender.send(membership.getUser(), tokens, hint);
                    pushesInWindow++;
                }
            }
        }

        batch.forEach(change -> change.setProcessedAt(Instant.now()));
        eventChangeRepository.saveAll(batch);
        log.info("Digest flushed: schedule={} changes={} recipients={}", scheduleId, batch.size(), recipients.size());
    }

    /** Одна запись ленты на событие: текст — общее описание, payload — изменения для рендера клиентом. */
    private Notification buildNotification(User user, Long scheduleId, List<EventChange> changes) {
        EventChange last = changes.get(changes.size() - 1);
        Notification n = new Notification();
        n.setUser(user);
        n.setSchedule(last.getSchedule());
        n.setEvent(last.getEvent());
        // лента ссылается на все изменения батча (клиент дотянет по sync); храним последнее
        n.setEventChange(last);

        String action;
        Set<NotificationAction> actions = changes.stream().map(EventChange::getAction).collect(Collectors.toSet());
        if (actions.contains(NotificationAction.RESCHEDULED)) {
            action = "перенесено";
        } else if (actions.contains(NotificationAction.CANCELLED)) {
            action = "отменено";
        } else if (actions.contains(NotificationAction.UPDATED)) {
            action = "изменено";
        } else {
            action = "добавлено";
        }
        n.setTitle(last.getEvent() != null ? last.getEvent().getTitle() : "Событие");
        n.setBody(action + (changes.size() > 1 ? " (" + changes.size() + " правок)" : ""));

        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("action", action);
        ArrayNode changeNodes = payload.putArray("changes");
        for (EventChange change : changes) {
            changeNodes.add(change.getDiff());
        }
        n.setPayload(payload);
        return n;
    }
}
