package com.eirp.operations.incident.domain;

public enum IncidentState {
    /** Hay un problema y nadie se ha hecho cargo. */
    OPEN,
    /** Una persona lo atiende. */
    ACKNOWLEDGED,
    /** Ya no hay síntomas. Falta anotar la causa. */
    RECOVERED,
    CLOSED
}
