package com.parity.service;

import com.parity.api.LessonDtos.*;
import com.parity.domain.Lesson;
import com.parity.domain.LessonOverride;
import com.parity.domain.LessonType;
import com.parity.domain.OverrideAction;
import com.parity.domain.Role;
import com.parity.domain.Schedule;
import com.parity.domain.User;
import com.parity.repository.LessonOverrideRepository;
import com.parity.repository.LessonRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

@Service
public class LessonService {

    private final LessonRepository lessonRepository;
    private final LessonOverrideRepository lessonOverrideRepository;
    private final ScheduleRepository scheduleRepository;
    private final ScheduleService scheduleService;
    private final OccurrenceService occurrenceService;

    public LessonService(LessonRepository lessonRepository,
                         LessonOverrideRepository lessonOverrideRepository,
                         ScheduleRepository scheduleRepository,
                         ScheduleService scheduleService,
                         OccurrenceService occurrenceService) {
        this.lessonRepository = lessonRepository;
        this.lessonOverrideRepository = lessonOverrideRepository;
        this.scheduleRepository = scheduleRepository;
        this.scheduleService = scheduleService;
        this.occurrenceService = occurrenceService;
    }

    @Transactional
    public LessonResponse create(Long userId, Long scheduleId, CreateLessonRequest request) {
        Schedule schedule = scheduleService.requireAdminMembership(userId, scheduleId).getSchedule();
        User creator = scheduleService.getUser(userId);

        validateTimes(request.startTime(), request.endTime());

        Lesson lesson = new Lesson();
        lesson.setSchedule(schedule);
        lesson.setSubject(request.subject());
        lesson.setType(request.type());
        lesson.setStartDate(request.startDate());
        lesson.setStartTime(request.startTime());
        lesson.setEndTime(request.endTime());
        lesson.setRoom(request.room());
        lesson.setBuilding(request.building());
        lesson.setCreatedBy(creator);

        Duration duration = request.duration() != null ? request.duration() : Duration.SIXTEEN_WEEKS;
        applyDuration(lesson, request.recurrenceIntervalWeeks(), duration, request.endDate());

        Lesson saved = lessonRepository.save(lesson);
        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public LessonResponse get(Long userId, Long lessonId) {
        Lesson lesson = getLessonForUser(userId, lessonId);
        return toResponse(lesson);
    }

    @Transactional
    public LessonResponse update(Long userId, Long lessonId, UpdateLessonRequest request) {
        Lesson lesson = getLessonForAdmin(userId, lessonId);
        if (request.startTime() != null || request.endTime() != null) {
            validateTimes(
                    request.startTime() != null ? request.startTime() : lesson.getStartTime(),
                    request.endTime() != null ? request.endTime() : lesson.getEndTime());
        }
        if (request.endDate() != null && request.endDate().isBefore(lesson.getStartDate())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_END_DATE",
                    "Дата окончания не может быть раньше даты начала");
        }
        if (request.subject() != null) {
            lesson.setSubject(request.subject());
        }
        if (request.type() != null) {
            lesson.setType(request.type());
        }
        if (request.startTime() != null) {
            lesson.setStartTime(request.startTime());
        }
        if (request.endTime() != null) {
            lesson.setEndTime(request.endTime());
        }
        if (request.room() != null) {
            lesson.setRoom(request.room());
        }
        if (request.building() != null) {
            lesson.setBuilding(request.building().isBlank() ? null : request.building());
        }
        if (request.recurrenceIntervalWeeks() != null) {
            requireRecurring(lesson, "recurrenceIntervalWeeks");
            lesson.setRecurrenceIntervalWeeks(request.recurrenceIntervalWeeks());
        }
        if (request.endDate() != null) {
            lesson.setEndDate(request.endDate());
        }
        Lesson saved = lessonRepository.save(lesson);
        scheduleRepository.bumpVersion(lesson.getSchedule().getId());
        return toResponse(saved);
    }

    @Transactional
    public void delete(Long userId, Long lessonId) {
        Lesson lesson = getLessonForAdmin(userId, lessonId);
        lessonRepository.delete(lesson);
        scheduleRepository.bumpVersion(lesson.getSchedule().getId());
    }

    @Transactional
    public EditResponse truncate(Long userId, Long lessonId, TruncateRequest request) {
        Lesson lesson = getLessonForAdmin(userId, lessonId);
        requireRecurring(lesson, "truncate");

        LocalDate from = request.fromOccurrenceDate();
        requireOccurrenceDate(lesson, from);

        LocalDate previous = previousOccurrenceDate(lesson, from);
        if (previous == null) {
            lessonRepository.delete(lesson);
        } else {
            lesson.setEndDate(previous);
            lessonRepository.save(lesson);
            for (LessonOverride override : lessonOverrideRepository
                    .findByLessonIdAndOccurrenceDateGreaterThanEqual(lessonId, from)) {
                lessonOverrideRepository.delete(override);
            }
        }
        scheduleRepository.bumpVersion(lesson.getSchedule().getId());
        return new EditResponse("TRUNCATED", lessonId, null,
                currentScheduleVersion(lesson), null);
    }

    @Transactional
    public EditResponse cancelOccurrence(Long userId, Long lessonId, LocalDate occurrenceDate,
                                         String reason, boolean notify) {
        Lesson lesson = getLessonForAdmin(userId, lessonId);
        requireRecurring(lesson, "cancel");
        requireOccurrenceDate(lesson, occurrenceDate);

        LessonOverride override = lessonOverrideRepository
                .findByLessonAndOccurrenceDate(lesson, occurrenceDate)
                .orElseGet(LessonOverride::new);
        override.setSchedule(lesson.getSchedule());
        override.setLesson(lesson);
        override.setOccurrenceDate(occurrenceDate);
        override.setAction(OverrideAction.CANCEL);
        override.setReason(reason);
        override.setCreatedBy(scheduleService.getUser(userId));
        clearNewFields(override);
        lessonOverrideRepository.save(override);

        scheduleRepository.bumpVersion(lesson.getSchedule().getId());
        OccurrenceResponse occurrence = occurrenceService.compute(
                lesson.getSchedule().getId(), occurrenceDate, occurrenceDate).stream()
                .filter(o -> o.lessonId().equals(lessonId) && o.occurrenceDate().equals(occurrenceDate))
                .findFirst().orElse(null);
        return new EditResponse("OVERRIDE_CREATED", lessonId, null,
                currentScheduleVersion(lesson), occurrence);
    }

    @Transactional
    public EditResponse deleteOverride(Long userId, Long lessonId, LocalDate occurrenceDate) {
        Lesson lesson = getLessonForAdmin(userId, lessonId);
        requireRecurring(lesson, "override deletion");
        LessonOverride override = lessonOverrideRepository
                .findByLessonAndOccurrenceDate(lesson, occurrenceDate)
                .orElse(null);
        if (override != null) {
            lessonOverrideRepository.delete(override);
            scheduleRepository.bumpVersion(lesson.getSchedule().getId());
        }
        return new EditResponse("OVERRIDE_REMOVED", lessonId, null,
                currentScheduleVersion(lesson), null);
    }

    private Lesson getLessonForUser(Long userId, Long lessonId) {
        Lesson lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "LESSON_NOT_FOUND", "Событие не найдено"));
        scheduleService.requireAdminMembership(userId, lesson.getSchedule().getId());
        return lesson;
    }

    private Lesson getLessonForAdmin(Long userId, Long lessonId) {
        Lesson lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "LESSON_NOT_FOUND", "Событие не найдено"));
        scheduleService.requireAdminMembership(userId, lesson.getSchedule().getId());
        return lesson;
    }

    private void applyDuration(Lesson lesson, Integer intervalWeeks, Duration duration, LocalDate explicitEndDate) {
        switch (duration) {
            case SINGLE -> {
                lesson.setRecurrenceIntervalWeeks(null);
                lesson.setEndDate(lesson.getStartDate().plusDays(1));
            }
            case INFINITE -> {
                requireInterval(intervalWeeks);
                lesson.setRecurrenceIntervalWeeks(intervalWeeks);
                lesson.setEndDate(null);
            }
            case EIGHT_WEEKS -> {
                requireInterval(intervalWeeks);
                lesson.setRecurrenceIntervalWeeks(intervalWeeks);
                lesson.setEndDate(lesson.getStartDate().plusWeeks(8).minusDays(1));
            }
            case SIXTEEN_WEEKS -> {
                requireInterval(intervalWeeks);
                lesson.setRecurrenceIntervalWeeks(intervalWeeks);
                lesson.setEndDate(lesson.getStartDate().plusWeeks(16).minusDays(1));
            }
        }
        if (explicitEndDate != null && duration != Duration.INFINITE) {
            if (explicitEndDate.isBefore(lesson.getStartDate())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_END_DATE",
                        "Дата окончания не может быть раньше даты начала");
            }
            lesson.setEndDate(explicitEndDate);
        }
    }

    private void requireInterval(Integer intervalWeeks) {
        if (intervalWeeks == null || intervalWeeks < 1) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "RECURRENCE_REQUIRED",
                    "Для повторяющегося события укажите recurrenceIntervalWeeks (1 или 2)");
        }
    }

    private void requireRecurring(Lesson lesson, String operation) {
        if (lesson.getRecurrenceIntervalWeeks() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "NOT_A_SERIES",
                    "Операция " + operation + " недоступна для одиночного события");
        }
    }

    private void requireOccurrenceDate(Lesson lesson, LocalDate date) {
        OccurrenceMath.requireOccurrenceDate(lesson, date);
    }

    private LocalDate previousOccurrenceDate(Lesson lesson, LocalDate date) {
        return OccurrenceMath.previousOccurrenceDate(lesson, date);
    }

    private void validateTimes(java.time.LocalTime startTime, java.time.LocalTime endTime) {
        if (!endTime.isAfter(startTime)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE",
                    "Время окончания должно быть позже времени начала");
        }
    }

    private void clearNewFields(LessonOverride override) {
        override.setNewDate(null);
        override.setNewSubject(null);
        override.setNewType(null);
        override.setNewStartTime(null);
        override.setNewEndTime(null);
        override.setNewRoom(null);
        override.setNewBuilding(null);
        override.setClearBuilding(false);
    }

    private long currentScheduleVersion(Lesson lesson) {
        return scheduleRepository.findById(lesson.getSchedule().getId())
                .map(Schedule::getVersion).orElse(0L);
    }

    private LessonResponse toResponse(Lesson lesson) {
        return new LessonResponse(lesson.getId(), lesson.getSchedule().getId(),
                lesson.getSubject(), lesson.getType(), lesson.getStartDate(), lesson.getEndDate(),
                lesson.getStartTime(), lesson.getEndTime(), lesson.getRoom(), lesson.getBuilding(),
                lesson.getRecurrenceIntervalWeeks(), lesson.getVersion());
    }
}
