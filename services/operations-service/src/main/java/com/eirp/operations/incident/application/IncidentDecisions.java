package com.eirp.operations.incident.application;

import com.eirp.operations.application.AuditLog;
import com.eirp.operations.application.AuditLog.Action;
import com.eirp.operations.application.Operator;
import com.eirp.operations.incident.application.IncidentStore.HistoryType;
import com.eirp.operations.incident.domain.Incident;
import com.eirp.operations.incident.domain.Incident.Assignee;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Decisiones de los operadores. Cada una se guarda junto a su historial y su auditoría o no se guarda. */
@Service
public class IncidentDecisions {

    private final IncidentStore incidents;
    private final AuditLog audit;
    private final Clock clock;

    public IncidentDecisions(IncidentStore incidents, AuditLog audit, Clock clock) {
        this.incidents = incidents;
        this.audit = audit;
        this.clock = clock;
    }

    /** Vacío si el incidente no existe. */
    @Transactional
    public Optional<Incident> acknowledge(UUID incidentId, Operator operator) {
        return incidents.lockById(incidentId).map(incident -> {
            Instant now = now();
            Incident acknowledged = incident.acknowledge(new Assignee(operator.id(), operator.name()), now);
            incidents.update(acknowledged);
            incidents.addHistory(incidentId, HistoryType.ACKNOWLEDGED, operator.name(), null, now);
            audit.appendIncident(operator, Action.INCIDENT_ACKNOWLEDGED, incidentId, null, now);
            return acknowledged;
        });
    }

    /** Vacío si el incidente no existe. */
    @Transactional
    public Optional<Incident> close(UUID incidentId, Operator operator, String cause) {
        return incidents.lockById(incidentId).map(incident -> {
            Instant now = now();
            Incident closed = incident.close(cause, now);
            incidents.update(closed);
            incidents.addHistory(incidentId, HistoryType.CLOSED, operator.name(), cause, now);
            audit.appendIncident(operator, Action.INCIDENT_CLOSED, incidentId, cause, now);
            return closed;
        });
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }
}
