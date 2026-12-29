package com.eirp.processing.domain;

public enum EventStatus {
    RETRYING(false),
    DEAD_LETTERED(false),
    PROCESSED(true),
    REJECTED(true);

    private final boolean terminal;

    EventStatus(boolean terminal) {
        this.terminal = terminal;
    }

    /** Un estado definitivo no se reemplaza. DEAD_LETTERED no lo es: el evento puede recuperarse. */
    public boolean terminal() {
        return terminal;
    }
}
