package com.eirp.gateway.routing;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** Responde en lugar del servicio y deja constancia del motivo en las métricas y en la traza. */
@Component
class Rejections {

    private static final String CORRELATION_HEADER = "X-Correlation-Id";
    private static final Pattern CORRELATION_FORMAT = Pattern.compile("[A-Za-z0-9-]{1,64}");

    private final MeterRegistry metrics;
    private final Tracer tracer;

    Rejections(MeterRegistry metrics, Tracer tracer, GatewayProperties properties) {
        this.metrics = metrics;
        this.tracer = tracer;
        // Desde cero: así una consulta distingue "ningún rechazo" de "no hay datos".
        properties.destinations().keySet().forEach(destination -> {
            for (Rejection reason : Rejection.values()) {
                counter(destination, reason);
            }
        });
    }

    /** @param retryAfter nulo si esperar no ayuda o si hay que comprobar antes el resultado */
    ServerResponse reject(ServerRequest request, String destination, Rejection reason, Duration retryAfter) {
        counter(destination, reason).increment();
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(reason.status, reason.detail);
        problem.setProperty("reason", reason.code());
        ServerResponse.BodyBuilder response =
                ServerResponse.status(reason.status).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (retryAfter != null) {
            response.header(HttpHeaders.RETRY_AFTER, String.valueOf(inSeconds(retryAfter)));
        }

        Span span = tracer.currentSpan();
        if (span != null) {
            span.tag("eirp.rejection", reason.code()).tag("eirp.destination", destination);
        }
        correlationId(request).ifPresent(id -> response.header(CORRELATION_HEADER, id));
        return response.body(problem);
    }

    /** Así la traza de cualquier petición se encuentra con el identificador que conoce quien la hizo. */
    ServerRequest identify(ServerRequest request) {
        Span span = tracer.currentSpan();
        if (span != null) {
            correlationId(request).ifPresent(id -> span.tag("eirp.correlation_id", id));
        }
        return request;
    }

    private static Optional<String> correlationId(ServerRequest request) {
        return Optional.ofNullable(request.headers().firstHeader(CORRELATION_HEADER))
                .filter(id -> CORRELATION_FORMAT.matcher(id).matches());
    }

    /** Redondea hacia arriba: esperar de menos provocaría otro rechazo. */
    private static long inSeconds(Duration wait) {
        return Math.max(1, wait.plusSeconds(1).minusNanos(1).toSeconds());
    }

    private Counter counter(String destination, Rejection reason) {
        return metrics.counter("eirp.gateway.rejections", "destination", destination, "reason", reason.code());
    }
}
