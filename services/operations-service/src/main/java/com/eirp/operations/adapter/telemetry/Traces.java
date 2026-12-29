package com.eirp.operations.adapter.telemetry;

import io.micrometer.tracing.Link;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Guarda el contexto de una traza junto a un dato y la continúa más tarde, quizá en otro proceso. */
@Component
public class Traces {

    private static final String HEADER = "traceparent";
    private static final Pattern FORMAT = Pattern.compile("00-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}");

    private final Tracer tracer;
    private final Propagator propagator;

    Traces(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** Contexto actual en formato W3C, o nulo si no hay ninguna traza. */
    public String currentContext() {
        Span span = tracer.currentSpan();
        if (span == null) {
            return null;
        }
        Map<String, String> headers = new HashMap<>();
        propagator.inject(span.context(), headers, Map::put);
        String context = headers.get(HEADER);
        return isValid(context) ? context : null;
    }

    /**
     * Inicia una operación dentro de la traza guardada. Si no la hay o no es legible, empieza una nueva.
     *
     * @param linked contexto de otra traza relacionada, o nulo
     */
    public Span start(String name, String context, String linked) {
        Map<String, String> headers = isValid(context) ? Map.of(HEADER, context) : Map.of();
        Span.Builder span = propagator.extract(headers, Map::get).name(name);
        Matcher parts = linked == null ? null : FORMAT.matcher(linked);
        if (parts != null && parts.matches()) {
            span.addLink(new Link(tracer.traceContextBuilder()
                    .traceId(parts.group(1)).spanId(parts.group(2)).sampled(true).build()));
        }
        return span.start();
    }

    /** Ejecuta un trabajo como parte de esa operación. No la termina. */
    public void run(Span span, Runnable work) {
        Tracer.SpanInScope scope = tracer.withSpan(span);
        try {
            work.run();
        } finally {
            scope.close();
        }
    }

    /** {@code error} es nulo si la operación terminó bien. */
    public static void finish(Span span, String error) {
        if (error != null) {
            span.error(new FailedOperation(error));
        }
        span.end();
    }

    /** Permite buscar la traza por estos datos. No van en las métricas: crearían una serie por orden. */
    public static void identify(Span span, UUID eventId, String correlationId) {
        if (eventId != null) {
            span.tag("eirp.event_id", eventId.toString());
        }
        if (correlationId != null) {
            span.tag("eirp.correlation_id", correlationId);
        }
    }

    public void identifyCurrent(UUID eventId, String correlationId) {
        Span span = tracer.currentSpan();
        if (span != null) {
            identify(span, eventId, correlationId);
        }
    }

    /** Contexto actual solo si venía de otro servicio; nulo si la traza empezó aquí. */
    public String receivedContext() {
        Span span = tracer.currentSpan();
        String parent = span == null ? null : span.context().parentId();
        return parent == null || parent.isBlank() ? null : currentContext();
    }

    /** Identificador de la traza de un contexto guardado, o nulo. */
    public static String traceId(String context) {
        return isValid(context) ? context.substring(3, 35) : null;
    }

    private static boolean isValid(String context) {
        return context != null && FORMAT.matcher(context).matches();
    }

    /** Sin pila de llamadas: solo da texto al error en la traza. */
    private static final class FailedOperation extends RuntimeException {
        FailedOperation(String message) {
            super(message, null, false, false);
        }
    }
}
