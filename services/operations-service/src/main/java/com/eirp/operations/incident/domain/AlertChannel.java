package com.eirp.operations.incident.domain;

import java.time.Duration;
import java.time.Instant;

/**
 * Estado del sistema de alertas, según una señal que debe llegar siempre. Sin ella, que una alerta deje de repetirse
 * no significa nada.
 */
public final class AlertChannel {

    private final Duration silence;
    private final Instant watchingSince;
    private Instant lastSignal;
    private Instant continuousSince;

    public AlertChannel(Duration silence, Instant now) {
        this.silence = silence;
        this.watchingSince = now;
    }

    public synchronized void signal(Instant now) {
        if (!isWorking(now)) {
            continuousSince = now;
        }
        lastSignal = now;
    }

    public synchronized boolean isWorking(Instant now) {
        return lastSignal != null && now.isBefore(lastSignal.plus(silence));
    }

    /** Lleva demasiado sin señal. Se cuenta también desde el arranque, para no culparlo de una caída propia. */
    public synchronized boolean isLost(Instant now) {
        Instant last = lastSignal == null ? watchingSince : lastSignal;
        return !now.isBefore(last.plus(silence));
    }

    /** Funciona desde hace el tiempo suficiente para que toda alerta activa se haya repetido. */
    public synchronized boolean silenceMeansRecovery(Instant now) {
        return isWorking(now) && !now.isBefore(continuousSince.plus(silence));
    }

    public synchronized Instant lastSignal() {
        return lastSignal == null ? watchingSince : lastSignal;
    }
}
