package com.eirp.operations.application;

import com.eirp.operations.application.FailureStore.PendingReplay;
import com.eirp.operations.domain.Failure;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Publica los reprocesos aceptados. Si el proceso cae antes de confirmar la transacción se publican otra vez,
 * con el mismo número de reproceso: el procesador no repite el efecto.
 */
@Service
public class ReplayRelay {

    private final FailureStore failures;
    private final ReplayPublisher publisher;
    private final Clock clock;

    public ReplayRelay(FailureStore failures, ReplayPublisher publisher, Clock clock) {
        this.failures = failures;
        this.publisher = publisher;
        this.clock = clock;
    }

    /** Más plazo que una petición: espera hasta 5 s las confirmaciones de RabbitMQ con las filas bloqueadas. */
    @Transactional(timeout = 15)
    public Batch publishBatch(int size) {
        List<PendingReplay> pending = failures.lockPendingReplays(size);
        if (pending.isEmpty()) {
            return new Batch(0, 0, null);
        }
        List<String> errors = publisher.publish(pending);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        int published = 0;
        String firstError = null;
        for (int i = 0; i < pending.size(); i++) {
            if (errors.get(i) == null) {
                Failure failure = pending.get(i).failure().published(now);
                failures.update(failure);
                failures.markReplayPublished(failure);
                published++;
            } else if (firstError == null) {
                firstError = errors.get(i);
            }
        }
        return new Batch(published, pending.size() - published, firstError);
    }

    public record Batch(int published, int failed, String firstError) {}
}
