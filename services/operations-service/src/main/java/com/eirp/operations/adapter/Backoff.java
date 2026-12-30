package com.eirp.operations.adapter;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Para tareas periódicas: tras cada fallo espera más, hasta un máximo. */
public final class Backoff {

    private static final Logger log = LoggerFactory.getLogger(Backoff.class);
    private static final Duration FIRST = Duration.ofSeconds(1);
    private static final Duration MAX = Duration.ofSeconds(15);

    private Duration current = Duration.ZERO;
    private long resumeAt = System.nanoTime();

    public void run(String failure, Runnable work) {
        if (System.nanoTime() - resumeAt < 0) {
            return;
        }
        try {
            work.run();
            current = Duration.ZERO;
        } catch (RuntimeException e) {
            current = current.isZero() ? FIRST : current.multipliedBy(2);
            if (current.compareTo(MAX) > 0) {
                current = MAX;
            }
            resumeAt = System.nanoTime() + current.toNanos();
            log.error("{}: {}. Retrying in {} s", failure, e.getMessage(), current.toSeconds());
        }
    }
}
