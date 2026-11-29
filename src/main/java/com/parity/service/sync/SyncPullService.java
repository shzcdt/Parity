package com.parity.service.sync;

import com.parity.api.SyncDtos.*;
import com.parity.domain.*;
import com.parity.repository.*;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * Pull-половина синхронизации (PROJECT.md §9): REPEATABLE READ фиксирует boundary
 * = max(change_seq), затем range-scan по всем таблицам с join на membership.
 * Строки, ещё не участвующие в sync (change_seq NULL), в выдачу не попадают.
 */
@Service
public class SyncPullService {

    private static final String BOUNDARY_SQL = """
            SELECT GREATEST(
                COALESCE((SELECT MAX(change_seq) FROM users), 0),
                COALESCE((SELECT MAX(change_seq) FROM schedules), 0),
                COALESCE((SELECT MAX(change_seq) FROM memberships), 0),
                COALESCE((SELECT MAX(change_seq) FROM events), 0),
                COALESCE((SELECT MAX(change_seq) FROM event_exceptions), 0),
                COALESCE((SELECT MAX(change_seq) FROM invites), 0))
            """;

    private final SyncStateRepository syncStateRepository;
    private final UserRepository userRepository;
    private final ScheduleRepository scheduleRepository;
    private final MembershipRepository membershipRepository;
    private final EventRepository eventRepository;
    private final EventExceptionRepository eventExceptionRepository;
    private final InviteRepository inviteRepository;
    private final JdbcTemplate jdbc;

    public SyncPullService(SyncStateRepository syncStateRepository,
                           UserRepository userRepository,
                           ScheduleRepository scheduleRepository,
                           MembershipRepository membershipRepository,
                           EventRepository eventRepository,
                           EventExceptionRepository eventExceptionRepository,
                           InviteRepository inviteRepository,
                           JdbcTemplate jdbc) {
        this.syncStateRepository = syncStateRepository;
        this.userRepository = userRepository;
        this.scheduleRepository = scheduleRepository;
        this.membershipRepository = membershipRepository;
        this.eventRepository = eventRepository;
        this.eventExceptionRepository = eventExceptionRepository;
        this.inviteRepository = inviteRepository;
        this.jdbc = jdbc;
    }

    /** Unknown/чужой device или курсор «впереди» сервера → клиент обязан wipe + bootstrap (PROJECT.md §9). */
    private SyncState requireDevice(Long userId, UUID deviceId) {
        SyncState state = syncStateRepository.findById(deviceId)
                .orElseThrow(() -> cursorInvalidated());
        if (!state.getUser().getId().equals(userId)) {
            throw cursorInvalidated(); // смена аккаунта на этом устройстве
        }
        return state;
    }

    private static ApiException cursorInvalidated() {
        return new ApiException(HttpStatus.GONE, "CURSOR_INVALIDATED",
                "Курсор устройства недействителен — выполните bootstrap");
    }

    private long boundary() {
        Long value = jdbc.queryForObject(BOUNDARY_SQL, Long.class);
        return value == null ? 0L : value;
    }

    /**
     * Инкрементальный pull: изменения в окне (cursor, boundary], отфильтрованные по
     * активному членству / владению личным расписанием. Курсор устройства
     * продвигается на boundary.
     */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SyncResponse pull(Long userId, SyncRequest request) {
        SyncState state = requireDevice(userId, request.deviceId());
        long cursor = request.pullCursor();
        long boundary = boundary();
        if (cursor > boundary) {
            throw cursorInvalidated(); // сервер «отстал» от клиента — история недоступна
        }

        SyncChanges changes = collectChanges(userId, cursor, boundary);
        state.setPullCursor(boundary);

        return new SyncResponse(false, List.of(), changes);
    }

    /** Полный снапшот (первый вход / после 410): без фильтра по курсору, курсор устройства сбрасывается на boundary. */
    @Transactional(isolation = Isolation.REPEATABLE_READ)
    public SyncResponse bootstrap(Long userId, UUID deviceId) {
        long boundary = boundary();
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден"));

        SyncState state = syncStateRepository.findById(deviceId).orElse(null);
        if (state == null) {
            state = new SyncState(deviceId, user);
        } else if (!state.getUser().getId().equals(userId)) {
            // устройство перерегистрируется на другой аккаунт: курсор обнуляется вместе со снапшотом
            state = new SyncState(deviceId, user);
        }
        state.setPullCursor(boundary);
        syncStateRepository.save(state);

        return new SyncResponse(true, List.of(), collectChanges(userId, -1, boundary));
    }

    private SyncChanges collectChanges(Long userId, long cursor, long boundary) {
        List<UserRow> users = userRepository.findSyncWindow(userId, cursor, boundary).stream().map(u ->
                new UserRow(u.getId(), u.getUid(), u.getVersion(), u.getChangeSeq(), u.getDeletedAt(),
                        u.getUsername(), u.isAnonymous())).toList();

        List<ScheduleRow> schedules = scheduleRepository.findSyncWindow(userId, cursor, boundary).stream().map(s ->
                new ScheduleRow(s.getId(), s.getUid(), s.getVersion(), s.getChangeSeq(), s.getDeletedAt(),
                        s.getKind().name(), s.getName(), s.getColor(), s.isGuestAccessEnabled(),
                        s.getOwner() == null ? null : s.getOwner().getId(), s.getTimezone())).toList();

        List<MembershipRow> memberships = membershipRepository.findSyncWindow(userId, cursor, boundary).stream().map(m ->
                new MembershipRow(m.getId(), m.getUid(), m.getVersion(), m.getChangeSeq(), m.getDeletedAt(),
                        m.getSchedule().getId(), m.getUser().getId(), m.getRole().name(), m.getStatus().name(),
                        m.isNotificationEnabled(), m.getJoinedAt(), m.getLeftAt())).toList();

        List<EventRow> events = eventRepository.findSyncWindow(userId, cursor, boundary).stream().map(e ->
                new EventRow(e.getId(), e.getUid(), e.getVersion(), e.getChangeSeq(), e.getDeletedAt(),
                        e.getSchedule().getId(), e.getTitle(), e.getDescription(), e.getLocation(), e.getColor(),
                        e.isAllDay(), e.getStartDate(), e.getStartTime(), e.getEndDate(), e.getEndTime(),
                        e.getTzId(), e.getRecurrenceKind().name(), e.getRrule(), e.getSeriesEndDate(),
                        e.getCreatedBy() == null ? null : e.getCreatedBy().getId())).toList();

        List<EventExceptionRow> exceptions = eventExceptionRepository.findSyncWindow(userId, cursor, boundary).stream().map(x ->
                new EventExceptionRow(x.getId(), x.getUid(), x.getVersion(), x.getChangeSeq(), x.getDeletedAt(),
                        x.getEvent().getId(), x.getOccurrenceDate(), x.isCancelled(),
                        x.getTitle(), x.getStartDate(), x.getStartTime(), x.getEndDate(), x.getEndTime(),
                        x.getLocation(), x.getColor())).toList();

        List<InviteRow> invites = inviteRepository.findSyncWindow(userId, cursor, boundary).stream().map(i ->
                new InviteRow(i.getId(), i.getUid(), i.getVersion(), i.getChangeSeq(), i.getDeletedAt(),
                        i.getSchedule().getId(), i.getCode(), i.getRoleGranted().name(), i.getPasswordHash() != null,
                        i.getExpiresAt(), i.getMaxUses(), i.getUsedCount(), i.getRevokedAt(),
                        i.getCreatedBy().getId())).toList();

        // Отозванные членства в окне → клиент чистит локальные копии этих расписаний
        List<Long> revokedScheduleIds = memberships.stream()
                .filter(m -> m.leftAt() != null || m.deletedAt() != null)
                .map(MembershipRow::scheduleId)
                .distinct()
                .toList();

        return new SyncChanges(users, schedules, memberships, events, exceptions, invites,
                revokedScheduleIds, boundary);
    }
}
