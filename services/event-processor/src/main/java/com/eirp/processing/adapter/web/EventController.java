package com.eirp.processing.adapter.web;

import com.eirp.processing.application.EventStatusStore;
import com.eirp.processing.application.EventStatusStore.EventView;
import com.eirp.processing.application.EventStatusStore.UnavailableException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/events")
class EventController {

    private final EventStatusStore statuses;

    EventController(EventStatusStore statuses) {
        this.statuses = statuses;
    }

    @GetMapping("/{eventId}")
    ResponseEntity<EventView> find(@PathVariable UUID eventId) {
        return ResponseEntity.of(statuses.find(eventId));
    }

    @ExceptionHandler
    ProblemDetail unavailable(UnavailableException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
    }
}
