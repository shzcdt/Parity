package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.ICalExportService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;

/** GET /schedules/{scheduleId}/events.ics — экспорт расписания в iCal (подфаза 5a). */
@RestController
public class ICalExportController {

    private final ICalExportService exportService;

    public ICalExportController(ICalExportService exportService) {
        this.exportService = exportService;
    }

    @GetMapping("/schedules/{scheduleId}/events.ics")
    public ResponseEntity<byte[]> export(@AuthenticationPrincipal UserPrincipal principal,
                                         @PathVariable Long scheduleId) {
        String body = exportService.export(principal.id(), scheduleId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, "text/calendar;charset=UTF-8")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"schedule-" + scheduleId + ".ics\"")
                .contentType(new MediaType("text", "calendar", StandardCharsets.UTF_8))
                .body(body.getBytes(StandardCharsets.UTF_8));
    }
}
