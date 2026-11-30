package com.parity.service.ical;

import com.parity.support.IntegrationTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Фаза 5: экспорт → импорт round-trip; CUSTOM-правила; preview/confirm контракты. */
class ICalRoundTripIT extends IntegrationTestBase {

    @Autowired
    private ICalImportService importService;

    private Resp preview(String bearer, long scheduleId, String ics) {
        return postMultipart("/schedules/" + scheduleId + "/ical/preview", bearer, ics);
    }

    private Resp confirm(String bearer, long scheduleId, String ics) {
        return postMultipart("/schedules/" + scheduleId + "/ical/confirm", bearer, ics);
    }



    @Test
    @DisplayName("I1: preview классифицирует OK/CUSTOM/SKIPPED с per-event причинами")
    void previewClassifies() {
        String owner = register("ix1");
        long scheduleId = createGroup(owner, false);

        String ics = String.join("\r\n",
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "PRODID:-//Test//RU",
                "BEGIN:VEVENT",
                "UID:plain-1@x",
                "DTSTAMP:20261201T000000Z",
                "DTSTART;TZID=Europe/Moscow:20261201T100000",
                "DTEND;TZID=Europe/Moscow:20261201T113000",
                "SUMMARY:Обычное событие",
                "END:VEVENT",
                "BEGIN:VEVENT",
                "UID:cust-1@x",
                "DTSTAMP:20261201T000000Z",
                "DTSTART;TZID=Europe/Moscow:20261204T180000",
                "DTEND;TZID=Europe/Moscow:20261204T190000",
                "RRULE:FREQ=MONTHLY;BYMONTHDAY=15",
                "SUMMARY:Последняя пятница",
                "END:VEVENT",
                "BEGIN:VEVENT",
                "UID:bad-1@x",
                "DTSTAMP:20261201T000000Z",
                "SUMMARY:Без дат",
                "END:VEVENT",
                "END:VCALENDAR", "");

        Resp r = preview(owner, scheduleId, ics);
        assertThat(r.status()).as("preview: %s", r.raw()).isEqualTo(200);
        assertThat(r.body().path("okCount").asInt()).isEqualTo(1);
        assertThat(r.body().path("customCount").asInt()).isEqualTo(1);
        assertThat(r.body().path("skippedCount").asInt()).isEqualTo(1);
        Integer eventsBefore = jdbc.queryForObject(
                "SELECT count(*) FROM events WHERE schedule_id = ?", Integer.class, scheduleId);
        assertThat(eventsBefore).isZero(); // preview ничего не пишет
    }

    @Test
    @DisplayName("I2: confirm создаёт события (в т.ч. CUSTOM) и исключения; повторный импорт — skip")
    void confirmAppliesAndIsIdempotent() {
        String owner = register("ix2");
        long scheduleId = createGroup(owner, false);

        String ics = String.join("\r\n",
                "BEGIN:VCALENDAR",
                "VERSION:2.0",
                "BEGIN:VEVENT",
                "UID:evt-11111111-2222-3333-4444-555555555555@parity",
                "DTSTAMP:20261201T000000Z",
                "DTSTART;TZID=Europe/Moscow:20261207T100000",
                "DTEND;TZID=Europe/Moscow:20261207T110000",
                "RRULE:FREQ=WEEKLY;INTERVAL=2;BYDAY=MO",
                "SUMMARY:Би-викли",
                "END:VEVENT",
                "BEGIN:VEVENT",
                "UID:evt-11111111-2222-3333-4444-555555555555@parity",
                "DTSTAMP:20261201T000000Z",
                "RECURRENCE-ID;TZID=Europe/Moscow:20261221T100000",
                "DTSTART;TZID=Europe/Moscow:20261221T120000",
                "DTEND;TZID=Europe/Moscow:20261221T130000",
                "SUMMARY:Би-викли (перенос)",
                "END:VEVENT",
                "BEGIN:VEVENT",
                "UID:evt-aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@parity",
                "DTSTAMP:20261201T000000Z",
                "DTSTART;TZID=Europe/Moscow:20261210T090000",
                "DTEND;TZID=Europe/Moscow:20261210T093000",
                "RRULE:FREQ=MONTHLY;BYSETPOS=-1;BYDAY=FR",
                "SUMMARY:Кастомная серия",
                "END:VEVENT",
                "END:VCALENDAR", "");

        Resp r = confirm(owner, scheduleId, ics);
        assertThat(r.status()).as("confirm: %s", r.raw()).isEqualTo(201);
        assertThat(r.body().path("createdCount").asInt()).isEqualTo(2);
        assertThat(r.body().path("exceptionCount").asInt()).isEqualTo(1);

        // мастер: би-викли → DAYS_EVERY_N_WEEKS, raw rrule сохранён
        Map<String, Object> master = jdbc.queryForMap(
                "SELECT recurrence_kind, rrule FROM events WHERE uid = ?",
                UUID.fromString("11111111-2222-3333-4444-555555555555"));
        assertThat(master.get("recurrence_kind")).isEqualTo("DAYS_EVERY_N_WEEKS");
        assertThat((String) master.get("rrule")).contains("FREQ=WEEKLY;INTERVAL=2");

        // CUSTOM: raw сохранён, kind=CUSTOM
        String customKind = jdbc.queryForObject(
                "SELECT recurrence_kind::text FROM events WHERE uid = ?",
                String.class, UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"));
        assertThat(customKind).isEqualTo("CUSTOM");

        // исключение: occurrence_id = оригинальное начало, перекрыто время
        Integer exceptions = jdbc.queryForObject(
                "SELECT count(*) FROM event_exceptions WHERE occurrence_date = '2026-12-21'",
                Integer.class);
        assertThat(exceptions).isEqualTo(1);

        // повторный импорт того же файла → оба SKIPPED
        Resp again = confirm(owner, scheduleId, ics);
        assertThat(again.body().path("skippedCount").asInt()).isEqualTo(2);
        assertThat(again.body().path("createdCount").asInt()).isZero();
    }

    @Test
    @DisplayName("I3: доступ — MEMBER не может импортировать (403), чужое расписание — 404")
    void importAccess() {
        String owner = register("ix3owner");
        long groupId = createGroup(owner, false);
        String ics = "BEGIN:VCALENDAR\r\nEND:VCALENDAR\r\n";

        String member = register("ix3member");
        String token = linkInvite(owner, groupId);
        post("/invites/" + token + "/accept", member, Map.of());

        Resp memberPreview = preview(member, groupId, ics);
        assertThat(memberPreview.status()).isEqualTo(403);

        String outsider = register("ix3out");
        Resp outsiderPreview = preview(outsider, groupId, ics);
        assertThat(outsiderPreview.status()).isEqualTo(404);

        // OWNER может
        assertThat(preview(owner, groupId, ics).status()).isEqualTo(200);
    }

    @Test
    @DisplayName("I4: битый файл → 400, ничего не создано")
    void brokenFileRejected() {
        String owner = register("ix4");
        long scheduleId = createGroup(owner, false);
        Resp r = confirm(owner, scheduleId, "это не iCal");
        assertThat(r.status()).isEqualTo(400);
        Integer events = jdbc.queryForObject(
                "SELECT count(*) FROM events WHERE schedule_id = ?", Integer.class, scheduleId);
        assertThat(events).isZero();
    }
}
