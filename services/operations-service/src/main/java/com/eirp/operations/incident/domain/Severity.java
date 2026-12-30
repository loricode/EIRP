package com.eirp.operations.incident.domain;

/** De menor a mayor. */
public enum Severity {
    WARNING,
    CRITICAL;

    public Severity max(Severity other) {
        return compareTo(other) >= 0 ? this : other;
    }
}
