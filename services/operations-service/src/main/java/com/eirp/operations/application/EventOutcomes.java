package com.eirp.operations.application;

import java.util.Optional;
import java.util.UUID;

public interface EventOutcomes {

    /**
     * Resultado definitivo del evento, o vacío si todavía no lo tiene.
     *
     * @throws UnavailableException si el procesador no responde
     */
    Optional<String> find(UUID eventId);

    class UnavailableException extends RuntimeException {
        public UnavailableException(Throwable cause) {
            super("Event processor unavailable: " + cause.getMessage(), cause);
        }
    }
}
