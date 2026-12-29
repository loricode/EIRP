package com.eirp.processing.domain;

import java.time.Instant;

/** Resultado definitivo de un evento. {@code rejectionReason} es nulo si se procesó. */
public record Outcome(String rejectionReason, Instant decidedAt) {

    public EventStatus status() {
        return rejectionReason == null ? EventStatus.PROCESSED : EventStatus.REJECTED;
    }
}
