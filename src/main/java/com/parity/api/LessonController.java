package com.parity.api;

import com.parity.api.LessonDtos.CancelRequest;
import com.parity.api.ScheduleDtos.ScheduleResponse;
import com.parity.security.UserPrincipal;
import com.parity.service.LessonEditService;
import com.parity.service.LessonService;
import com.parity.service.OccurrenceService;
import com.parity.service.ScheduleService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static com.parity.api.LessonDtos.*;

@RestController
public class LessonController {

    private final LessonService lessonService;
    private final LessonEditService lessonEditService;
    private final OccurrenceService occurrenceService;
    private final ScheduleService scheduleService;

    public LessonController(LessonService lessonService,
                            LessonEditService lessonEditService,
                            OccurrenceService occurrenceService,
                            ScheduleService scheduleService) {
        this.lessonService = lessonService;
        this.lessonEditService = lessonEditService;
        this.occurrenceService = occurrenceService;
        this.scheduleService = scheduleService;
    }

    @PostMapping("/schedules/{scheduleId}/lessons")
    @ResponseStatus(HttpStatus.CREATED)
    public LessonResponse create(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long scheduleId,
                                 @Valid @RequestBody CreateLessonRequest request) {
        return lessonService.create(principal.id(), scheduleId, request);
    }

    @GetMapping("/lessons/{lessonId}")
    public LessonResponse get(@AuthenticationPrincipal UserPrincipal principal,
                              @PathVariable Long lessonId) {
        return lessonService.get(principal.id(), lessonId);
    }

    @PatchMapping("/lessons/{lessonId}")
    public LessonResponse update(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long lessonId,
                                 @Valid @RequestBody UpdateLessonRequest request) {
        return lessonService.update(principal.id(), lessonId, request);
    }

    @DeleteMapping("/lessons/{lessonId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal UserPrincipal principal,
                       @PathVariable Long lessonId) {
        lessonService.delete(principal.id(), lessonId);
    }

    @PostMapping("/lessons/{lessonId}/occurrences/{occurrenceDate}/edit")
    public EditResponse edit(@AuthenticationPrincipal UserPrincipal principal,
                             @PathVariable Long lessonId,
                             @PathVariable LocalDate occurrenceDate,
                             @Valid @RequestBody EditRequest request) {
        return lessonEditService.edit(principal.id(), lessonId, occurrenceDate, request);
    }

    @PostMapping("/lessons/{lessonId}/occurrences/{occurrenceDate}/cancel")
    public EditResponse cancel(@AuthenticationPrincipal UserPrincipal principal,
                               @PathVariable Long lessonId,
                               @PathVariable LocalDate occurrenceDate,
                               @RequestBody(required = false) CancelRequest request) {
        String reason = request != null ? request.reason() : null;
        boolean notify = request != null && Boolean.TRUE.equals(request.notifyFlag());
        return lessonService.cancelOccurrence(principal.id(), lessonId, occurrenceDate, reason, notify);
    }

    @DeleteMapping("/lessons/{lessonId}/occurrences/{occurrenceDate}/override")
    public EditResponse deleteOverride(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long lessonId,
                                       @PathVariable LocalDate occurrenceDate) {
        return lessonService.deleteOverride(principal.id(), lessonId, occurrenceDate);
    }

    @PostMapping("/lessons/{lessonId}/truncate")
    public EditResponse truncate(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long lessonId,
                                 @Valid @RequestBody TruncateRequest request) {
        return lessonService.truncate(principal.id(), lessonId, request);
    }

    @GetMapping("/schedules/{scheduleId}/occurrences")
    public List<OccurrenceResponse> occurrences(@AuthenticationPrincipal UserPrincipal principal,
                                                @PathVariable Long scheduleId,
                                                @RequestParam(required = false) LocalDate from,
                                                @RequestParam(required = false) LocalDate to) {
        scheduleService.get(principal.id(), scheduleId);
        LocalDate today = LocalDate.now(ZoneId.of(scheduleService.getTimezone(principal.id(), scheduleId)));
        LocalDate effectiveFrom = from != null ? from : today;
        LocalDate effectiveTo = to != null ? to : today.plusMonths(1);
        return occurrenceService.compute(scheduleId, effectiveFrom, effectiveTo);
    }

    @GetMapping("/schedules/{scheduleId}/today")
    public List<OccurrenceResponse> today(@AuthenticationPrincipal UserPrincipal principal,
                                          @PathVariable Long scheduleId) {
        String timezone = scheduleService.getTimezone(principal.id(), scheduleId);
        LocalDate today = LocalDate.now(ZoneId.of(timezone));
        return occurrenceService.compute(scheduleId, today, today);
    }
}
