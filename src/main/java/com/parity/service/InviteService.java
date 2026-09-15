package com.parity.service;

import com.parity.api.InviteDtos.CreateInviteRequest;
import com.parity.api.InviteDtos.InviteInfoResponse;
import com.parity.api.InviteDtos.InviteResponse;
import com.parity.api.ScheduleDtos.ScheduleResponse;
import com.parity.domain.Invite;
import com.parity.domain.Role;
import com.parity.domain.Schedule;
import com.parity.domain.User;
import com.parity.repository.InviteRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

@Service
public class InviteService {

    private static final int RAW_TOKEN_BYTES = 24;
    private static final String INVITE_URL_PREFIX = "parity://invites/";

    private final InviteRepository inviteRepository;
    private final ScheduleService scheduleService;

    private final SecureRandom random = new SecureRandom();

    public InviteService(InviteRepository inviteRepository,
                         ScheduleService scheduleService) {
        this.inviteRepository = inviteRepository;
        this.scheduleService = scheduleService;
    }

    @Transactional
    public InviteResponse create(Long userId, Long scheduleId, CreateInviteRequest request) {
        Schedule schedule = scheduleService.requireAdminMembership(userId, scheduleId).getSchedule();
        User creator = scheduleService.getUser(userId);

        String rawToken = generateRawToken();
        Invite invite = new Invite();
        invite.setSchedule(schedule);
        invite.setTokenHash(TokenHasher.sha256(rawToken));
        invite.setExpiresAt(request.expiresAt());
        invite.setMaxUses(request.maxUses());
        invite.setCreatedBy(creator);
        invite = inviteRepository.save(invite);

        return toResponse(invite, INVITE_URL_PREFIX + rawToken);
    }

    @Transactional(readOnly = true)
    public List<InviteResponse> list(Long userId, Long scheduleId) {
        scheduleService.requireAdminMembership(userId, scheduleId);
        return inviteRepository.findByScheduleIdAndRevokedAtIsNull(scheduleId).stream()
                .map(invite -> toResponse(invite, null))
                .toList();
    }

    @Transactional
    public void revoke(Long userId, Long scheduleId, Long inviteId) {
        scheduleService.requireAdminMembership(userId, scheduleId);
        Invite invite = inviteRepository.findById(inviteId)
                .filter(i -> i.getSchedule().getId().equals(scheduleId) && i.getRevokedAt() == null)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "INVITE_NOT_FOUND", "Инвайт не найден"));
        invite.setRevokedAt(Instant.now());
    }

    @Transactional
    public InviteInfoResponse info(String rawToken) {
        Invite invite = inviteRepository.findByTokenHashForUpdate(TokenHasher.sha256(rawToken))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "INVITE_NOT_FOUND", "Инвайт не найден"));
        validateUsable(invite);
        Schedule schedule = invite.getSchedule();
        return new InviteInfoResponse(schedule.getId(), schedule.getTitle(),
                schedule.getUniversity(), schedule.getGroupName());
    }

    @Transactional
    public ScheduleResponse accept(Long userId, String rawToken) {
        Invite invite = inviteRepository.findByTokenHashForUpdate(TokenHasher.sha256(rawToken))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "INVITE_NOT_FOUND", "Инвайт не найден"));
        validateUsable(invite);
        invite.setUsedCount(invite.getUsedCount() + 1);

        Schedule schedule = invite.getSchedule();
        scheduleService.createMembershipIfAbsent(schedule, userId);
        return ScheduleResponse.of(schedule, Role.STUDENT);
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

    private InviteResponse toResponse(Invite invite, String url) {
        return new InviteResponse(invite.getId(), url, invite.getExpiresAt(),
                invite.getMaxUses(), invite.getUsedCount(), invite.getCreatedAt());
    }

    private String generateRawToken() {
        byte[] bytes = new byte[RAW_TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
