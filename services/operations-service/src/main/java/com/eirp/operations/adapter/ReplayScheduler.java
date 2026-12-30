package com.eirp.operations.adapter;

import com.eirp.operations.application.ReplayRelay;
import com.eirp.operations.application.ReplayTracking;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Publica los reprocesos aceptados y averigua su resultado. */
@Component
@ConditionalOnBooleanProperty(name = "eirp.replay.enabled", matchIfMissing = true)
class ReplayScheduler {

    private final ReplayRelay relay;
    private final ReplayTracking tracking;
    private final int batchSize;
    private final Backoff publishing = new Backoff();
    private final Backoff checking = new Backoff();

    ReplayScheduler(ReplayRelay relay, ReplayTracking tracking, @Value("${eirp.replay.batch-size}") int batchSize) {
        this.relay = relay;
        this.tracking = tracking;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${eirp.replay.publish-interval}")
    void publish() {
        publishing.run("Replays not published", () -> {
            ReplayRelay.Batch batch;
            do {
                batch = relay.publishBatch(batchSize);
            } while (batch.failed() == 0 && batch.published() == batchSize);
            if (batch.failed() > 0) {
                throw new IllegalStateException(batch.failed() + " pending: " + batch.firstError());
            }
        });
    }

    @Scheduled(fixedDelayString = "${eirp.replay.check-interval}")
    void check() {
        checking.run("Replay outcomes not checked", () -> {
            while (tracking.checkBatch(batchSize) == batchSize) {
                // Puede haber más por resolver.
            }
        });
    }
}
