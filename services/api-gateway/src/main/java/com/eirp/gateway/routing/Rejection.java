package com.eirp.gateway.routing;

import org.springframework.http.HttpStatus;

/** Motivos por los que el gateway responde sin una respuesta del servicio. */
enum Rejection {
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Request limit exceeded"),
    BODY_TOO_LARGE(HttpStatus.CONTENT_TOO_LARGE, "The request body is too large"),
    SLOW_UPLOAD(HttpStatus.REQUEST_TIMEOUT, "The request body did not arrive in time"),
    SATURATED(HttpStatus.SERVICE_UNAVAILABLE, "Too many requests in progress. The request was not processed"),
    CIRCUIT_OPEN(HttpStatus.SERVICE_UNAVAILABLE, "The service is failing. The request was not processed"),
    UNREACHABLE(HttpStatus.SERVICE_UNAVAILABLE, "The service is unreachable. The request was not processed"),
    CONNECTION_LOST(HttpStatus.BAD_GATEWAY, Rejection.UNCERTAIN),
    TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, Rejection.UNCERTAIN);

    private static final String UNCERTAIN = "The service did not answer, but the operation may have completed."
            + " Check its result, or retry it with the same Idempotency-Key";

    final HttpStatus status;
    final String detail;

    Rejection(HttpStatus status, String detail) {
        this.status = status;
        this.detail = detail;
    }

    String code() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
