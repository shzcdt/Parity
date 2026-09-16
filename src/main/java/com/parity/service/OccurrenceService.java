package com.parity.service;

import com.parity.api.LessonDtos.OccurrenceResponse;
import com.parity.domain.Lesson;
import com.parity.domain.LessonOverride;
import com.parity.domain.OccurrenceStatus;
import com.parity.domain.OverrideAction;
import com.parity.repository.LessonOverrideRepository;
import com.parity.repository.LessonRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.*;

@Service
public class OccurrenceService {

    private final LessonRepository lessonRepository;
    private final LessonOverrideRepository lessonOverrideRepository;

    public OccurrenceService(LessonRepository lessonRepository,
                             LessonOverrideRepository lessonOverrideRepository) {
        this.lessonRepository = lessonRepository;
        this.lessonOverrideRepository = lessonOverrideRepository;
    }

    @Transactional(readOnly = true)
    public List<OccurrenceResponse> compute(Long scheduleId, LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_RANGE", "Дата окончания раньше даты начала");
        }

        List<Lesson> lessons = lessonRepository.findByScheduleId(scheduleId).stream()
                .filter(lesson -> overlapsRange(lesson, from, to) || hasOverrideMovedInRange(lesson, from, to))
                .toList();
        if (lessons.isEmpty()) {
            return List.of();
        }

        Map<Long, Map<LocalDate, LessonOverride>> overridesByLesson = new HashMap<>();
        for (LessonOverride override : lessonOverrideRepository.findByLessonIdIn(
                lessons.stream().map(Lesson::getId).toList())) {
            overridesByLesson.computeIfAbsent(override.getLesson().getId(), k -> new HashMap<>())
                    .put(override.getOccurrenceDate(), override);
        }

        List<OccurrenceResponse> result = new ArrayList<>();
        for (Lesson lesson : lessons) {
            collectOccurrences(lesson, from, to, overridesByLesson.getOrDefault(lesson.getId(), Map.of()), result);
        }
        result.sort(Comparator.comparing(OccurrenceResponse::actualDate)
                .thenComparing(OccurrenceResponse::startTime));
        return result;
    }

    @Transactional(readOnly = true)
    public List<OccurrenceResponse> today(Long scheduleId, String timezone) {
        LocalDate today = LocalDate.now(java.time.ZoneId.of(timezone));
        return compute(scheduleId, today, today);
    }

    private void collectOccurrences(Lesson lesson, LocalDate from, LocalDate to,
                                    Map<LocalDate, LessonOverride> overrides,
                                    List<OccurrenceResponse> result) {
        LocalDate maxAnchor = to;
        for (LocalDate overrideDate : overrides.keySet()) {
            LessonOverride override = overrides.get(overrideDate);
            if (override.getNewDate() != null && !override.getNewDate().isBefore(from)
                    && !override.getNewDate().isAfter(to)) {
                maxAnchor = maxAnchor.isAfter(overrideDate) ? maxAnchor : overrideDate;
            }
        }

        LocalDate anchor = lesson.getStartDate();
        int intervalWeeks = lesson.getRecurrenceIntervalWeeks() != null && lesson.getRecurrenceIntervalWeeks() >= 1
                ? lesson.getRecurrenceIntervalWeeks() : 1;
        while (!anchor.isAfter(maxAnchor)) {
            LessonOverride override = overrides.get(anchor);
            if (override != null) {
                OccurrenceResponse occurrence = applyOverride(lesson, anchor, override);
                if (!occurrence.actualDate().isBefore(from) && !occurrence.actualDate().isAfter(to)) {
                    result.add(occurrence);
                }
            } else if (!anchor.isBefore(from) && !anchor.isAfter(to)
                    && (lesson.getEndDate() == null || !anchor.isAfter(lesson.getEndDate()))) {
                result.add(new OccurrenceResponse(
                        lesson.getId(), anchor, anchor,
                        lesson.getSubject(), lesson.getType(),
                        lesson.getStartTime(), lesson.getEndTime(),
                        lesson.getRoom(), lesson.getBuilding(),
                        OccurrenceStatus.NORMAL, List.of()));
            }
            if (lesson.getRecurrenceIntervalWeeks() == null) {
                break;
            }
            anchor = anchor.plusWeeks(intervalWeeks);
        }
    }

    private OccurrenceResponse applyOverride(Lesson lesson, LocalDate occurrenceDate, LessonOverride override) {
        LocalDate actualDate = override.getNewDate() != null ? override.getNewDate() : occurrenceDate;
        String subject = override.getNewSubject() != null ? override.getNewSubject() : lesson.getSubject();
        var type = override.getNewType() != null ? override.getNewType() : lesson.getType();
        var startTime = override.getNewStartTime() != null ? override.getNewStartTime() : lesson.getStartTime();
        var endTime = override.getNewEndTime() != null ? override.getNewEndTime() : lesson.getEndTime();
        String room = override.getNewRoom() != null ? override.getNewRoom() : lesson.getRoom();
        String building = override.isClearBuilding() ? null
                : (override.getNewBuilding() != null ? override.getNewBuilding() : lesson.getBuilding());

        List<String> changedFields = new ArrayList<>();
        if (!actualDate.equals(occurrenceDate)) {
            changedFields.add("date");
        }
        if (!subject.equals(lesson.getSubject())) {
            changedFields.add("subject");
        }
        if (type != lesson.getType()) {
            changedFields.add("type");
        }
        if (!startTime.equals(lesson.getStartTime())) {
            changedFields.add("startTime");
        }
        if (!endTime.equals(lesson.getEndTime())) {
            changedFields.add("endTime");
        }
        if (!room.equals(lesson.getRoom())) {
            changedFields.add("room");
        }
        if (!Objects.equals(building, lesson.getBuilding())) {
            changedFields.add("building");
        }

        OccurrenceStatus status;
        if (override.getAction() == OverrideAction.CANCEL) {
            status = OccurrenceStatus.CANCELLED;
        } else if (changedFields.contains("date") || changedFields.contains("startTime")
                || changedFields.contains("endTime")) {
            status = OccurrenceStatus.MOVED;
        } else {
            status = OccurrenceStatus.MODIFIED;
        }
        return new OccurrenceResponse(lesson.getId(), occurrenceDate, actualDate,
                subject, type, startTime, endTime, room, building, status, changedFields);
    }

    private boolean overlapsRange(Lesson lesson, LocalDate from, LocalDate to) {
        if (lesson.getStartDate().isAfter(to)) {
            return false;
        }
        return lesson.getEndDate() == null || !lesson.getEndDate().isBefore(from);
    }

    private boolean hasOverrideMovedInRange(Lesson lesson, LocalDate from, LocalDate to) {
        // консервативно: если у серии endDate до range, но есть перенос внутрь range — серия всё равно нужна
        return lesson.getEndDate() != null && lesson.getEndDate().isBefore(from)
                && lesson.getStartDate().isBefore(from);
    }
}
