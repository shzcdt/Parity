package com.parity.service;

import com.parity.domain.Event;
import com.parity.domain.EventChange;
import com.parity.domain.NotificationAction;
import com.parity.domain.Schedule;
import com.parity.repository.EventChangeRepository;
import com.parity.repository.UserRepository;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.Temporal;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Запись event_change-строк (журнал изменений расписания для уведомлений).
 * Вызывается ВНУТРИ транзакции правки события — строка коммитится вместе с ней.
 * Human-readable текст рендерит клиент из diff; здесь — только структурный diff.
 */
@Component
public class EventChangeRecorder {

    /** Белый список полей diff (snake_case, как в sync-контракте). */
    public static final Set<String> DIFF_FIELDS = Set.of(
            "title", "description", "location", "color",
            "start_date", "start_time", "end_date", "end_time", "tz_id",
            "recurrence_kind", "rrule", "series_end_date", "all_day");

    /** Поля, изменение которых означает перенос времени (action = RESCHEDULED). */
    private static final Set<String> TIME_FIELDS = Set.of(
            "start_date", "start_time", "end_date", "end_time", "tz_id");

    private final EventChangeRepository eventChangeRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    public EventChangeRecorder(EventChangeRepository eventChangeRepository,
                               UserRepository userRepository,
                               ObjectMapper objectMapper) {
        this.eventChangeRepository = eventChangeRepository;
        this.userRepository = userRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * Сохраняет event_change. {@code event} — событие в финальном состоянии
     * (вызывать ПОСЛЕ save()); для физического удаления мастера используй
     * {@link #recordDeleted} (event_id = null, diff {"deleted": true}).
     * Пустой diff при UPDATED — no-op (нечего уведомлять).
     */
    public void record(Event event, Long actorUserId, NotificationAction action,
                       Map<String, Object> diff, UUID editBatchId) {
        if (action == NotificationAction.UPDATED && diff.isEmpty()) {
            return;
        }
        save(event.getSchedule(), event, actorUserId, action, toJson(diff), editBatchId);
    }

    /** Как {@link #record}, но diff уже собран как JsonNode (например, fieldDiff + маркеры). */
    public void recordNode(Event event, Long actorUserId, NotificationAction action,
                           JsonNode diff, UUID editBatchId) {
        if (action == NotificationAction.UPDATED && diff.isEmpty()) {
            return;
        }
        save(event.getSchedule(), event, actorUserId, action, diff, editBatchId);
    }

    /**
     * Чистит event_change-строки удаляемого события. Обязательный шаг ПЕРЕД
     * eventRepository.delete(): pending-строки (например, CREATED этой же транзакции)
     * держат ссылку на entity, и после его удаления flush падает с
     * TransientPropertyValueException.
     */
    public void deleteForEvent(Long eventId) {
        eventChangeRepository.deleteAll(eventChangeRepository.findByEventId(eventId));
    }

    /** Master-DELETE: событие удаляется физически — ссылка не сохраняется. */
    public void recordDeleted(Event event, Long actorUserId) {
        save(event.getSchedule(), null, actorUserId, NotificationAction.CANCELLED,
                objectMapper.createObjectNode().put("deleted", true), null);
    }

    private void save(Schedule schedule, Event event, Long actorUserId, NotificationAction action,
                      JsonNode diff, UUID editBatchId) {
        EventChange change = new EventChange();
        change.setSchedule(schedule);
        change.setEvent(event);
        change.setActor(userRepository.getReferenceById(actorUserId));
        change.setAction(action);
        change.setDiff(diff);
        change.setEditBatchId(editBatchId);
        change.setCreatedAt(java.time.Instant.now());
        eventChangeRepository.save(change);
    }

    /**
     * Diff по белому списку: {"поле": {"old": ..., "new": ...}} — только реально
     * изменившиеся поля. Ключи карт — snake_case из {@link #DIFF_FIELDS}.
     */
    public ObjectNode fieldDiff(Map<String, Object> oldValues, Map<String, Object> newValues) {
        ObjectNode diff = objectMapper.createObjectNode();
        for (String field : DIFF_FIELDS) {
            Object oldValue = oldValues.get(field);
            Object newValue = newValues.get(field);
            if (java.util.Objects.equals(normalize(oldValue), normalize(newValue))) {
                continue;
            }
            ObjectNode entry = diff.putObject(field);
            entry.set("old", toJsonValue(oldValue));
            entry.set("new", toJsonValue(newValue));
        }
        return diff;
    }

    /**
     * UPDATED/RESCHEDULED по упрощённому правилу: diff затрагивает время
     * (start/end/tz) — RESCHEDULED, иначе UPDATED.
     */
    public NotificationAction resolveAction(JsonNode diff) {
        for (String field : TIME_FIELDS) {
            if (diff.has(field)) {
                return NotificationAction.RESCHEDULED;
            }
        }
        return NotificationAction.UPDATED;
    }

    private JsonNode toJsonValue(Object value) {
        if (value == null) {
            return objectMapper.nullNode();
        }
        // LocalDate/LocalTime — стабильные строковые представления (ISO), как в sync
        return objectMapper.valueToTree(value instanceof Temporal ? value.toString() : value);
    }

    /** Приведение к сравнимому виду: LocalDate/LocalTime — строки; null и отсутствие — одно и то же. */
    private Object normalize(Object value) {
        return value instanceof Temporal temporal ? temporal.toString() : value;
    }

    private JsonNode toJson(Map<String, Object> diff) {
        ObjectNode node = objectMapper.createObjectNode();
        for (Map.Entry<String, Object> entry : diff.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof LocalDate || value instanceof LocalTime) {
                node.put(entry.getKey(), value.toString());
            } else {
                node.set(entry.getKey(), objectMapper.valueToTree(value));
            }
        }
        return node;
    }
}
