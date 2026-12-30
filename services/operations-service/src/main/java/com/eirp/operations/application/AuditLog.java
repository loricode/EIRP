package com.eirp.operations.application;

import com.eirp.operations.application.FailureStore.Page;
import com.eirp.operations.domain.Failure;
import java.time.Instant;
import java.util.UUID;

/** Solo admite añadir y consultar. */
public interface AuditLog {

    void append(Operator operator, Action action, Failure failure, String reason, Instant now);

    /** {@code reason} puede ser nulo: hacerse cargo no exige explicarlo. */
    void appendIncident(Operator operator, Action action, UUID incidentId, String reason, Instant now);

    Page<Entry> list(UUID failureId, UUID incidentId, Long before, int limit);

    enum Action {
        REPLAY_REQUESTED,
        FAILURE_DISCARDED,
        INCIDENT_ACKNOWLEDGED,
        INCIDENT_CLOSED
    }

    /** Es sobre un fallo o sobre un incidente: el otro identificador es nulo. */
    record Entry(
            long id,
            Instant occurredAt,
            String operatorId,
            String operatorName,
            Action action,
            UUID failureId,
            UUID eventId,
            UUID incidentId,
            String reason) {}
}
