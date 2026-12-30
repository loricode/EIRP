package com.eirp.operations.incident.application;

import com.eirp.operations.application.FailureStore.Page;
import com.eirp.operations.incident.domain.AlertNotice;
import com.eirp.operations.incident.domain.Incident;
import com.eirp.operations.incident.domain.IncidentState;
import com.eirp.operations.incident.domain.Severity;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IncidentStore {

    /** Devuelve falso si el componente ya tiene un incidente sin cerrar. */
    boolean insertIfNoneUnclosed(Incident incident, IncidentContext context);

    Optional<Incident> lockUnclosed(String component);

    Optional<Incident> lockById(UUID incidentId);

    void update(Incident incident);

    /** Las alertas del incidente, también las terminadas. */
    List<Alert> alerts(UUID incidentId);

    /** Guarda la alerta como activa, sea nueva o una que vuelve. */
    void saveActive(UUID incidentId, AlertNotice notice, Instant now);

    void endAlert(UUID incidentId, String fingerprint, Instant endedAt);

    void addHistory(UUID incidentId, HistoryType type, String actorName, String detail, Instant now);

    /** Alertas activas que no se repiten desde antes de {@code limit}. */
    List<ActiveAlert> findSilent(Instant limit);

    /** Incidentes recuperados antes de {@code limit} de los que nadie se hizo cargo. */
    List<UUID> findUnattended(Instant limit);

    Page<Incident> list(IncidentState state, String component, Long before, int limit);

    Optional<IncidentDetail> findDetail(UUID incidentId);

    List<Incident> findUnclosed(Collection<String> components);

    long countUnclosed(Severity severity);

    record Alert(
            String fingerprint,
            String name,
            Severity severity,
            String summary,
            Instant startedAt,
            Instant lastSeenAt,
            Instant endedAt) {
        public boolean active() {
            return endedAt == null;
        }
    }

    record ActiveAlert(String component, Alert alert) {}

    record HistoryEntry(Instant occurredAt, HistoryType type, String actorName, String detail) {}

    /** {@code context} es nulo si no pudo obtenerse. */
    record IncidentDetail(
            Incident incident, IncidentContext context, List<Alert> alerts, List<HistoryEntry> history) {}

    enum HistoryType {
        OPENED,
        ALERT_STARTED,
        ALERT_ENDED,
        ACKNOWLEDGED,
        RECOVERED,
        RELAPSED,
        CLOSED
    }
}
