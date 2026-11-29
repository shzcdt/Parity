package com.parity.service;

import com.parity.api.InviteDtos.CreateInviteRequest;
import com.parity.api.InviteDtos.InviteInfoResponse;
import com.parity.api.InviteDtos.InviteResponse;
import com.parity.api.InviteDtos.JoinByCodeRequest;
import com.parity.api.ScheduleDtos.ScheduleResponse;
import com.parity.domain.Invite;
import com.parity.domain.Membership;
import com.parity.domain.Role;
import com.parity.domain.Schedule;
import com.parity.domain.ScheduleKind;
import com.parity.repository.InviteRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

@Service
public class InviteService {

    private static final int RAW_TOKEN_BYTES = 24;
    private static final String INVITE_URL_PREFIX = "parity://invites/";
    /** PROJECT.md 14: «вечных» ссылок нет — дефолтный срок 30 дней. */
    private static final Duration DEFAULT_INVITE_TTL = Duration.ofDays(30);
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int CODE_LENGTH = 8;

    private final InviteRepository inviteRepository;
    private final ScheduleService scheduleService;
    private final PasswordEncoder passwordEncoder;

    private final SecureRandom random = new SecureRandom();

    public InviteService(InviteRepository inviteRepository,
                         ScheduleService scheduleService,
                         PasswordEncoder passwordEncoder) {
        this.inviteRepository = inviteRepository;
        this.scheduleService = scheduleService;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public InviteResponse create(Long userId, Long scheduleId, CreateInviteRequest request) {
        ScheduleService.ScheduleAccess access = scheduleService.requireAdminAccess(userId, scheduleId);
        Schedule schedule = access.schedule();
        com.parity.domain.User creator = scheduleService.getUser(userId);
        if (schedule.getKind() != ScheduleKind.GROUP) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "NOT_GROUP_SCHEDULE", "Личное расписание не раздаёт инвайты");
        }

        Role roleGranted = request.roleGranted() == null ? Role.MEMBER : request.roleGranted();
        if (roleGranted == Role.OWNER) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CANNOT_GRANT_OWNER",
                    "Роль создателя передаётся лично, не через инвайт");
        }
        if (roleGranted == Role.ADMIN && access.role() != Role.OWNER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OWNER_REQUIRED",
                    "Инвайт с ролью админа может создать только создатель");
        }

        boolean withPassword = request.password() != null && !request.password().isBlank();

        String rawToken = generateRawToken();
        Invite invite = new Invite();
        invite.setSchedule(schedule);
        invite.setCreatedBy(creator);
        invite.setTokenHash(TokenHasher.sha256(rawToken));
        invite.setRoleGranted(roleGranted);
        invite.setExpiresAt(request.expiresAt() != null ? request.expiresAt() : Instant.now().plus(DEFAULT_INVITE_TTL));
        invite.setMaxUses(request.maxUses());
        if (withPassword) {
            invite.setPasswordHash(passwordEncoder.encode(request.password()));
            invite.setCode(generateUniqueCode());
        }
        invite = inviteRepository.save(invite);

        return toResponse(invite, INVITE_URL_PREFIX + rawToken, true);
    }

    @Transactional(readOnly = true)
    public List<InviteResponse> list(Long userId, Long scheduleId) {
        scheduleService.requireAdminAccess(userId, scheduleId);
        return inviteRepository.findByScheduleIdAndRevokedAtIsNull(scheduleId).stream()
                .map(invite -> toResponse(invite, null, false))
                .toList();
    }

    @Transactional
    public void revoke(Long userId, Long scheduleId, Long inviteId) {
        scheduleService.requireAdminAccess(userId, scheduleId);
        Invite invite = inviteRepository.findById(inviteId)
                .filter(i -> i.getSchedule().getId().equals(scheduleId) && i.getRevokedAt() == null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "INVITE_NOT_FOUND", "Инвайт не найден"));
        invite.setRevokedAt(Instant.now());
    }

    @Transactional(readOnly = true)
    public InviteInfoResponse info(String rawToken) {
        Invite invite = requireUsableInvite(rawToken);
        Schedule schedule = invite.getSchedule();
        return new InviteInfoResponse(
                schedule.getId(),
                schedule.getName(),
                schedule.getKind(),
                schedule.getColor(),
                invite.getRoleGranted(),
                invite.getPasswordHash() != null);
    }

    /** Вступление по ссылке/QR (PROJECT.md 6.3). */
    @Transactional
    public ScheduleResponse acceptByToken(Long userId, String rawToken, String password) {
        Invite invite = requireUsableInvite(rawToken);
        return acceptInvite(invite, userId, password);
    }

    /** Вступление по коду+паролю — тот же инвайт, код = lookup-ключ (PROJECT.md 6.3). */
    @Transactional
    public ScheduleResponse acceptByCode(Long userId, JoinByCodeRequest request) {
        String code = request.code().trim().toUpperCase();
        Invite invite = inviteRepository.findByCodeForUpdate(code)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "INVITE_NOT_FOUND", "Инвайт не найден"));
        return acceptInvite(invite, userId, request.password());
    }

    private ScheduleResponse acceptInvite(Invite invite, Long userId, String password) {
        // Единая точка проверки пригодности — и для ссылки, и для кода (иначе join по коду
        // обходит revoked/expired/max_uses)
        validateUsable(invite);
        if (invite.getPasswordHash() != null) {
            if (password == null || password.isBlank()
                    || !passwordEncoder.matches(password, invite.getPasswordHash())) {
                throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_INVITE_PASSWORD", "Неверный пароль инвайта");
            }
        }

        com.parity.domain.User user = scheduleService.getUser(userId);
        if (user.isAnonymous() && !invite.getSchedule().isGuestAccessEnabled()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "GUEST_ACCESS_DISABLED",
                    "Это расписание не принимает гостей — зарегистрируйтесь");
        }

        // Инкремент после успешного создания членства: неудачные попытки (ALREADY_MEMBER и т.п.)
        // не должны накручивать счётчик использований
        Membership membership = scheduleService.createMembershipIfAbsent(invite.getSchedule(), userId, invite.getRoleGranted());
        invite.setUsedCount(invite.getUsedCount() + 1);
        return ScheduleResponse.of(invite.getSchedule(), membership.getRole());
    }

    private Invite requireUsableInvite(String rawToken) {
        Invite invite = inviteRepository.findByTokenHashForUpdate(TokenHasher.sha256(rawToken))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "INVITE_NOT_FOUND", "Инвайт не найден"));
        validateUsable(invite);
        return invite;
    }

    private void validateUsable(Invite invite) {
        if (invite.getRevokedAt() != null) {
            throw new ApiException(HttpStatus.GONE, "INVITE_REVOKED", "Инвайт отозван");
        }
        if (invite.getExpiresAt() != null && invite.getExpiresAt().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.GONE, "INVITE_EXPIRED", "Срок действия инвайта истёк");
        }
        if (invite.getMaxUses() != null && invite.getUsedCount() >= invite.getMaxUses()) {
            throw new ApiException(HttpStatus.GONE, "INVITE_EXHAUSTED", "Лимит использований инвайта исчерпан");
        }
    }

    private InviteResponse toResponse(Invite invite, String url, boolean includeSecret) {
        return new InviteResponse(
                invite.getId(),
                url,
                includeSecret ? invite.getCode() : null,
                invite.getRoleGranted(),
                invite.getPasswordHash() != null,
                invite.getExpiresAt(),
                invite.getMaxUses(),
                invite.getUsedCount(),
                invite.getCreatedAt());
    }

    private String generateRawToken() {
        byte[] bytes = new byte[RAW_TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String generateUniqueCode() {
        while (true) {
            StringBuilder builder = new StringBuilder(CODE_LENGTH);
            for (int i = 0; i < CODE_LENGTH; i++) {
                builder.append(CODE_ALPHABET.charAt(random.nextInt(CODE_ALPHABET.length())));
            }
            String code = builder.toString();
            if (inviteRepository.findByCode(code).isEmpty()) {
                return code;
            }
        }
    }
}
