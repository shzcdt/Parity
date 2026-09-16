package com.parity.service;

import com.parity.api.ScheduleDtos.*;
import com.parity.domain.Membership;
import com.parity.domain.Role;
import com.parity.domain.Schedule;
import com.parity.domain.User;
import com.parity.repository.LessonOverrideRepository;
import com.parity.repository.LessonRepository;
import com.parity.repository.MembershipRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.repository.UserRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;

@Service
public class ScheduleService {

    private static final String JOIN_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int JOIN_CODE_LENGTH = 7;

    private final ScheduleRepository scheduleRepository;
    private final MembershipRepository membershipRepository;
    private final UserRepository userRepository;
    private final LessonRepository lessonRepository;
    private final LessonOverrideRepository lessonOverrideRepository;
    private final PasswordEncoder passwordEncoder;

    private final SecureRandom random = new SecureRandom();

    public ScheduleService(ScheduleRepository scheduleRepository,
                           MembershipRepository membershipRepository,
                           UserRepository userRepository,
                           LessonRepository lessonRepository,
                           LessonOverrideRepository lessonOverrideRepository,
                           PasswordEncoder passwordEncoder) {
        this.scheduleRepository = scheduleRepository;
        this.membershipRepository = membershipRepository;
        this.userRepository = userRepository;
        this.lessonRepository = lessonRepository;
        this.lessonOverrideRepository = lessonOverrideRepository;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public ScheduleResponse create(Long userId, CreateScheduleRequest request) {
        validateTimezone(request.timezone());
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден"));

        Schedule schedule = new Schedule();
        schedule.setTitle(request.title());
        schedule.setJoinCode(generateUniqueJoinCode());
        schedule.setPasswordHash(passwordEncoder.encode(request.password()));
        schedule.setUniversity(request.university());
        schedule.setGroupName(request.groupName());
        schedule.setTimezone(request.timezone());
        Schedule saved = scheduleRepository.save(schedule);

        Membership membership = new Membership();
        membership.setSchedule(saved);
        membership.setUser(user);
        membership.setRole(Role.ADMIN);
        membershipRepository.save(membership);

        return ScheduleResponse.of(saved, Role.ADMIN);
    }

    @Transactional(readOnly = true)
    public ScheduleResponse get(Long userId, Long scheduleId) {
        Membership membership = requireActiveMembership(userId, scheduleId);
        return ScheduleResponse.of(membership.getSchedule(), membership.getRole());
    }

    @Transactional(readOnly = true)
    public List<ScheduleResponse> listMine(Long userId) {
        return membershipRepository.findActiveByUserId(userId).stream()
                .map(membership -> ScheduleResponse.of(membership.getSchedule(), membership.getRole()))
                .toList();
    }

    @Transactional
    public ScheduleResponse update(Long userId, Long scheduleId, UpdateScheduleRequest request) {
        Membership membership = requireActiveMembership(userId, scheduleId);
        requireAdmin(membership);
        Schedule schedule = membership.getSchedule();

        if (request.title() != null) {
            schedule.setTitle(request.title());
        }
        if (request.password() != null) {
            schedule.setPasswordHash(passwordEncoder.encode(request.password()));
        }
        if (request.university() != null) {
            schedule.setUniversity(request.university().isBlank() ? null : request.university());
        }
        if (request.groupName() != null) {
            schedule.setGroupName(request.groupName().isBlank() ? null : request.groupName());
        }
        if (request.timezone() != null) {
            validateTimezone(request.timezone());
            schedule.setTimezone(request.timezone());
        }

        Schedule saved = scheduleRepository.save(schedule);
        return ScheduleResponse.of(saved, membership.getRole());
    }

    @Transactional
    public void delete(Long userId, Long scheduleId) {
        Membership membership = requireActiveMembership(userId, scheduleId);
        requireAdmin(membership);
        scheduleRepository.delete(membership.getSchedule());
    }

    @Transactional
    public void reset(Long userId, Long scheduleId) {
        Membership membership = requireActiveMembership(userId, scheduleId);
        requireAdmin(membership);
        lessonOverrideRepository.deleteByScheduleId(scheduleId);
        lessonRepository.deleteByScheduleId(scheduleId);
        lessonRepository.flush();
    }

    @Transactional
    public ScheduleResponse joinByCode(Long userId, JoinRequest request) {
        Schedule schedule = scheduleRepository.findByJoinCode(request.joinCode().trim().toUpperCase())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SCHEDULE_NOT_FOUND", "Расписание не найдено"));

        if (!passwordEncoder.matches(request.password(), schedule.getPasswordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SCHEDULE_PASSWORD", "Неверный пароль расписания");
        }
        Membership membership = createMembershipIfAbsent(schedule, userId);
        return ScheduleResponse.of(schedule, membership.getRole());
    }

    @Transactional
    public Membership createMembershipIfAbsent(Schedule schedule, Long userId) {
        if (membershipRepository.findByScheduleIdAndUserIdAndLeftAtIsNull(schedule.getId(), userId).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_MEMBER", "Пользователь уже состоит в расписании");
        }
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден"));
        Membership membership = new Membership();
        membership.setSchedule(schedule);
        membership.setUser(user);
        membership.setRole(Role.STUDENT);
        return membershipRepository.save(membership);
    }

    @Transactional
    public void leave(Long userId, Long scheduleId) {
        Schedule schedule = scheduleRepository.findByIdForUpdate(scheduleId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SCHEDULE_NOT_FOUND", "Расписание не найдено"));
        Membership membership = membershipRepository
                .findByScheduleIdAndUserIdAndLeftAtIsNull(scheduleId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMBERSHIP_NOT_FOUND", "Вы не состоите в этом расписании"));

        if (membership.getRole() == Role.ADMIN) {
            long activeAdmins = membershipRepository.countByScheduleIdAndRoleAndLeftAtIsNull(scheduleId, Role.ADMIN);
            if (activeAdmins <= 1) {
                throw new ApiException(HttpStatus.CONFLICT, "LAST_ADMIN_CANNOT_LEAVE",
                        "Последний администратор не может покинуть расписание");
            }
        }
        membership.setLeftAt(java.time.Instant.now());
    }

    @Transactional(readOnly = true)
    public List<MemberResponse> listMembers(Long userId, Long scheduleId) {
        requireActiveMembership(userId, scheduleId);
        return membershipRepository.findByScheduleIdAndLeftAtIsNull(scheduleId).stream()
                .map(membership -> new MemberResponse(
                        membership.getId(),
                        membership.getUser().getId(),
                        membership.getUser().getUsername(),
                        membership.getRole(),
                        membership.getJoinedAt()))
                .toList();
    }

    @Transactional
    public MemberResponse promote(Long userId, Long scheduleId, Long membershipId) {
        Membership actor = requireActiveMembership(userId, scheduleId);
        requireAdmin(actor);
        Membership target = membershipRepository.findById(membershipId)
                .filter(m -> m.getSchedule().getId().equals(scheduleId) && m.getLeftAt() == null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMBERSHIP_NOT_FOUND", "Участник не найден"));

        if (target.getRole() != Role.ADMIN) {
            target.setRole(Role.ADMIN);
        }
        return new MemberResponse(
                target.getId(),
                target.getUser().getId(),
                target.getUser().getUsername(),
                target.getRole(),
                target.getJoinedAt());
    }

    @Transactional
    public void removeMember(Long userId, Long scheduleId, Long membershipId) {
        Membership actor = requireActiveMembership(userId, scheduleId);
        requireAdmin(actor);
        Membership target = membershipRepository.findById(membershipId)
                .filter(m -> m.getSchedule().getId().equals(scheduleId) && m.getLeftAt() == null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "MEMBERSHIP_NOT_FOUND", "Участник не найден"));

        if (target.getRole() == Role.ADMIN) {
            throw new ApiException(HttpStatus.CONFLICT, "CANNOT_REMOVE_ADMIN",
                    "Администратора нельзя удалить из расписания");
        }
        if (target.getId().equals(actor.getId())) {
            throw new ApiException(HttpStatus.CONFLICT, "USE_LEAVE_ENDPOINT",
                    "Для собственного выхода используйте POST /schedules/{id}/leave");
        }
        target.setLeftAt(java.time.Instant.now());
    }

    private Membership requireActiveMembership(Long userId, Long scheduleId) {
        return membershipRepository.findByScheduleIdAndUserIdAndLeftAtIsNull(scheduleId, userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SCHEDULE_NOT_FOUND", "Расписание не найдено"));
    }

    @Transactional(readOnly = true)
    public String getTimezone(Long userId, Long scheduleId) {
        return requireActiveMembership(userId, scheduleId).getSchedule().getTimezone();
    }

    @Transactional(readOnly = true)
    public Membership requireAdminMembership(Long userId, Long scheduleId) {
        Membership membership = requireActiveMembership(userId, scheduleId);
        requireAdmin(membership);
        return membership;
    }

    @Transactional(readOnly = true)
    public User getUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "USER_NOT_FOUND", "Пользователь не найден"));
    }

    private void requireAdmin(Membership membership) {
        if (membership.getRole() != Role.ADMIN) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ADMIN_REQUIRED", "Требуются права администратора");
        }
    }

    private void validateTimezone(String timezone) {
        try {
            ZoneId.of(timezone);
        } catch (DateTimeException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIMEZONE", "Некорректный часовой пояс: " + timezone);
        }
    }

    private String generateUniqueJoinCode() {
        while (true) {
            StringBuilder builder = new StringBuilder(JOIN_CODE_LENGTH);
            for (int i = 0; i < JOIN_CODE_LENGTH; i++) {
                builder.append(JOIN_CODE_ALPHABET.charAt(random.nextInt(JOIN_CODE_ALPHABET.length())));
            }
            String code = builder.toString();
            if (scheduleRepository.findByJoinCode(code).isEmpty()) {
                return code;
            }
        }
    }
}
