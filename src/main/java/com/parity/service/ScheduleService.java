package com.parity.service;

import com.parity.api.ScheduleDtos.*;
import com.parity.domain.Membership;
import com.parity.domain.Role;
import com.parity.domain.Schedule;
import com.parity.domain.ScheduleKind;
import com.parity.domain.User;
import com.parity.repository.MembershipRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.repository.UserRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

@Service
public class ScheduleService {

    public static final String DEFAULT_PERSONAL_NAME = "Моё расписание";
    public static final String DEFAULT_TIMEZONE = "Europe/Moscow";

    private final ScheduleRepository scheduleRepository;
    private final MembershipRepository membershipRepository;
    private final UserRepository userRepository;

    public ScheduleService(ScheduleRepository scheduleRepository,
                           MembershipRepository membershipRepository,
                           UserRepository userRepository) {
        this.scheduleRepository = scheduleRepository;
        this.membershipRepository = membershipRepository;
        this.userRepository = userRepository;
    }

    /** Доступ к расписанию: роль через membership для GROUP; для PERSONAL владелец получает OWNER. */
    public record ScheduleAccess(Schedule schedule, Role role) {
    }

    /** Дефолтное «Моё расписание» — создаётся при любом способе появления пользователя. */
    @Transactional
    public Schedule createDefaultPersonal(User user) {
        Schedule schedule = new Schedule();
        schedule.setKind(ScheduleKind.PERSONAL);
        schedule.setName(DEFAULT_PERSONAL_NAME);
        schedule.setOwner(user);
        schedule.setTimezone(DEFAULT_TIMEZONE);
        return scheduleRepository.save(schedule);
    }

    @Transactional
    public ScheduleResponse create(Long userId, CreateScheduleRequest request) {
        validateTimezone(request.timezone());
        User user = getUser(userId);

        Schedule schedule = new Schedule();
        schedule.setName(request.name());
        schedule.setColor(request.color());
        schedule.setTimezone(request.timezone());

        if (request.kind() == ScheduleKind.GROUP) {
            if (user.isAnonymous()) {
                throw new ApiException(HttpStatus.FORBIDDEN, "GUEST_FORBIDDEN",
                        "Гость не может создавать групповые расписания — зарегистрируйтесь");
            }
            schedule.setKind(ScheduleKind.GROUP);
            schedule.setGuestAccessEnabled(Boolean.TRUE.equals(request.guestAccessEnabled()));
            Schedule saved = scheduleRepository.save(schedule);
            membershipRepository.save(newMember(saved, user, Role.OWNER));
            return ScheduleResponse.of(saved, Role.OWNER);
        }

        schedule.setKind(ScheduleKind.PERSONAL);
        schedule.setOwner(user);
        Schedule saved = scheduleRepository.save(schedule);
        return ScheduleResponse.of(saved, Role.OWNER);
    }

    @Transactional(readOnly = true)
    public ScheduleResponse get(Long userId, Long scheduleId) {
        ScheduleAccess access = resolveAccess(userId, scheduleId);
        return ScheduleResponse.of(access.schedule(), access.role());
    }

    @Transactional(readOnly = true)
    public List<ScheduleResponse> listMine(Long userId) {
        List<ScheduleResponse> result = new ArrayList<>();
        scheduleRepository.findByOwnerId(userId).stream()
                .sorted(java.util.Comparator.comparing(Schedule::getCreatedAt))
                .forEach(schedule -> result.add(ScheduleResponse.of(schedule, Role.OWNER)));
        membershipRepository.findActiveByUserId(userId).stream()
                .sorted(java.util.Comparator.comparing(Membership::getJoinedAt))
                .forEach(membership -> result.add(ScheduleResponse.of(membership.getSchedule(), membership.getRole())));
        return result;
    }

    @Transactional
    public ScheduleResponse update(Long userId, Long scheduleId, UpdateScheduleRequest request) {
        Schedule schedule = scheduleRepository.findByIdForUpdate(scheduleId)
                .orElseThrow(() -> scheduleNotFound());
        ScheduleAccess access = resolveAccessFor(userId, schedule);
        requireAdmin(access);

        // Перевод личное ↔ групповое (PROJECT.md 6.1)
        if (request.kind() != null && request.kind() != schedule.getKind()) {
            if (request.kind() == ScheduleKind.GROUP) {
                promotePersonalToGroup(userId, schedule);
            } else {
                demoteGroupToPersonal(userId, access, schedule);
            }
        }

        if (request.name() != null) {
            schedule.setName(request.name());
        }
        if (request.color() != null) {
            schedule.setColor(request.color().isBlank() ? null : request.color());
        }
        if (request.timezone() != null) {
            validateTimezone(request.timezone());
            schedule.setTimezone(request.timezone());
        }
        if (request.guestAccessEnabled() != null && schedule.getKind() == ScheduleKind.GROUP) {
            schedule.setGuestAccessEnabled(request.guestAccessEnabled());
        }

        Schedule saved = scheduleRepository.save(schedule);
        return ScheduleResponse.of(saved, resolveAccessFor(userId, saved).role());
    }

    private void promotePersonalToGroup(Long userId, Schedule schedule) {
        User user = getUser(userId);
        schedule.setKind(ScheduleKind.GROUP);
        schedule.setOwner(null);
        schedule.setGuestAccessEnabled(false);
        membershipRepository.save(newMember(schedule, user, Role.OWNER));
    }

    private void demoteGroupToPersonal(Long userId, ScheduleAccess access, Schedule schedule) {
        if (access.role() != Role.OWNER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWNER_REQUIRED", "Перевести в личное может только создатель");
        }
        long activeMembers = membershipRepository.countByScheduleIdAndLeftAtIsNull(schedule.getId());
        if (activeMembers > 1) {
            throw new ApiException(HttpStatus.CONFLICT, "GROUP_HAS_MEMBERS",
                    "В расписании есть другие участники — перевести в личное нельзя");
        }
        Membership ownerMembership = membershipRepository
                .findByScheduleIdAndUserIdAndLeftAtIsNull(schedule.getId(), userId)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "MEMBERSHIP_NOT_FOUND", "Членство не найдено"));
        ownerMembership.setLeftAt(Instant.now());
        schedule.setKind(ScheduleKind.PERSONAL);
        schedule.setOwner(ownerMembership.getUser());
    }

    @Transactional
    public void delete(Long userId, Long scheduleId) {
        Schedule schedule = scheduleRepository.findByIdForUpdate(scheduleId)
                .orElseThrow(() -> scheduleNotFound());
        Role role;
        if (schedule.getKind() == ScheduleKind.PERSONAL) {
            // getId() у lazy-прокси не инициализирует сущность
            if (schedule.getOwner() == null || !schedule.getOwner().getId().equals(userId)) {
                throw scheduleNotFound();
            }
            role = Role.OWNER;
        } else {
            // Проекция вместо сущности: managed Membership в сессии при удалении Schedule
            // роняет flush (TransientPropertyValueException)
            role = membershipRepository.findActiveRole(scheduleId, userId)
                    .orElseThrow(() -> scheduleNotFound());
        }
        if (role != Role.OWNER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWNER_REQUIRED", "Удалить расписание может только создатель");
        }
        scheduleRepository.delete(schedule);
    }

    @Transactional
    public void leave(Long userId, Long scheduleId) {
        Schedule schedule = scheduleRepository.findByIdForUpdate(scheduleId)
                .orElseThrow(() -> scheduleNotFound());
        Membership membership = membershipRepository
                .findByScheduleIdAndUserIdAndLeftAtIsNull(scheduleId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMBERSHIP_NOT_FOUND",
                        schedule.getKind() == ScheduleKind.GROUP
                                ? "Вы не состоите в этом расписании"
                                : "Личное расписание нельзя покинуть"));

        if (membership.getRole() == Role.OWNER) {
            throw new ApiException(HttpStatus.CONFLICT, "OWNER_CANNOT_LEAVE",
                    "Сначала передайте роль создателя другому участнику");
        }
        membership.setLeftAt(Instant.now());
    }

    /** Передача роли создателя (PROJECT.md 5.2/5.4): только OWNER, внутри одной транзакции. */
    @Transactional
    public MemberResponse transferOwnership(Long userId, Long scheduleId, Long targetMembershipId) {
        Schedule schedule = scheduleRepository.findByIdForUpdate(scheduleId)
                .orElseThrow(() -> scheduleNotFound());
        if (schedule.getKind() == ScheduleKind.PERSONAL) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NOT_GROUP_SCHEDULE", "У личного расписания нет ролей");
        }
        Membership actor = requireActiveMembership(userId, scheduleId);
        if (actor.getRole() != Role.OWNER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWNER_REQUIRED", "Передать роль может только создатель");
        }
        Membership target = membershipRepository.findById(targetMembershipId)
                .filter(m -> m.getSchedule().getId().equals(scheduleId) && m.getLeftAt() == null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMBERSHIP_NOT_FOUND", "Участник не найден"));
        if (target.getId().equals(actor.getId())) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_OWNER", "Вы уже являетесь создателем");
        }

        // Порядок важен для unique index «ровно один OWNER»: сначала снять с себя.
        actor.setRole(Role.ADMIN);
        target.setRole(Role.OWNER);
        return toMemberResponse(target);
    }

    @Transactional(readOnly = true)
    public List<MemberResponse> listMembers(Long userId, Long scheduleId) {
        ScheduleAccess access = resolveAccess(userId, scheduleId);
        if (access.schedule().getKind() == ScheduleKind.PERSONAL) {
            return List.of();
        }
        return membershipRepository.findByScheduleIdAndLeftAtIsNull(scheduleId).stream()
                .map(this::toMemberResponse)
                .toList();
    }

    /** Назначить админом — только создатель (PROJECT.md 5.2). */
    @Transactional
    public MemberResponse promote(Long userId, Long scheduleId, Long membershipId) {
        return changeRole(userId, scheduleId, membershipId, Role.ADMIN);
    }

    /** Снять админа — только создатель (PROJECT.md 5.4). */
    @Transactional
    public MemberResponse demote(Long userId, Long scheduleId, Long membershipId) {
        return changeRole(userId, scheduleId, membershipId, Role.MEMBER);
    }

    private MemberResponse changeRole(Long userId, Long scheduleId, Long membershipId, Role newRole) {
        ScheduleAccess access = resolveAccess(userId, scheduleId);
        requireRole(access, Role.OWNER);
        Membership target = membershipRepository.findById(membershipId)
                .filter(m -> m.getSchedule().getId().equals(scheduleId) && m.getLeftAt() == null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMBERSHIP_NOT_FOUND", "Участник не найден"));

        if (target.getRole() == Role.OWNER) {
            throw new ApiException(HttpStatus.CONFLICT, "CANNOT_CHANGE_OWNER",
                    "Роль создателя меняется только через передачу");
        }
        if (target.getRole() == newRole) {
            return toMemberResponse(target); // идемпотентно
        }
        target.setRole(newRole);
        return toMemberResponse(target);
    }

    @Transactional
    public void removeMember(Long userId, Long scheduleId, Long membershipId) {
        ScheduleAccess actor = resolveAccess(userId, scheduleId);
        requireAdmin(actor);
        Membership target = membershipRepository.findById(membershipId)
                .filter(m -> m.getSchedule().getId().equals(scheduleId) && m.getLeftAt() == null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMBERSHIP_NOT_FOUND", "Участник не найден"));
        Membership actorMembership = membershipRepository
                .findByScheduleIdAndUserIdAndLeftAtIsNull(scheduleId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMBERSHIP_NOT_FOUND", "Членство не найдено"));

        // Само-удаление проверяем первым: сообщение «используйте leave» понятнее, чем роль-ошибка
        if (target.getId().equals(actorMembership.getId())) {
            throw new ApiException(HttpStatus.CONFLICT, "USE_LEAVE_ENDPOINT",
                    "Для собственного выхода используйте POST /schedules/{id}/leave");
        }
        if (target.getRole() == Role.OWNER) {
            throw new ApiException(HttpStatus.CONFLICT, "CANNOT_REMOVE_OWNER",
                    "Создателя нельзя удалить — сначала передайте роль");
        }
        if (target.getRole() == Role.ADMIN && actor.role() != Role.OWNER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWNER_REQUIRED", "Удалять админов может только создатель");
        }
        target.setLeftAt(Instant.now());
    }

    /** Вступление через инвайт: роль выдаётся инвайтом (InviteService). */
    @Transactional
    public Membership createMembershipIfAbsent(Schedule schedule, Long userId, Role role) {
        if (membershipRepository.findByScheduleIdAndUserIdAndLeftAtIsNull(schedule.getId(), userId).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_MEMBER", "Пользователь уже состоит в расписании");
        }
        User user = getUser(userId);
        return membershipRepository.save(newMember(schedule, user, role));
    }

    @Transactional(readOnly = true)
    public String getTimezone(Long userId, Long scheduleId) {
        return resolveAccess(userId, scheduleId).schedule().getTimezone();
    }

    @Transactional(readOnly = true)
    public ScheduleAccess requireAdminAccess(Long userId, Long scheduleId) {
        ScheduleAccess access = resolveAccess(userId, scheduleId);
        requireAdmin(access);
        return access;
    }

    @Transactional(readOnly = true)
    public User getUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден"));
    }

    private ScheduleAccess resolveAccess(Long userId, Long scheduleId) {
        Schedule schedule = scheduleRepository.findById(scheduleId)
                .orElseThrow(() -> scheduleNotFound());
        return resolveAccessFor(userId, schedule);
    }

    private ScheduleAccess resolveAccessFor(Long userId, Schedule schedule) {
        if (schedule.getKind() == ScheduleKind.PERSONAL) {
            if (schedule.getOwner() != null && schedule.getOwner().getId().equals(userId)) {
                return new ScheduleAccess(schedule, Role.OWNER);
            }
            throw scheduleNotFound();
        }
        Membership membership = membershipRepository
                .findByScheduleIdAndUserIdAndLeftAtIsNull(schedule.getId(), userId)
                .orElseThrow(() -> scheduleNotFound());
        return new ScheduleAccess(schedule, membership.getRole());
    }

    private Membership requireActiveMembership(Long userId, Long scheduleId) {
        return membershipRepository.findByScheduleIdAndUserIdAndLeftAtIsNull(scheduleId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMBERSHIP_NOT_FOUND", "Членство не найдено"));
    }

    private Membership newMember(Schedule schedule, User user, Role role) {
        Membership membership = new Membership();
        membership.setSchedule(schedule);
        membership.setUser(user);
        membership.setRole(role);
        return membership;
    }

    private MemberResponse toMemberResponse(Membership membership) {
        return new MemberResponse(
                membership.getId(),
                membership.getUser().getId(),
                membership.getUser().getUsername(),
                membership.getRole(),
                membership.getJoinedAt());
    }

    private void requireAdmin(ScheduleAccess access) {
        if (access.role() != Role.ADMIN && access.role() != Role.OWNER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED", "Требуются права администратора");
        }
    }

    private void requireRole(ScheduleAccess access, Role required) {
        if (access.role() != required) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWNER_REQUIRED", "Требуются права создателя");
        }
    }

    private ApiException scheduleNotFound() {
        // Не раскрываем существование расписания неучастнику (PROJECT.md 5.4)
        return new ApiException(HttpStatus.NOT_FOUND, "SCHEDULE_NOT_FOUND", "Расписание не найдено");
    }

    private void validateTimezone(String timezone) {
        try {
            ZoneId.of(timezone);
        } catch (DateTimeException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIMEZONE", "Некорректный часовой пояс: " + timezone);
        }
    }
}
