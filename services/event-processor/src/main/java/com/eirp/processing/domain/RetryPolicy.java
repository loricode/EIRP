package com.eirp.processing.domain;

public record RetryPolicy(int maxRetries) {

    /** @param attempt intento que acaba de fallar; el primero es 1 */
    public boolean allowsRetryAfter(int attempt) {
        return attempt <= maxRetries;
    }
}
