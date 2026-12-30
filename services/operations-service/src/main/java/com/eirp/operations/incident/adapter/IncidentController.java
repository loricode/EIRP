package com.eirp.operations.incident.adapter;

import com.eirp.operations.adapter.web.Requests;
import com.eirp.operations.application.FailureStore.Page;
import com.eirp.operations.catalog.domain.Catalog;
import com.eirp.operations.incident.application.IncidentContext;
import com.eirp.operations.incident.application.IncidentDecisions;
import com.eirp.operations.incident.application.IncidentStore;
import com.eirp.operations.incident.application.IncidentStore.Alert;
import com.eirp.operations.incident.application.IncidentStore.HistoryEntry;
import com.eirp.operations.incident.application.IncidentStore.IncidentDetail;
import com.eirp.operations.incident.domain.Incident;
import com.eirp.operations.incident.domain.Incident.IllegalTransitionException;
import com.eirp.operations.incident.domain.IncidentState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/incidents")
class IncidentController {

    private static final Duration MARGIN = Duration.ofMinutes(5);

    private final IncidentStore incidents;
    private final IncidentDecisions decisions;
    private final Catalog catalog;
    private final Clock clock;
    private final String dashboard;

    IncidentController(
            IncidentStore incidents,
            IncidentDecisions decisions,
            Catalog catalog,
            Clock clock,
            @Value("${eirp.incidents.dashboard-url}") String dashboard) {
        this.incidents = incidents;
        this.decisions = decisions;
        this.catalog = catalog;
        this.clock = clock;
        this.dashboard = dashboard;
    }

    @GetMapping
    Page<Incident> list(
            @RequestParam(required = false) IncidentState state,
            @RequestParam(required = false) String component,
            @RequestParam(required = false) Long before,
            @RequestParam(defaultValue = "50") int limit) {
        return incidents.list(state, component, before, Requests.pageSize(limit));
    }

    @GetMapping("/{incidentId}")
    ResponseEntity<DetailView> find(@PathVariable UUID incidentId) {
        return ResponseEntity.of(incidents.findDetail(incidentId).map(this::view));
    }

    @PostMapping("/{incidentId}/acknowledge")
    ResponseEntity<Incident> acknowledge(@PathVariable UUID incidentId, @AuthenticationPrincipal Jwt token) {
        return ResponseEntity.of(decisions.acknowledge(incidentId, Requests.operator(token)));
    }

    @PostMapping("/{incidentId}/close")
    ResponseEntity<Incident> close(
            @PathVariable UUID incidentId, @RequestBody CloseRequest request, @AuthenticationPrincipal Jwt token) {
        return ResponseEntity.of(decisions.close(
                incidentId, Requests.operator(token), Requests.text("cause", request.cause())));
    }

    @ExceptionHandler
    ProblemDetail illegalTransition(IllegalTransitionException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        problem.setProperty("state", e.state());
        return problem;
    }

    private DetailView view(IncidentDetail detail) {
        Incident incident = detail.incident();
        Instant end = incident.recoveredAt() == null ? clock.instant() : incident.recoveredAt();
        List<PossibleOrigin> origins = incident.state() == IncidentState.CLOSED
                ? List.of()
                : incidents.findUnclosed(catalog.dependenciesOf(incident.component())).stream()
                        .map(other -> new PossibleOrigin(other.id(), other.component(), other.state(), other.startedAt()))
                        .toList();
        IncidentContext context = detail.context();
        boolean failures = context != null && context.openFailures() != null && context.openFailures() > 0;
        return new DetailView(
                incident,
                Math.max(0, Duration.between(incident.startedAt(), end).toSeconds()),
                context,
                origins,
                detail.alerts(),
                detail.history(),
                new Links(
                        dashboard + "?from=" + incident.startedAt().minus(MARGIN).toEpochMilli()
                                + "&to=" + end.plus(MARGIN).toEpochMilli(),
                        failures ? "/api/v1/failures?state=OPEN" : null));
    }

    record CloseRequest(String cause) {}

    /** Incidente sin cerrar de algo que este componente necesita. Es una pista, no una conclusión. */
    record PossibleOrigin(UUID incidentId, String component, IncidentState state, Instant startedAt) {}

    record Links(String dashboard, String openFailures) {}

    /** {@code durationSeconds}: hasta que terminaron sus alertas, o hasta ahora si siguen activas. */
    record DetailView(
            Incident incident,
            long durationSeconds,
            IncidentContext context,
            List<PossibleOrigin> possibleOrigins,
            List<Alert> alerts,
            List<HistoryEntry> history,
            Links links) {}
}
