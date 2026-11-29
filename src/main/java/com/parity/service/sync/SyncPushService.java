package com.parity.service.sync;

import com.parity.api.SyncDtos.AppliedOp;
import com.parity.domain.Event;
import com.parity.domain.EventException;
import com.parity.domain.Membership;
import com.parity.domain.RecurrenceKind;
import com.parity.domain.Role;
import com.parity.domain.Schedule;
import com.parity.domain.ScheduleKind;
import com.parity.domain.SyncState;
import com.parity.domain.User;
import com.parity.repository.EventExceptionRepository;
import com.parity.repository.EventRepository;
import com.parity.repository.MembershipRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.repository.SyncStateRepository;
import com.parity.repository.UserRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.parity.service.sync.SyncMergeRules.APPLIED;
import static com.parity.service.sync.SyncMergeRules.APPLIED_CONFLICT;
import static com.parity.service.sync.SyncMergeRules.OP_CREATE;
import static com.parity.service.sync.SyncMergeRules.OP_DELETE;
import static com.parity.service.sync.SyncMergeRules.OP_UPDATE;
import static com.parity.service.sync.SyncMergeRules.SKIPPED;
import static com.parity.service.sync.SyncMergeRules.SKIPPED_BY_TOMBSTONE;

/**
 * Push-половина POST /v1/sync (PROJECT.md §9, подфаза 2b). Вся пачка применяется в ОДНОЙ
 * транзакции до pull; результат — List&lt;AppliedOp&gt; по каждому op в порядке входа.
 *
 * <h2>Формат одного op (SyncRequest.ops — List&lt;JsonNode&gt;)</h2>
 * <pre>
 * {
 *   "opId":         "uuid",    // обязателен: идемпотентность (повтор = skipped)
 *   "entity":       "schedule" | "event" | "event_exception" | "membership",
 *   "opType":       "CREATE" | "UPDATE" | "DELETE",
 *   "uid":          "uuid",    // обязателен: адресация строки (SyncStamps), НЕ внутренний BIGINT id
 *   "baseVersion":  42,        // только для UPDATE: версия строки, на которой базировался клиент
 *   "scheduleUid":  "uuid",    // только event CREATE: расписание-родитель, адресация по uid
 *   "eventUid":     "uuid",    // только event_exception CREATE: событие-родитель, адресация по uid
 *   "changedFields": { ... }   // алиас "fields": json-объект полей; UPDATE — только изменённые
 * }                            // (per-field merge), CREATE — полные данные; null = очистить поле
 * </pre>
 *
 * <p>Имена полей — snake_case, как в API Фазы 1:</p>
 * <ul>
 *   <li>event: title, description, location, color, all_day, start_date, start_time,
 *       end_date, end_time, tz_id, recurrence_kind, rrule, series_end_date;</li>
 *   <li>schedule: CREATE — name, color, timezone, guest_access_enabled, kind
 *       (kind сменяем только при CREATE; конверсия личное↔групповое через sync запрещена);
 *       UPDATE — name, color, timezone, guest_access_enabled;</li>
 *   <li>event_exception: CREATE — occurrence_date (неизменяемо), cancelled, title,
 *       start_date, start_time, end_date, end_time, location, color;
 *       UPDATE — те же без occurrence_date.</li>
 * </ul>
 * Неизвестные ключи в changedFields игнорируются (прямой совместимости версий клиента).
 * Консистентность данных (all_day ↔ время/tz, recurrence_kind ↔ rrule, end ≥ start) — на клиенте;
 * нарушение ловят CHECK-констрейнты БД → исключение → откат всей пачки (ниже).
 *
 * <h2>Статусы AppliedOp</h2>
 * <ul>
 *   <li>applied — применён (в т.ч. CREATE с существующим uid: каноническая серверная строка,
 *       данные клиента игнорируются; DELETE несуществующего и UPDATE поверх tombstone — нет,
 *       см. ниже);</li>
 *   <li>applied_conflict — применён, но клиент отстал (baseVersion &lt; version): события —
 *       diff применяется целиком (серверный порядок коммитов: op коммитится позже и побеждает
 *       коллизии полей), расписания — row-level LWW, проигравший op НЕ меняет строку;</li>
 *   <li>skipped — строки с таким uid нет (UPDATE/DELETE); повтор уже применённой пачки;</li>
 *   <li>skipped_by_tombstone — UPDATE поверх удалённой строки (tombstone сильнее edit);</li>
 *   <li>rejected — op не подлежит применению: membership (только серверные команды, §9),
 *       неизвестная сущность, нет доступа к строке-цели по правилу видимости pull
 *       (owner личного / активное членство в группе), родитель (schedule/event) не найден.</li>
 * </ul>
 *
 * <h2>Сериализация и идемпотентность</h2>
 * <ul>
 *   <li>В начале транзакции — pg_advisory_xact_lock(hashtext("parity-sync-user-" + userId)):
 *       параллельные пачи одного пользователя сериализуются, порядок change_seq = порядок
 *       коммитов в пределах пользователя. Cross-user инверсия seq↔commit возможна (ключ
 *       per-user), но та же строка у двух пользователей защищена @Version (проигравший
 *       получает 500 и повторяет пачку);</li>
 *   <li>change_seq/uid проставляет SyncStampListener, version++ — Hibernate @Version:
 *       push никогда не трогает их руками. Строки, применение которых не меняет данных,
 *       НЕ перезаписываются, кроме «трогающих» случаев (CREATE-existing, проигрыш LWW) —
 *       там updatedBy = текущий пользователь, чтобы каноническое состояние гарантированно
 *       ушло клиенту через pull;</li>
 *   <li>повтор пачки: дренаж outbox строгий по seq и ответ теряется только целиком, поэтому
 *       повторная пачка совпадает с предыдущей и содержит её последний opId (= sync_state.
 *       last_op_id) → вся пачка возвращается со статусом skipped без применения. Второй
 *       эшелон — естественная идемпотентность per-op (CREATE-existing / DELETE-missing /
 *       tombstone) для клиентов, нарушающих строгий дренаж;</li>
 *   <li>структурно неверный op (нет opId/uid/entity/opType/baseVersion, битый uuid,
 *       changedFields не объект) и пачка &gt; 50 — ApiException 400 SYNC_OP_INVALID:
 *       транзакция откатывается ЦЕЛИКОМ (MVP, §9: частичное применение пачки запрещено);
 *       ошибка декодирования значения (дата/enum) всплывает как необработанное исключение
 *       → 500 — в обоих случаях клиент уходит в retry и повторяет ту же пачку
 *       (идемпотентность выше гарантирует отсутствие дублей).</li>
 * </ul>
 */
@Service
public class SyncPushService {

    private static final int MAX_BATCH_SIZE = 50;
    private static final String LOCK_KEY_PREFIX = "parity-sync-user-";
    /** pg_advisory_xact_lock возвращает void → оборачиваем в boolean-выражение для JDBC. */
    private static final String ADVISORY_LOCK_SQL = "SELECT pg_advisory_xact_lock(hashtext(?)) IS NULL";

    private static final String ENTITY_SCHEDULE = "schedule";
    private static final String ENTITY_EVENT = "event";
    private static final String ENTITY_EXCEPTION = "event_exception";
    private static final String ENTITY_MEMBERSHIP = "membership";

    private static final String PARENT_SCHEDULE_UID = "scheduleUid";
    private static final String PARENT_EVENT_UID = "eventUid";

    private static final Set<String> EVENT_FIELDS = Set.of("title", "description", "location", "color",
            "all_day", "start_date", "start_time", "end_date", "end_time", "tz_id",
            "recurrence_kind", "rrule", "series_end_date");
    private static final Set<String> SCHEDULE_CREATE_FIELDS = Set.of("name", "color", "timezone",
            "guest_access_enabled", "kind");
    private static final Set<String> SCHEDULE_UPDATE_FIELDS = Set.of("name", "color", "timezone",
            "guest_access_enabled");
    private static final Set<String> EXCEPTION_CREATE_FIELDS = Set.of("occurrence_date", "cancelled",
            "title", "start_date", "start_time", "end_date", "end_time", "location", "color");
    private static final Set<String> EXCEPTION_UPDATE_FIELDS = Set.of("cancelled", "title", "start_date",
            "start_time", "end_date", "end_time", "location", "color");

    private final JdbcTemplate jdbc;
    private final UserRepository userRepository;
    private final SyncStateRepository syncStateRepository;
    private final ScheduleRepository scheduleRepository;
    private final EventRepository eventRepository;
    private final EventExceptionRepository eventExceptionRepository;
    private final MembershipRepository membershipRepository;

    public SyncPushService(JdbcTemplate jdbc,
                           UserRepository userRepository,
                           SyncStateRepository syncStateRepository,
                           ScheduleRepository scheduleRepository,
                           EventRepository eventRepository,
                           EventExceptionRepository eventExceptionRepository,
                           MembershipRepository membershipRepository) {
        this.jdbc = jdbc;
        this.userRepository = userRepository;
        this.syncStateRepository = syncStateRepository;
        this.scheduleRepository = scheduleRepository;
        this.eventRepository = eventRepository;
        this.eventExceptionRepository = eventExceptionRepository;
        this.membershipRepository = membershipRepository;
    }

    @Transactional
    public List<AppliedOp> push(Long userId, UUID deviceId, List<JsonNode> ops) {
        if (ops == null || ops.isEmpty()) {
            return List.of();
        }
        if (ops.size() > MAX_BATCH_SIZE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SYNC_BATCH_TOO_LARGE",
                    "Пачка ops не может превышать " + MAX_BATCH_SIZE + " операций (PROJECT.md §9)");
        }

        // Сериализация пачек одного пользователя: порядок change_seq = порядок коммитов (PROJECT.md §9).
        jdbc.queryForObject(ADVISORY_LOCK_SQL, Boolean.class, LOCK_KEY_PREFIX + userId);

        User actor = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "USER_NOT_FOUND",
                        "Пользователь пуша не найден: " + userId));

        // sync_state ведут pull/bootstrap; push только читает её для идемпотентности и не создаёт:
        // неизвестное/чужое устройство отработает push, а pull вернёт 410 → bootstrap (§9).
        SyncState state = syncStateRepository.findById(deviceId)
                .filter(s -> s.getUser().getId().equals(userId))
                .orElse(null);
        UUID lastOpId = state == null ? null : state.getLastOpId();

        if (lastOpId != null) {
            for (JsonNode op : ops) {
                if (lastOpId.toString().equals(opId(op))) {
                    // Повтор уже применённой пачки: дренаж строгий по seq, ответ теряется только
                    // целиком → повторная пачка совпадает с предыдущей (см. javadoc класса).
                    return ops.stream()
                            .map(o -> new AppliedOp(opId(o), SKIPPED, entityOf(o), null))
                            .toList();
                }
            }
        }

        List<AppliedOp> results = new ArrayList<>(ops.size());
        for (JsonNode op : ops) {
            results.add(applyOp(userId, actor, op));
        }
        if (state != null) {
            state.setLastOpId(UUID.fromString(opId(ops.get(ops.size() - 1))));
        }
        return results;
    }

    // --- диспетчер op ---

    private AppliedOp applyOp(Long userId, User actor, JsonNode op) {
        String opId = opId(op);
        String entity = entityOf(op);
        String opType = opType(op);
        UUID uid = uid(op);
        return switch (entity) {
            case ENTITY_SCHEDULE -> applySchedule(op, opId, opType, uid, userId, actor);
            case ENTITY_EVENT -> applyEvent(op, opId, opType, uid, userId, actor);
            case ENTITY_EXCEPTION -> applyException(op, opId, opType, uid, userId, actor);
            // membership: только серверные команды (PROJECT.md §9) — клиентский пуш запрещён.
            case ENTITY_MEMBERSHIP -> rejected(opId, entity, null);
            default -> rejected(opId, entity, null);
        };
    }

    // --- schedule: row-level LWW ---

    private AppliedOp applySchedule(JsonNode op, String opId, String opType, UUID uid, Long userId, User actor) {
        switch (opType) {
            case OP_CREATE -> {
                Schedule existing = scheduleRepository.findByUid(uid).orElse(null);
                var decision = SyncMergeRules.resolveCreate(existing != null);
                if (!decision.insertNewRow()) {
                    existing.setUpdatedBy(actor); // touch: каноническая строка гарантированно уйдёт через pull
                    return new AppliedOp(opId, decision.status(), ENTITY_SCHEDULE, existing.getId());
                }
                Map<String, Object> fields = decodeFields(changedFields(op), SCHEDULE_CREATE_FIELDS);
                ScheduleKind kind = fields.containsKey("kind")
                        ? (ScheduleKind) fields.get("kind")
                        : ScheduleKind.PERSONAL;
                Schedule schedule = new Schedule();
                schedule.setUid(uid);
                schedule.setKind(kind);
                if (kind == ScheduleKind.GROUP) {
                    // Инвариант Фазы 0: гость не создаёт группы; создатель группы получает OWNER-membership
                    // (без него GROUP-расписание невидимо создателю в pull).
                    if (actor.isAnonymous()) {
                        return rejected(opId, ENTITY_SCHEDULE, null);
                    }
                } else {
                    schedule.setOwner(actor); // личное расписание: владелец = пушащий пользователь
                }
                applyScheduleFields(schedule, fields);
                schedule.setUpdatedBy(actor);
                Schedule saved = scheduleRepository.save(schedule);
                if (kind == ScheduleKind.GROUP) {
                    membershipRepository.save(ownerMembership(saved, actor));
                }
                return new AppliedOp(opId, decision.status(), ENTITY_SCHEDULE, saved.getId());
            }
            case OP_UPDATE -> {
                Schedule schedule = scheduleRepository.findByUid(uid).orElse(null);
                if (schedule == null) {
                    return skipped(opId, ENTITY_SCHEDULE);
                }
                if (SyncMergeRules.tombstoneWins(schedule.getDeletedAt(), opType)) {
                    return new AppliedOp(opId, SKIPPED_BY_TOMBSTONE, ENTITY_SCHEDULE, schedule.getId());
                }
                if (!canSee(userId, schedule)) {
                    return rejected(opId, ENTITY_SCHEDULE, schedule.getId());
                }
                Map<String, Object> incoming = decodeFields(changedFields(op), SCHEDULE_UPDATE_FIELDS);
                var result = SyncMergeRules.mergeScheduleLWW(scheduleSnapshot(schedule), incoming,
                        schedule.getVersion(), baseVersion(op), true);
                if (result.incomingWins()) {
                    applyScheduleFields(schedule, result.merged());
                } else {
                    // Проигравший LWW-клиент должен принять серверное состояние (§9):
                    // touch → version++/change_seq → каноническая строка уйдёт ему через pull.
                    schedule.setUpdatedBy(actor);
                }
                return new AppliedOp(opId, result.conflict() ? APPLIED_CONFLICT : APPLIED,
                        ENTITY_SCHEDULE, schedule.getId());
            }
            case OP_DELETE -> {
                Schedule schedule = scheduleRepository.findByUid(uid).orElse(null);
                var decision = SyncMergeRules.resolveDelete(schedule != null);
                if (!decision.applyTombstone()) {
                    return new AppliedOp(opId, decision.status(), ENTITY_SCHEDULE, null);
                }
                if (!canSee(userId, schedule)) {
                    return rejected(opId, ENTITY_SCHEDULE, schedule.getId());
                }
                schedule.setDeletedAt(Instant.now());
                schedule.setUpdatedBy(actor);
                return new AppliedOp(opId, decision.status(), ENTITY_SCHEDULE, schedule.getId());
            }
            default -> throw invalidOp("opType должен быть CREATE | UPDATE | DELETE");
        }
    }

    // --- event: per-field merge ---

    private AppliedOp applyEvent(JsonNode op, String opId, String opType, UUID uid, Long userId, User actor) {
        switch (opType) {
            case OP_CREATE -> {
                Event existing = eventRepository.findByUid(uid).orElse(null);
                var decision = SyncMergeRules.resolveCreate(existing != null);
                if (!decision.insertNewRow()) {
                    existing.setUpdatedBy(actor);
                    return new AppliedOp(opId, decision.status(), ENTITY_EVENT, existing.getId());
                }
                Schedule schedule = resolveParentSchedule(userId, op);
                if (schedule == null) {
                    return rejected(opId, ENTITY_EVENT, null);
                }
                Event event = new Event();
                event.setUid(uid);
                event.setSchedule(schedule);
                applyEventFields(event, decodeFields(changedFields(op), EVENT_FIELDS));
                normalizeEventTz(event);
                event.setCreatedBy(actor);
                event.setUpdatedBy(actor);
                Event saved = eventRepository.save(event);
                return new AppliedOp(opId, decision.status(), ENTITY_EVENT, saved.getId());
            }
            case OP_UPDATE -> {
                Event event = eventRepository.findByUid(uid).orElse(null);
                if (event == null) {
                    return skipped(opId, ENTITY_EVENT);
                }
                if (SyncMergeRules.tombstoneWins(event.getDeletedAt(), opType)) {
                    return new AppliedOp(opId, SKIPPED_BY_TOMBSTONE, ENTITY_EVENT, event.getId());
                }
                if (!canSee(userId, event.getSchedule())) {
                    return rejected(opId, ENTITY_EVENT, event.getId());
                }
                Map<String, Object> incoming = decodeFields(changedFields(op), EVENT_FIELDS);
                // Отставший клиент: diff применяется целиком, поля op побеждают коллизии
                // (серверный порядок коммитов), факт конфликта — в статусе applied_conflict.
                var result = SyncMergeRules.mergeEventPerField(eventSnapshot(event), incoming,
                        event.getVersion(), baseVersion(op));
                applyEventFields(event, result.merged());
                normalizeEventTz(event);
                return new AppliedOp(opId, result.conflict() ? APPLIED_CONFLICT : APPLIED,
                        ENTITY_EVENT, event.getId());
            }
            case OP_DELETE -> {
                Event event = eventRepository.findByUid(uid).orElse(null);
                var decision = SyncMergeRules.resolveDelete(event != null);
                if (!decision.applyTombstone()) {
                    return new AppliedOp(opId, decision.status(), ENTITY_EVENT, null);
                }
                if (!canSee(userId, event.getSchedule())) {
                    return rejected(opId, ENTITY_EVENT, event.getId());
                }
                event.setDeletedAt(Instant.now());
                event.setUpdatedBy(actor);
                return new AppliedOp(opId, decision.status(), ENTITY_EVENT, event.getId());
            }
            default -> throw invalidOp("opType должен быть CREATE | UPDATE | DELETE");
        }
    }

    // --- event_exception: per-field merge, occurrence_date неизменяем (PROJECT.md §10) ---

    private AppliedOp applyException(JsonNode op, String opId, String opType, UUID uid, Long userId, User actor) {
        switch (opType) {
            case OP_CREATE -> {
                EventException existing = eventExceptionRepository.findByUid(uid).orElse(null);
                var decision = SyncMergeRules.resolveCreate(existing != null);
                if (!decision.insertNewRow()) {
                    existing.setUpdatedBy(actor);
                    return new AppliedOp(opId, decision.status(), ENTITY_EXCEPTION, existing.getId());
                }
                Event parent = resolveParentEvent(userId, op);
                if (parent == null) {
                    return rejected(opId, ENTITY_EXCEPTION, null);
                }
                EventException exception = new EventException();
                exception.setUid(uid);
                exception.setEvent(parent);
                applyExceptionFields(exception, decodeFields(changedFields(op), EXCEPTION_CREATE_FIELDS));
                exception.setUpdatedBy(actor);
                EventException saved = eventExceptionRepository.save(exception);
                return new AppliedOp(opId, decision.status(), ENTITY_EXCEPTION, saved.getId());
            }
            case OP_UPDATE -> {
                EventException exception = eventExceptionRepository.findByUid(uid).orElse(null);
                if (exception == null) {
                    return skipped(opId, ENTITY_EXCEPTION);
                }
                if (SyncMergeRules.tombstoneWins(exception.getDeletedAt(), opType)) {
                    return new AppliedOp(opId, SKIPPED_BY_TOMBSTONE, ENTITY_EXCEPTION, exception.getId());
                }
                if (!canSee(userId, exception.getEvent().getSchedule())) {
                    return rejected(opId, ENTITY_EXCEPTION, exception.getId());
                }
                Map<String, Object> incoming = decodeFields(changedFields(op), EXCEPTION_UPDATE_FIELDS);
                var result = SyncMergeRules.mergeEventPerField(exceptionSnapshot(exception), incoming,
                        exception.getVersion(), baseVersion(op));
                applyExceptionFields(exception, result.merged());
                return new AppliedOp(opId, result.conflict() ? APPLIED_CONFLICT : APPLIED,
                        ENTITY_EXCEPTION, exception.getId());
            }
            case OP_DELETE -> {
                EventException exception = eventExceptionRepository.findByUid(uid).orElse(null);
                var decision = SyncMergeRules.resolveDelete(exception != null);
                if (!decision.applyTombstone()) {
                    return new AppliedOp(opId, decision.status(), ENTITY_EXCEPTION, null);
                }
                if (!canSee(userId, exception.getEvent().getSchedule())) {
                    return rejected(opId, ENTITY_EXCEPTION, exception.getId());
                }
                exception.setDeletedAt(Instant.now());
                exception.setUpdatedBy(actor);
                return new AppliedOp(opId, decision.status(), ENTITY_EXCEPTION, exception.getId());
            }
            default -> throw invalidOp("opType должен быть CREATE | UPDATE | DELETE");
        }
    }

    // --- доступ (правило видимости pull, PROJECT.md §9) ---

    /** Видимость строки: владелец личного расписания или активный участник группы. */
    private boolean canSee(Long userId, Schedule schedule) {
        if (schedule.getOwner() != null && userId.equals(schedule.getOwner().getId())) {
            return true;
        }
        return membershipRepository.findActiveRole(schedule.getId(), userId).isPresent();
    }

    private Schedule resolveParentSchedule(Long userId, JsonNode op) {
        Schedule schedule = scheduleRepository.findByUid(parentUid(op, PARENT_SCHEDULE_UID)).orElse(null);
        return schedule != null && canSee(userId, schedule) ? schedule : null;
    }

    private Event resolveParentEvent(Long userId, JsonNode op) {
        Event event = eventRepository.findByUid(parentUid(op, PARENT_EVENT_UID)).orElse(null);
        return event != null && canSee(userId, event.getSchedule()) ? event : null;
    }

    // --- снимки / применение полей (entity ↔ snake_case-карта; ключи = EVENT_FIELDS и др.) ---

    private static void applyScheduleFields(Schedule schedule, Map<String, Object> fields) {
        if (fields.containsKey("name")) schedule.setName((String) fields.get("name"));
        if (fields.containsKey("color")) schedule.setColor((String) fields.get("color"));
        if (fields.containsKey("timezone")) schedule.setTimezone((String) fields.get("timezone"));
        Object guestAccess = fields.get("guest_access_enabled");
        if (fields.containsKey("guest_access_enabled") && guestAccess != null) {
            schedule.setGuestAccessEnabled((Boolean) guestAccess);
        }
    }

    private static Map<String, Object> scheduleSnapshot(Schedule schedule) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("name", schedule.getName());
        snapshot.put("color", schedule.getColor());
        snapshot.put("timezone", schedule.getTimezone());
        snapshot.put("guest_access_enabled", schedule.isGuestAccessEnabled());
        return snapshot;
    }

    /**
     * Инвариант ck_events_all_day / PROJECT.md §10: timed-событие обязано нести tz_id
     * (дефолт — таймзона расписания, как в REST-слое EventService.create), all-day —
     * tz_id запрещён. Клиент может не прислать tz_id — sync не должен ронять запись.
     */
    private static void normalizeEventTz(Event event) {
        if (event.isAllDay()) {
            event.setTzId(null);
            return;
        }
        if (event.getTzId() == null || event.getTzId().isBlank()) {
            event.setTzId(event.getSchedule().getTimezone());
        }
        try {
            java.time.ZoneId.of(event.getTzId());
        } catch (java.time.DateTimeException ex) {
            throw invalidOp("tz_id: некорректный часовой пояс");
        }
    }

    private static void applyEventFields(Event event, Map<String, Object> fields) {
        if (fields.containsKey("title")) event.setTitle((String) fields.get("title"));
        if (fields.containsKey("description")) event.setDescription((String) fields.get("description"));
        if (fields.containsKey("location")) event.setLocation((String) fields.get("location"));
        if (fields.containsKey("color")) event.setColor((String) fields.get("color"));
        Object allDay = fields.get("all_day");
        if (fields.containsKey("all_day") && allDay != null) {
            event.setAllDay((Boolean) allDay);
        }
        if (fields.containsKey("start_date")) event.setStartDate((LocalDate) fields.get("start_date"));
        if (fields.containsKey("start_time")) event.setStartTime((LocalTime) fields.get("start_time"));
        if (fields.containsKey("end_date")) event.setEndDate((LocalDate) fields.get("end_date"));
        if (fields.containsKey("end_time")) event.setEndTime((LocalTime) fields.get("end_time"));
        if (fields.containsKey("tz_id")) event.setTzId((String) fields.get("tz_id"));
        if (fields.containsKey("recurrence_kind")) {
            event.setRecurrenceKind((RecurrenceKind) fields.get("recurrence_kind"));
        }
        if (fields.containsKey("rrule")) event.setRrule((String) fields.get("rrule"));
        if (fields.containsKey("series_end_date")) event.setSeriesEndDate((LocalDate) fields.get("series_end_date"));
    }

    private static Map<String, Object> eventSnapshot(Event event) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("title", event.getTitle());
        snapshot.put("description", event.getDescription());
        snapshot.put("location", event.getLocation());
        snapshot.put("color", event.getColor());
        snapshot.put("all_day", event.isAllDay());
        snapshot.put("start_date", event.getStartDate());
        snapshot.put("start_time", event.getStartTime());
        snapshot.put("end_date", event.getEndDate());
        snapshot.put("end_time", event.getEndTime());
        snapshot.put("tz_id", event.getTzId());
        snapshot.put("recurrence_kind", event.getRecurrenceKind());
        snapshot.put("rrule", event.getRrule());
        snapshot.put("series_end_date", event.getSeriesEndDate());
        return snapshot;
    }

    private static void applyExceptionFields(EventException exception, Map<String, Object> fields) {
        Object cancelled = fields.get("cancelled");
        if (fields.containsKey("cancelled") && cancelled != null) {
            exception.setCancelled((Boolean) cancelled);
        }
        if (fields.containsKey("title")) exception.setTitle((String) fields.get("title"));
        if (fields.containsKey("start_date")) exception.setStartDate((LocalDate) fields.get("start_date"));
        if (fields.containsKey("start_time")) exception.setStartTime((LocalTime) fields.get("start_time"));
        if (fields.containsKey("end_date")) exception.setEndDate((LocalDate) fields.get("end_date"));
        if (fields.containsKey("end_time")) exception.setEndTime((LocalTime) fields.get("end_time"));
        if (fields.containsKey("location")) exception.setLocation((String) fields.get("location"));
        if (fields.containsKey("color")) exception.setColor((String) fields.get("color"));
    }

    private static Map<String, Object> exceptionSnapshot(EventException exception) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("cancelled", exception.isCancelled());
        snapshot.put("title", exception.getTitle());
        snapshot.put("start_date", exception.getStartDate());
        snapshot.put("start_time", exception.getStartTime());
        snapshot.put("end_date", exception.getEndDate());
        snapshot.put("end_time", exception.getEndTime());
        snapshot.put("location", exception.getLocation());
        snapshot.put("color", exception.getColor());
        return snapshot;
    }

    // --- парсинг op ---

    private static String opId(JsonNode op) {
        JsonNode node = op.get("opId");
        if (node == null || node.isNull()) {
            throw invalidOp("поле opId обязательно");
        }
        try {
            return UUID.fromString(node.asString()).toString(); // каноническая форма для сравнения с last_op_id
        } catch (IllegalArgumentException e) {
            throw invalidOp("opId должен быть uuid");
        }
    }

    private static String entityOf(JsonNode op) {
        return text(op, "entity");
    }

    private static String opType(JsonNode op) {
        return text(op, "opType");
    }

    private static String text(JsonNode op, String field) {
        JsonNode node = op.get(field);
        if (node == null || node.isNull() || node.asString().isBlank()) {
            throw invalidOp("поле " + field + " обязательно");
        }
        return node.asString();
    }

    private static UUID uid(JsonNode op) {
        JsonNode node = op.get("uid");
        if (node == null || node.isNull()) {
            throw invalidOp("поле uid обязательно (адресация строки, PROJECT.md §8)");
        }
        try {
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException e) {
            throw invalidOp("uid должен быть uuid");
        }
    }

    private static UUID parentUid(JsonNode op, String field) {
        JsonNode node = op.get(field);
        if (node == null || node.isNull()) {
            throw invalidOp("поле " + field + " обязательно для CREATE этой сущности");
        }
        try {
            return UUID.fromString(node.asString());
        } catch (IllegalArgumentException e) {
            throw invalidOp(field + " должен быть uuid");
        }
    }

    private static Long baseVersion(JsonNode op) {
        JsonNode node = op.get("baseVersion");
        if (node == null || node.isNull()) {
            throw invalidOp("поле baseVersion обязательно для UPDATE");
        }
        return node.asLong();
    }

    private static JsonNode changedFields(JsonNode op) {
        JsonNode fields = op.has("changedFields") ? op.get("changedFields") : op.get("fields");
        if (fields == null || fields.isNull() || !fields.isObject()) {
            throw invalidOp("CREATE/UPDATE требуют json-объект changedFields (алиас: fields)");
        }
        return fields;
    }

    /** Только ключи из белого списка сущности; неизвестные игнорируются, явный null декодируется в null. */
    private static Map<String, Object> decodeFields(JsonNode fields, Set<String> allowed) {
        Map<String, Object> decoded = new LinkedHashMap<>();
        for (String key : allowed) {
            if (!fields.has(key)) {
                continue;
            }
            JsonNode value = fields.get(key);
            decoded.put(key, value.isNull() ? null : decode(key, value));
        }
        return decoded;
    }

    private static Object decode(String key, JsonNode value) {
        return switch (key) {
            case "title", "description", "location", "color", "tz_id", "rrule", "name", "timezone" -> value.asString();
            case "all_day", "guest_access_enabled", "cancelled" -> value.asBoolean();
            case "start_date", "end_date", "series_end_date", "occurrence_date" -> LocalDate.parse(value.asString());
            case "start_time", "end_time" -> LocalTime.parse(value.asString());
            case "recurrence_kind" -> RecurrenceKind.valueOf(value.asString());
            case "kind" -> ScheduleKind.valueOf(value.asString());
            default -> throw invalidOp("неизвестное поле: " + key);
        };
    }

    // --- утилиты ---

    private static Membership ownerMembership(Schedule schedule, User user) {
        Membership membership = new Membership();
        membership.setSchedule(schedule);
        membership.setUser(user);
        membership.setRole(Role.OWNER);
        return membership;
    }

    private static AppliedOp skipped(String opId, String entity) {
        return new AppliedOp(opId, SKIPPED, entity, null);
    }

    private static AppliedOp rejected(String opId, String entity, Long entityId) {
        return new AppliedOp(opId, SyncMergeRules.REJECTED, entity, entityId);
    }

    /** Структурно неверный op: батч откатывается целиком (MVP, PROJECT.md §9), клиент уходит в retry. */
    private static ApiException invalidOp(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "SYNC_OP_INVALID", "Неверный sync-op: " + message);
    }
}
