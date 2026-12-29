package com.eirp.processing.application;

import com.eirp.processing.domain.Delivery;
import com.eirp.processing.domain.EventStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EventStatusStore {

    /** Repetir la misma escritura no cambia nada. @throws UnavailableException si no se pudo guardar */
    void record(Transition transition);

    /** @throws UnavailableException si no se pudo consultar */
    Optional<EventView> find(UUID eventId);

    record Transition(
            UUID eventId, String correlationId, EventStatus status, Delivery delivery, String reason, Instant occurredAt) {}

    record EventView(
            UUID eventId,
            String correlationId,
            EventStatus status,
            int replays,
            int attempts,
            List<HistoryEntry> history) {}

    record HistoryEntry(EventStatus status, int replay, int attempt, String reason, Instant occurredAt) {}

    class UnavailableException extends RuntimeException {
        public UnavailableException(Throwable cause) {
            super("Event status store unavailable", cause);
        }
    }
}
