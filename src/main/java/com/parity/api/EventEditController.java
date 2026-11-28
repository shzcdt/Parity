package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.EventEditService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import static com.parity.api.EventEditDtos.*;

@RestController
public class EventEditController {

    private final EventEditService eventEditService;

    public EventEditController(EventEditService eventEditService) {
        this.eventEditService = eventEditService;
    }

    @PostMapping("/events/{eventId}/occurrences/{date}/edit")
    public OccurrenceEditResponse edit(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long eventId,
                                       @PathVariable String date,
                                       @Valid @RequestBody OccurrenceEditRequest request) {
        return eventEditService.edit(principal.id(), eventId, date, request);
    }

    @PostMapping("/events/{eventId}/occurrences/{date}/cancel")
    public CancelResponse cancel(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long eventId,
                                 @PathVariable String date) {
        return eventEditService.cancel(principal.id(), eventId, date);
    }

    @DeleteMapping("/events/{eventId}/occurrences/{date}/exception")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteException(@AuthenticationPrincipal UserPrincipal principal,
                                @PathVariable Long eventId,
                                @PathVariable String date) {
        eventEditService.deleteException(principal.id(), eventId, date);
    }
}
