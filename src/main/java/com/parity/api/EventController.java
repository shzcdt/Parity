package com.parity.api;

import com.parity.security.UserPrincipal;
import com.parity.service.EventService;
import com.parity.service.OccurrenceService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static com.parity.api.EventDtos.*;

@RestController
public class EventController {

    private final EventService eventService;

    public EventController(EventService eventService) {
        this.eventService = eventService;
    }

    @PostMapping("/schedules/{scheduleId}/events")
    @ResponseStatus(HttpStatus.CREATED)
    public EventResponse create(@AuthenticationPrincipal UserPrincipal principal,
                                @PathVariable Long scheduleId,
                                @Valid @RequestBody CreateEventRequest request) {
        return eventService.create(principal.id(), scheduleId, request);
    }

    @GetMapping("/schedules/{scheduleId}/events")
    public List<EventResponse> list(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long scheduleId) {
        return eventService.list(principal.id(), scheduleId);
    }

    @GetMapping("/events/{eventId}")
    public EventResponse get(@AuthenticationPrincipal UserPrincipal principal,
                             @PathVariable Long eventId) {
        return eventService.get(principal.id(), eventId);
    }

    @PatchMapping("/events/{eventId}")
    public EventResponse update(@AuthenticationPrincipal UserPrincipal principal,
                                @PathVariable Long eventId,
                                @Valid @RequestBody UpdateEventRequest request) {
        return eventService.update(principal.id(), eventId, request);
    }

    @DeleteMapping("/events/{eventId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal UserPrincipal principal,
                       @PathVariable Long eventId) {
        eventService.delete(principal.id(), eventId);
    }

    @GetMapping("/schedules/{scheduleId}/occurrences")
    public List<OccurrenceService.Occurrence> occurrences(@AuthenticationPrincipal UserPrincipal principal,
                                                          @PathVariable Long scheduleId,
                                                          @RequestParam(required = false) String from,
                                                          @RequestParam(required = false) String to) {
        return eventService.occurrences(principal.id(), scheduleId, from, to);
    }

    @GetMapping("/schedules/{scheduleId}/today")
    public List<OccurrenceService.Occurrence> today(@AuthenticationPrincipal UserPrincipal principal,
                                                     @PathVariable Long scheduleId) {
        return eventService.todayOccurrences(principal.id(), scheduleId);
    }
}
