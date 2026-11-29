package com.parity.integration;

import com.parity.api.EventDtos.CreateEventRequest;
import com.parity.api.EventDtos.EventResponse;
import com.parity.api.ScheduleDtos.CreateScheduleRequest;
import com.parity.domain.Role;
import com.parity.domain.ScheduleKind;
import com.parity.domain.User;
import com.parity.repository.EventExceptionRepository;
import com.parity.repository.EventRepository;
import com.parity.repository.ScheduleRepository;
import com.parity.repository.UserRepository;
import com.parity.service.EventEditService;
import com.parity.service.EventService;
import com.parity.service.ScheduleService;
import com.parity.service.exception.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.EnumSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * База интеграционных тестов Фазы 1: тот же локальный PG (parity_test, профиль test),
 * что и у тестов Фазы 0; каждый тест откатывается транзакцией — таблицы остаются чистыми.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
public abstract class AbstractIntegrationTest {

    private static final AtomicLong USER_SEQ = new AtomicLong();

    @Autowired
    protected UserRepository userRepository;
    @Autowired
    protected ScheduleRepository scheduleRepository;
    @Autowired
    protected EventRepository eventRepository;
    @Autowired
    protected EventExceptionRepository exceptionRepository;
    @Autowired
    protected ScheduleService scheduleService;
    @Autowired
    protected EventService eventService;
    @Autowired
    protected EventEditService eventEditService;

    protected Long newUser() {
        User user = new User();
        user.setUsername("it-user-" + USER_SEQ.incrementAndGet() + "-" + UUID.randomUUID().toString().substring(0, 8));
        user.setPasswordHash("integration-test");
        return userRepository.save(user).getId();
    }

    protected Long newScheduleWithAdmin(Long adminId) {
        return scheduleService.create(adminId, new CreateScheduleRequest(
                "Расписание " + USER_SEQ.incrementAndGet(), ScheduleKind.GROUP,
                null, "Europe/Moscow", null)).id();
    }

    protected void addStudent(Long scheduleId, Long userId) {
        scheduleService.createMembershipIfAbsent(scheduleRepository.getReferenceById(scheduleId), userId,
                Role.MEMBER);
    }

    // ---------- фабрики событий ----------

    protected CreateEventRequest timedSingle(String title, LocalDate date) {
        return new CreateEventRequest(title, null, null, null, false,
                date, LocalTime.of(10, 0), date, LocalTime.of(11, 30),
                null, com.parity.domain.RecurrenceKind.NONE, null, null, null, null);
    }

    protected CreateEventRequest allDaySingle(String title, LocalDate start, LocalDate end) {
        return new CreateEventRequest(title, null, null, null, true,
                start, null, end, null,
                null, com.parity.domain.RecurrenceKind.NONE, null, null, null, null);
    }

    protected CreateEventRequest biweeklyMonday(String title, LocalDate start, LocalDate seriesEnd) {
        return new CreateEventRequest(title, null, "ауд. 305", null, false,
                start, LocalTime.of(10, 0), start, LocalTime.of(11, 30),
                null, com.parity.domain.RecurrenceKind.DAYS_EVERY_N_WEEKS, null, 2,
                EnumSet.of(java.time.DayOfWeek.MONDAY), seriesEnd);
    }

    protected EventResponse createEvent(Long userId, Long scheduleId, CreateEventRequest request) {
        return eventService.create(userId, scheduleId, request);
    }

    // ---------- assertions ----------

    protected static void assertApiCode(Runnable call, String code) {
        try {
            call.run();
            throw new AssertionError("Ожидалось ApiException " + code + ", вызов прошёл без ошибки");
        } catch (ApiException ex) {
            assertThat(ex.getCode()).isEqualTo(code);
        }
    }
}
