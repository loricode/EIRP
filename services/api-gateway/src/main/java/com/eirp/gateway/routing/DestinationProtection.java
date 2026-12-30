package com.eirp.gateway.routing;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.apache.hc.client5.http.ConnectTimeoutException;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** Limita las llamadas simultáneas a un servicio y deja de llamarlo mientras falle. Nunca repite una petición. */
class DestinationProtection implements HandlerFilterFunction<ServerResponse, ServerResponse> {

    private static final Set<Integer> SERVICE_FAILURES = Set.of(500, 502, 503, 504);
    private static final Duration SHORT_WAIT = Duration.ofSeconds(1);

    private final String destination;
    private final CircuitBreaker breaker;
    private final Bulkhead calls;
    private final Duration openFor;
    private final Rejections rejections;

    DestinationProtection(
            String destination, CircuitBreaker breaker, Bulkhead calls, Duration openFor, Rejections rejections) {
        this.destination = destination;
        this.breaker = breaker;
        this.calls = calls;
        this.openFor = openFor;
        this.rejections = rejections;
    }

    @Override
    public ServerResponse filter(ServerRequest request, HandlerFunction<ServerResponse> service) throws Exception {
        if (!calls.tryAcquirePermission()) {
            return rejections.reject(request, destination, Rejection.SATURATED, SHORT_WAIT);
        }
        try {
            return breaker.tryAcquirePermission()
                    ? call(request, service)
                    : rejections.reject(request, destination, Rejection.CIRCUIT_OPEN, untilNextTrial());
        } finally {
            calls.onComplete();
        }
    }

    private ServerResponse call(ServerRequest request, HandlerFunction<ServerResponse> service) throws Exception {
        long start = System.nanoTime();
        try {
            ServerResponse response = service.handle(request);
            long elapsed = System.nanoTime() - start;
            if (SERVICE_FAILURES.contains(response.statusCode().value())) {
                breaker.onError(elapsed, TimeUnit.NANOSECONDS, new IOException("HTTP " + response.statusCode()));
            } else {
                breaker.onSuccess(elapsed, TimeUnit.NANOSECONDS);
            }
            return response;
        } catch (Exception e) {
            breaker.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, e);
            Rejection reason = reasonOf(e);
            if (reason == null) {
                throw e;
            }
            return rejections.reject(
                    request, destination, reason, reason == Rejection.UNREACHABLE ? SHORT_WAIT : null);
        }
    }

    /** Distingue si la petición pudo llegar al servicio. Nulo si el error no es de comunicación. */
    private static Rejection reasonOf(Exception error) {
        Rejection reason = null;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            switch (cause) {
                case ConnectTimeoutException e -> { return Rejection.UNREACHABLE; }
                case ConnectException e -> { return Rejection.UNREACHABLE; }
                case UnknownHostException e -> { return Rejection.UNREACHABLE; }
                case SocketTimeoutException e -> { return Rejection.TIMEOUT; }
                case IOException e -> reason = Rejection.CONNECTION_LOST;
                default -> { }
            }
        }
        return reason;
    }

    private Duration untilNextTrial() {
        return breaker.getState() == CircuitBreaker.State.OPEN ? openFor : SHORT_WAIT;
    }
}
