package com.eirp.processing.adapter.telemetry;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Completa la operación en curso, que crea la biblioteca de mensajería a partir de la cabecera recibida. */
@Component
public class Traces {

    private final Tracer tracer;

    Traces(Tracer tracer) {
        this.tracer = tracer;
    }

    /** Permite buscar la traza por estos datos. No van en las métricas: crearían una serie por orden. */
    public void identify(UUID eventId, String correlationId) {
        Span span = tracer.currentSpan();
        if (span == null) {
            return;
        }
        if (eventId != null) {
            span.tag("eirp.event_id", eventId.toString());
        }
        if (correlationId != null) {
            span.tag("eirp.correlation_id", correlationId);
        }
    }

    public void attempt(int replay, int attempt) {
        Span span = tracer.currentSpan();
        if (span != null) {
            span.tag("eirp.replay", replay).tag("eirp.attempt", attempt);
        }
    }

    /** Marca el intento como fallido. El motivo completo está en los logs de la misma traza. */
    public void fail(String decision) {
        Span span = tracer.currentSpan();
        if (span != null) {
            span.error(new FailedAttempt(decision));
        }
    }

    /** Sin pila de llamadas: solo da texto al error en la traza. */
    private static final class FailedAttempt extends RuntimeException {
        FailedAttempt(String message) {
            super(message, null, false, false);
        }
    }
}
