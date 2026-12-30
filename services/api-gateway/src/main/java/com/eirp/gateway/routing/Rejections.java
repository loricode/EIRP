package com.eirp.gateway.routing;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import java.time.Duration;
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
        String correlationId = request.headers().firstHeader(CORRELATION_HEADER);
        if (correlationId != null && CORRELATION_FORMAT.matcher(correlationId).matches()) {
            response.header(CORRELATION_HEADER, correlationId);
            if (span != null) {
                span.tag("eirp.correlation_id", correlationId);
            }
        }
        return response.body(problem);
    }

    /** Redondea hacia arriba: esperar de menos provocaría otro rechazo. */
    private static long inSeconds(Duration wait) {
        return Math.max(1, wait.plusSeconds(1).minusNanos(1).toSeconds());
    }

    private Counter counter(String destination, Rejection reason) {
        return metrics.counter("eirp.gateway.rejections", "destination", destination, "reason", reason.code());
    }
}
