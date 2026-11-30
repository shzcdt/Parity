package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.ical.ICalImportService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Импорт iCal (PROJECT.md §13): validate → map → preview → confirm.
 * Preview и confirm принимают один и тот же файл (stateless между шагами).
 */
@RestController
public class ICalImportController {

    private final ICalImportService importService;

    public ICalImportController(ICalImportService importService) {
        this.importService = importService;
    }

    @PostMapping(value = "/schedules/{scheduleId}/ical/preview",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ICalDtos.PreviewResponse preview(@AuthenticationPrincipal UserPrincipal principal,
                                            @PathVariable Long scheduleId,
                                            @RequestParam("file") MultipartFile file) throws IOException {
        return importService.preview(principal.id(), scheduleId, file.getBytes());
    }

    @PostMapping(value = "/schedules/{scheduleId}/ical/confirm",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ICalDtos.ConfirmResponse> confirm(@AuthenticationPrincipal UserPrincipal principal,
                                                            @PathVariable Long scheduleId,
                                                            @RequestParam("file") MultipartFile file) throws IOException {
        ICalDtos.ConfirmResponse response = importService.confirm(principal.id(), scheduleId, file.getBytes());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }
}
