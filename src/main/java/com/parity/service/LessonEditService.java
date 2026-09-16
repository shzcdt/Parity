package com.parity.service;

import com.parity.api.LessonDtos.EditRequest;
import com.parity.api.LessonDtos.EditResponse;
import com.parity.api.LessonDtos.OccurrenceResponse;
import com.parity.domain.Lesson;
import com.parity.domain.LessonOverride;
import com.parity.domain.LessonType;
import com.parity.domain.OverrideAction;
import com.parity.repository.LessonOverrideRepository;
import com.parity.repository.LessonRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.service.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Единая ручка правки вхождения: THIS_OCCURRENCE — через Override,
 * THIS_AND_FUTURE — транзакционное разделение серии.
 *
 * Семантика changes: отсутствующее поле = не менять; явный null = очистить
 * (для building); значение = установить.
 */
@Service
public class LessonEditService {

    private final LessonRepository lessonRepository;
    private final LessonOverrideRepository lessonOverrideRepository;
    private final ScheduleRepository scheduleRepository;
    private final LessonService lessonService;
    private final ScheduleService scheduleService;
    private final OccurrenceService occurrenceService;

    public LessonEditService(LessonRepository lessonRepository,
                             LessonOverrideRepository lessonOverrideRepository,
                             ScheduleRepository scheduleRepository,
                             LessonService lessonService,
                             ScheduleService scheduleService,
                             OccurrenceService occurrenceService) {
        this.lessonRepository = lessonRepository;
        this.lessonOverrideRepository = lessonOverrideRepository;
        this.scheduleRepository = scheduleRepository;
        this.lessonService = lessonService;
        this.scheduleService = scheduleService;
        this.occurrenceService = occurrenceService;
    }

    @Transactional
    public EditResponse edit(Long userId, Long lessonId, LocalDate occurrenceDate, EditRequest request) {
        Lesson lesson = lessonRepository.findById(lessonId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "LESSON_NOT_FOUND", "Событие не найдено"));
        scheduleService.requireAdminMembership(userId, lesson.getSchedule().getId());

        Changes changes = Changes.parse(request.changes());
        if (changes.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "EMPTY_CHANGES", "Пустой объект changes не допускается");
        }
        validateEffectiveTimes(lesson, changes);

        return switch (request.scope()) {
            case THIS_OCCURRENCE -> editThisOccurrence(userId, lesson, occurrenceDate, changes, request.reason());
            case THIS_AND_FUTURE -> editThisAndFuture(userId, lesson, occurrenceDate, changes, request.reason());
        };
    }

    private EditResponse editThisOccurrence(Long userId, Lesson lesson, LocalDate occurrenceDate,
                                            Changes changes, String reason) {
        if (lesson.getRecurrenceIntervalWeeks() == null) {
            // одиночное событие изменяется напрямую, Override не создаётся
            if (!occurrenceDate.equals(lesson.getStartDate())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_OCCURRENCE_DATE",
                        "Дата не соответствует вхождению события");
            }
            applyToLesson(lesson, changes);
            if (changes.has("endDate")) {
                LocalDate newEndDate = changes.localDate("endDate");
                lesson.setEndDate(newEndDate != null ? newEndDate : lesson.getStartDate().plusDays(1));
            } else if (changes.has("date") && changes.localDate("date") != null) {
                lesson.setEndDate(lesson.getStartDate().plusDays(1));
            }
            lessonRepository.save(lesson);
            scheduleRepository.bumpVersion(lesson.getSchedule().getId());
            return new EditResponse("LESSON_UPDATED", lesson.getId(), null,
                    scheduleVersion(lesson), null);
        }

        OccurrenceMath.requireOccurrenceDate(lesson, occurrenceDate);
        LessonOverride existing = lessonOverrideRepository
                .findByLessonAndOccurrenceDate(lesson, occurrenceDate).orElse(null);
        if (existing != null && existing.getAction() == OverrideAction.CANCEL) {
            throw new ApiException(HttpStatus.CONFLICT, "OCCURRENCE_CANCELLED",
                    "Вхождение отменено; сначала удалите CANCEL Override");
        }

        // исходные значения вхождения: если есть Override — берём его значения (наследование от него)
        Effective base = Effective.of(lesson, existing, occurrenceDate);
        Effective updated = base.apply(changes);

        if (!updated.endTime().isAfter(updated.startTime())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE",
                    "Время окончания должно быть позже времени начала");
        }

        if (updated.matches(lesson, occurrenceDate)) {
            // фактические значения совпали с исходным Lesson — Override не нужен
            if (existing != null) {
                lessonOverrideRepository.delete(existing);
                scheduleRepository.bumpVersion(lesson.getSchedule().getId());
                return new EditResponse("OVERRIDE_REMOVED", lesson.getId(), null,
                        scheduleVersion(lesson), occurrence(lesson, occurrenceDate));
            }
            return new EditResponse("NO_CHANGES", lesson.getId(), null,
                    scheduleVersion(lesson), occurrence(lesson, occurrenceDate));
        }

        LessonOverride override = existing != null ? existing : new LessonOverride();
        override.setSchedule(lesson.getSchedule());
        override.setLesson(lesson);
        override.setOccurrenceDate(occurrenceDate);
        override.setAction(OverrideAction.MODIFY);
        override.setReason(reason);
        override.setCreatedBy(scheduleService.getUser(userId));
        override.setNewDate(!updated.date().equals(occurrenceDate) ? updated.date() : null);
        override.setNewSubject(!updated.subject().equals(lesson.getSubject()) ? updated.subject() : null);
        override.setNewType(updated.type() != lesson.getType() ? updated.type() : null);
        override.setNewStartTime(!updated.startTime().equals(lesson.getStartTime()) ? updated.startTime() : null);
        override.setNewEndTime(!updated.endTime().equals(lesson.getEndTime()) ? updated.endTime() : null);
        override.setNewRoom(!updated.room().equals(lesson.getRoom()) ? updated.room() : null);
        override.setClearBuilding(updated.building() == null && lesson.getBuilding() != null);
        override.setNewBuilding(updated.building() != null && !updated.building().equals(lesson.getBuilding())
                ? updated.building() : null);
        lessonOverrideRepository.save(override);

        scheduleRepository.bumpVersion(lesson.getSchedule().getId());
        return new EditResponse("OVERRIDE_CREATED", lesson.getId(), null,
                scheduleVersion(lesson), occurrence(lesson, occurrenceDate));
    }

    private EditResponse editThisAndFuture(Long userId, Lesson lesson, LocalDate occurrenceDate,
                                           Changes changes, String reason) {
        if (lesson.getRecurrenceIntervalWeeks() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_EDIT_SCOPE",
                    "Область THIS_AND_FUTURE недоступна для одиночного события");
        }
        OccurrenceMath.requireOccurrenceDate(lesson, occurrenceDate);

        LessonOverride existing = lessonOverrideRepository
                .findByLessonAndOccurrenceDate(lesson, occurrenceDate).orElse(null);
        if (existing != null && existing.getAction() == OverrideAction.CANCEL) {
            throw new ApiException(HttpStatus.CONFLICT, "CANCELLED_OCCURRENCE_CANNOT_START_SERIES",
                    "Отменённое вхождение не может быть началом новой серии");
        }

        boolean isFirstOccurrence = occurrenceDate.equals(lesson.getStartDate());
        if (isFirstOccurrence) {
            // старая серия «архивируется» новой версией: обновляем серию на месте
            Effective base = Effective.of(lesson, existing, occurrenceDate);
            Effective updated = base.apply(changes);
            if (!updated.endTime().isAfter(updated.startTime())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE",
                        "Время окончания должно быть позже времени начала");
            }
            lesson.setSubject(updated.subject());
            lesson.setType(updated.type());
            lesson.setStartDate(updated.date());
            lesson.setStartTime(updated.startTime());
            lesson.setEndTime(updated.endTime());
            lesson.setRoom(updated.room());
            lesson.setBuilding(updated.building());
            if (changes.has("endDate")) {
                lesson.setEndDate(changes.localDate("endDate"));
            }
            if (changes.has("recurrenceIntervalWeeks")) {
                Integer interval = changes.integer("recurrenceIntervalWeeks");
                if (interval != null) {
                    lesson.setRecurrenceIntervalWeeks(interval);
                }
            }
            if (lesson.getEndDate() != null && lesson.getEndDate().isBefore(lesson.getStartDate())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_END_DATE",
                        "Дата окончания серии не может быть раньше даты её начала");
            }
            lessonRepository.save(lesson);
            if (existing != null) {
                lessonOverrideRepository.delete(existing);
            }
            scheduleRepository.bumpVersion(lesson.getSchedule().getId());
            return new EditResponse("SERIES_UPDATED", lesson.getId(), lesson.getId(),
                    scheduleVersion(lesson), null);
        }

        // разделение серии: старая завершается на предыдущем вхождении
        LocalDate previousDate = OccurrenceMath.previousOccurrenceDate(lesson, occurrenceDate);

        // значения нового Lesson: исходные + MODIFY Override выбранной даты + changes
        Effective base = Effective.of(lesson, existing, occurrenceDate);
        Effective updated = base.apply(changes);
        if (!updated.endTime().isAfter(updated.startTime())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE",
                    "Время окончания должно быть позже времени начала");
        }

        Lesson old = lesson;
        LocalDate originalEndDate = old.getEndDate();
        old.setEndDate(previousDate);
        lessonRepository.save(old);

        Lesson replacement = new Lesson();
        replacement.setSchedule(old.getSchedule());
        replacement.setSubject(updated.subject());
        replacement.setType(updated.type());
        replacement.setStartDate(updated.date());
        replacement.setStartTime(updated.startTime());
        replacement.setEndTime(updated.endTime());
        replacement.setRoom(updated.room());
        replacement.setBuilding(updated.building());
        replacement.setRecurrenceIntervalWeeks(changes.has("recurrenceIntervalWeeks")
                && changes.integer("recurrenceIntervalWeeks") != null
                ? changes.integer("recurrenceIntervalWeeks") : old.getRecurrenceIntervalWeeks());
        replacement.setEndDate(changes.has("endDate") ? changes.localDate("endDate") : originalEndDate);
        replacement.setCreatedBy(scheduleService.getUser(userId));
        if (replacement.getEndDate() != null && replacement.getEndDate().isBefore(replacement.getStartDate())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_END_DATE",
                    "Дата окончания серии не может быть раньше даты её начала");
        }
        replacement = lessonRepository.save(replacement);

        // миграция Override: после выбранного вхождения — на новую серию; выбранная — удалена (уже слита)
        List<LessonOverride> tailOverrides = lessonOverrideRepository
                .findByLessonIdAndOccurrenceDateGreaterThanEqual(old.getId(), occurrenceDate);
        for (LessonOverride override : tailOverrides) {
            if (override.getOccurrenceDate().equals(occurrenceDate)) {
                lessonOverrideRepository.delete(override);
            } else {
                override.setLesson(replacement);
                lessonOverrideRepository.save(override);
            }
        }

        scheduleRepository.bumpVersion(old.getSchedule().getId());
        return new EditResponse("SERIES_SPLIT", old.getId(), replacement.getId(),
                scheduleVersion(replacement), null);
    }

    private void applyToLesson(Lesson lesson, Changes changes) {
        Effective updated = Effective.of(lesson, null, lesson.getStartDate()).apply(changes);
        lesson.setSubject(updated.subject());
        lesson.setType(updated.type());
        if (changes.has("date")) {
            LocalDate newDate = changes.localDate("date");
            if (newDate != null) {
                lesson.setStartDate(newDate);
            }
        }
        lesson.setStartTime(updated.startTime());
        lesson.setEndTime(updated.endTime());
        lesson.setRoom(updated.room());
        lesson.setBuilding(updated.building());
    }

    private void validateEffectiveTimes(Lesson lesson, Changes changes) {
        LocalTime start = changes.has("startTime") && changes.localTime("startTime") != null
                ? changes.localTime("startTime") : lesson.getStartTime();
        LocalTime end = changes.has("endTime") && changes.localTime("endTime") != null
                ? changes.localTime("endTime") : lesson.getEndTime();
        if (!end.isAfter(start)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_TIME_RANGE",
                    "Время окончания должно быть позже времени начала");
        }
    }

    private OccurrenceResponse occurrence(Lesson lesson, LocalDate occurrenceDate) {
        // окно с запасом: вхождение могло быть перенесено на другую дату
        return occurrenceService.compute(lesson.getSchedule().getId(),
                        occurrenceDate.minusWeeks(4), occurrenceDate.plusWeeks(4)).stream()
                .filter(o -> o.lessonId().equals(lesson.getId()) && o.occurrenceDate().equals(occurrenceDate))
                .findFirst().orElse(null);
    }

    private long scheduleVersion(Lesson lesson) {
        return scheduleRepository.findById(lesson.getSchedule().getId())
                .map(s -> s.getVersion()).orElse(0L);
    }

    /** Значения вхождения с учётом Override. */
    private record Effective(LocalDate date, String subject, LessonType type,
                             LocalTime startTime, LocalTime endTime,
                             String room, String building) {

        static Effective of(Lesson lesson, LessonOverride override, LocalDate occurrenceDate) {
            if (override == null || override.getAction() == OverrideAction.CANCEL) {
                return new Effective(occurrenceDate, lesson.getSubject(), lesson.getType(),
                        lesson.getStartTime(), lesson.getEndTime(), lesson.getRoom(), lesson.getBuilding());
            }
            return new Effective(
                    override.getNewDate() != null ? override.getNewDate() : occurrenceDate,
                    override.getNewSubject() != null ? override.getNewSubject() : lesson.getSubject(),
                    override.getNewType() != null ? override.getNewType() : lesson.getType(),
                    override.getNewStartTime() != null ? override.getNewStartTime() : lesson.getStartTime(),
                    override.getNewEndTime() != null ? override.getNewEndTime() : lesson.getEndTime(),
                    override.getNewRoom() != null ? override.getNewRoom() : lesson.getRoom(),
                    override.isClearBuilding() ? null
                            : (override.getNewBuilding() != null ? override.getNewBuilding() : lesson.getBuilding()));
        }

        Effective apply(Changes changes) {
            return new Effective(
                    changes.has("date") && changes.localDate("date") != null
                            ? changes.localDate("date") : date,
                    changes.has("subject") && changes.string("subject") != null
                            ? changes.string("subject") : subject,
                    changes.has("type") && changes.lessonType("type") != null
                            ? changes.lessonType("type") : type,
                    changes.has("startTime") && changes.localTime("startTime") != null
                            ? changes.localTime("startTime") : startTime,
                    changes.has("endTime") && changes.localTime("endTime") != null
                            ? changes.localTime("endTime") : endTime,
                    changes.has("room") && changes.string("room") != null
                            ? changes.string("room") : room,
                    changes.has("building") ? changes.string("building") : building);
        }

        boolean matches(Lesson lesson, LocalDate occurrenceDate) {
            // дата вхождения сверяется с occurrenceDate (якорем), а не с startDate серии
            return date.equals(occurrenceDate)
                    && subject.equals(lesson.getSubject())
                    && type == lesson.getType()
                    && startTime.equals(lesson.getStartTime())
                    && endTime.equals(lesson.getEndTime())
                    && room.equals(lesson.getRoom())
                    && Objects.equals(building, lesson.getBuilding());
        }
    }

    /** Парсер семантики changes: отсутствие / null / значение. */
    record Changes(Map<String, Object> raw) {

        static Changes parse(Map<String, Object> raw) {
            return new Changes(raw != null ? raw : Map.of());
        }

        boolean has(String key) {
            return raw.containsKey(key);
        }

        boolean isEmpty() {
            return raw.isEmpty();
        }

        String string(String key) {
            Object value = raw.get(key);
            return value == null ? null : value.toString();
        }

        Integer integer(String key) {
            Object value = raw.get(key);
            if (value == null) {
                return null;
            }
            if (value instanceof Number number) {
                return number.intValue();
            }
            return Integer.valueOf(value.toString());
        }

        LocalDate localDate(String key) {
            Object value = raw.get(key);
            return value == null ? null : LocalDate.parse(value.toString());
        }

        LocalTime localTime(String key) {
            Object value = raw.get(key);
            return value == null ? null : LocalTime.parse(value.toString());
        }

        LessonType lessonType(String key) {
            Object value = raw.get(key);
            return value == null ? null : LessonType.valueOf(value.toString());
        }
    }
}
