package com.eirp.processing.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderAccepted(
        UUID eventId, String correlationId, Instant occurredAt, UUID orderId, List<Line> lines) {

    public OrderAccepted {
        lines = List.copyOf(lines);
    }

    public record Line(String sku, int quantity) {}
}
