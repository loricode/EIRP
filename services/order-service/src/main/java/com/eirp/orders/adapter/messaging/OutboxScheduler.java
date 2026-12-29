package com.eirp.orders.adapter.messaging;

import com.eirp.orders.application.OutboxRelay;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Vacía el outbox periódicamente. Tras un fallo espera cada vez más, hasta un máximo. */
@Component
@ConditionalOnBooleanProperty(name = "eirp.outbox.enabled", matchIfMissing = true)
class OutboxScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxScheduler.class);
    private static final Duration FIRST_BACKOFF = Duration.ofSeconds(1);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(15);

    private final OutboxRelay relay;
    private final int batchSize;
    private Duration backoff = Duration.ZERO;
    private long resumeAt = System.nanoTime();

    OutboxScheduler(OutboxRelay relay, @Value("${eirp.outbox.batch-size}") int batchSize) {
        this.relay = relay;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${eirp.outbox.interval}")
    void drain() {
        if (System.nanoTime() - resumeAt < 0) {
            return;
        }
        try {
            OutboxRelay.Batch batch;
            do {
                batch = relay.publishBatch(batchSize);
            } while (batch.failed() == 0 && batch.published() == batchSize);

            if (batch.failed() == 0) {
                backoff = Duration.ZERO;
            } else {
                pause(batch.failed() + " events could not be published: " + batch.firstError());
            }
        } catch (RuntimeException e) {
            pause("Outbox unavailable: " + e.getMessage());
        }
    }

    private void pause(String reason) {
        backoff = backoff.isZero() ? FIRST_BACKOFF : backoff.multipliedBy(2);
        if (backoff.compareTo(MAX_BACKOFF) > 0) {
            backoff = MAX_BACKOFF;
        }
        resumeAt = System.nanoTime() + backoff.toNanos();
        log.error("{}. Retrying in {} s", reason, backoff.toSeconds());
    }
}
