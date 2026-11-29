package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.ScheduleService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.parity.api.ScheduleDtos.*;

@RestController
public class ScheduleController {

    private final ScheduleService scheduleService;

    public ScheduleController(ScheduleService scheduleService) {
        this.scheduleService = scheduleService;
    }

    @PostMapping("/schedules")
    @ResponseStatus(HttpStatus.CREATED)
    public ScheduleResponse create(@AuthenticationPrincipal UserPrincipal principal,
                                   @Valid @RequestBody CreateScheduleRequest request) {
        return scheduleService.create(principal.id(), request);
    }

    @GetMapping("/schedules/{scheduleId}")
    public ScheduleResponse get(@AuthenticationPrincipal UserPrincipal principal,
                                @PathVariable Long scheduleId) {
        return scheduleService.get(principal.id(), scheduleId);
    }

    @PatchMapping("/schedules/{scheduleId}")
    public ScheduleResponse update(@AuthenticationPrincipal UserPrincipal principal,
                                   @PathVariable Long scheduleId,
                                   @Valid @RequestBody UpdateScheduleRequest request) {
        return scheduleService.update(principal.id(), scheduleId, request);
    }

    @DeleteMapping("/schedules/{scheduleId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal UserPrincipal principal,
                       @PathVariable Long scheduleId) {
        scheduleService.delete(principal.id(), scheduleId);
    }

    @GetMapping("/me/schedules")
    public List<ScheduleResponse> mySchedules(@AuthenticationPrincipal UserPrincipal principal) {
        return scheduleService.listMine(principal.id());
    }

    @PostMapping("/schedules/{scheduleId}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@AuthenticationPrincipal UserPrincipal principal,
                      @PathVariable Long scheduleId) {
        scheduleService.leave(principal.id(), scheduleId);
    }

    @GetMapping("/schedules/{scheduleId}/members")
    public List<MemberResponse> members(@AuthenticationPrincipal UserPrincipal principal,
                                        @PathVariable Long scheduleId) {
        return scheduleService.listMembers(principal.id(), scheduleId);
    }

    @PostMapping("/schedules/{scheduleId}/members/{membershipId}/promote")
    public MemberResponse promote(@AuthenticationPrincipal UserPrincipal principal,
                                  @PathVariable Long scheduleId,
                                  @PathVariable Long membershipId) {
        return scheduleService.promote(principal.id(), scheduleId, membershipId);
    }

    @PostMapping("/schedules/{scheduleId}/members/{membershipId}/demote")
    public MemberResponse demote(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long scheduleId,
                                 @PathVariable Long membershipId) {
        return scheduleService.demote(principal.id(), scheduleId, membershipId);
    }

    /** Передача роли создателя (PROJECT.md 5.4: создатель покидает группу только после передачи). */
    @PostMapping("/schedules/{scheduleId}/owner")
    public MemberResponse transferOwnership(@AuthenticationPrincipal UserPrincipal principal,
                                            @PathVariable Long scheduleId,
                                            @Valid @RequestBody TransferOwnershipRequest request) {
        return scheduleService.transferOwnership(principal.id(), scheduleId, request.targetMembershipId());
    }

    @DeleteMapping("/schedules/{scheduleId}/members/{membershipId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(@AuthenticationPrincipal UserPrincipal principal,
                             @PathVariable Long scheduleId,
                             @PathVariable Long membershipId) {
        scheduleService.removeMember(principal.id(), scheduleId, membershipId);
    }
}
