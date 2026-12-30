package com.eirp.operations.incident.domain;

import java.time.Instant;
import java.util.UUID;

/** Problema de un componente y su ciclo de vida. Cada operación devuelve el estado siguiente o rechaza el cambio. */
public record Incident(
        UUID id,
        String component,
        IncidentState state,
        Severity severity,
        Instant startedAt,
        Instant detectedAt,
        Assignee assignee,
        Instant acknowledgedAt,
        Instant recoveredAt,
        Instant closedAt,
        String cause,
        int relapses,
        Instant updatedAt) {

    public static Incident open(String component, Severity severity, Instant startedAt, Instant now) {
        return new Incident(
                UUID.randomUUID(), component, IncidentState.OPEN, severity, startedAt, now,
                null, null, null, null, null, 0, now);
    }

    /** Hay una alerta activa. Si ya se había recuperado es una recaída, y conserva a su responsable. */
    public Incident alerted(Severity alertSeverity, Instant alertStartedAt, Instant now) {
        require(state != IncidentState.CLOSED, "alerted");
        boolean relapse = state == IncidentState.RECOVERED;
        IncidentState next = !relapse ? state : assignee == null ? IncidentState.OPEN : IncidentState.ACKNOWLEDGED;
        return new Incident(
                id, component, next, severity.max(alertSeverity),
                alertStartedAt.isBefore(startedAt) ? alertStartedAt : startedAt,
                detectedAt, assignee, acknowledgedAt, null, null, null, relapse ? relapses + 1 : relapses, now);
    }

    public Incident acknowledge(Assignee operator, Instant now) {
        require(state == IncidentState.OPEN, "acknowledged");
        return new Incident(
                id, component, IncidentState.ACKNOWLEDGED, severity, startedAt, detectedAt,
                operator, now, null, null, null, relapses, now);
    }

    /** Terminaron todas sus alertas, la última en {@code endedAt}. */
    public Incident recover(Instant endedAt, Instant now) {
        require(state == IncidentState.OPEN || state == IncidentState.ACKNOWLEDGED, "recovered");
        return new Incident(
                id, component, IncidentState.RECOVERED, severity, startedAt, detectedAt,
                assignee, acknowledgedAt, endedAt, null, null, relapses, now);
    }

    /** {@code cause} es nula si lo cierra el sistema porque nadie se hizo cargo. */
    public Incident close(String newCause, Instant now) {
        require(state == IncidentState.RECOVERED, "closed");
        return new Incident(
                id, component, IncidentState.CLOSED, severity, startedAt, detectedAt,
                assignee, acknowledgedAt, recoveredAt, now, newCause, relapses, now);
    }

    private void require(boolean allowed, String action) {
        if (!allowed) {
            throw new IllegalTransitionException(state, action);
        }
    }

    public record Assignee(String id, String name) {}

    public static class IllegalTransitionException extends RuntimeException {

        private final IncidentState state;

        IllegalTransitionException(IncidentState state, String action) {
            super("An incident in state " + state + " cannot be " + action);
            this.state = state;
        }

        public IncidentState state() {
            return state;
        }
    }
}
