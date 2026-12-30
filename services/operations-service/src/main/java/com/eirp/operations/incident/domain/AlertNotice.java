package com.eirp.operations.incident.domain;

import java.time.Instant;

/**
 * Aviso de que una alerta sigue activa o ha terminado. La huella la identifica: la hora de inicio no sirve, porque
 * cambia si se recrea el sistema de alertas.
 */
public record AlertNotice(
        String fingerprint,
        String name,
        String component,
        Severity severity,
        String summary,
        boolean active,
        Instant startedAt,
        Instant endedAt) {}
