package com.eirp.operations.catalog.domain;

import java.time.Instant;

/** {@code since}: desde cuándo está en ese estado. Indica si el componente responde, no si le falta algo. */
public record Health(Status status, Instant since, Instant checkedAt) {

    public static final Health UNKNOWN = new Health(Status.UNKNOWN, null, null);

    public Health observed(Status newStatus, Instant now) {
        return new Health(newStatus, newStatus == status && since != null ? since : now, now);
    }

    public enum Status {
        UP,
        DOWN,
        UNKNOWN
    }
}
