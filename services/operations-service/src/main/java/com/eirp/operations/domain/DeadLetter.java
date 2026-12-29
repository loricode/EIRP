package com.eirp.operations.domain;

import java.util.UUID;

/**
 * Mensaje recibido de la DLQ.
 *
 * @param key identifica al evento aunque su contenido sea ilegible
 * @param eventId nulo si no pudo leerse
 * @param replay reproceso en el que falló; 0 es la entrega original
 */
public record DeadLetter(
        String key,
        UUID eventId,
        String messageId,
        String correlationId,
        String contentType,
        byte[] payload,
        int replay,
        int attempts,
        String reason) {}
