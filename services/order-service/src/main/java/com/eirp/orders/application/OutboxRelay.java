package com.eirp.orders.application;

import com.eirp.orders.application.EventOutbox.PendingEvent;
import com.eirp.orders.application.EventPublisher.Result;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Publica un lote de eventos pendientes. Si el proceso cae antes de confirmar la transacción,
 * Oracle libera las filas y el lote se publica de nuevo: la entrega es al menos una vez.
 */
@Service
public class OutboxRelay {

    private final EventOutbox outbox;
    private final EventPublisher publisher;

    public OutboxRelay(EventOutbox outbox, EventPublisher publisher) {
        this.outbox = outbox;
        this.publisher = publisher;
    }

    /** Más plazo que una petición: espera hasta 5 s las confirmaciones de RabbitMQ con las filas bloqueadas. */
    @Transactional(timeout = 15)
    public Batch publishBatch(int size) {
        List<PendingEvent> pending = outbox.lockPending(size);
        if (pending.isEmpty()) {
            return new Batch(0, 0, null);
        }
        List<Result> results = publisher.publish(pending);
        List<Result> failed = results.stream().filter(result -> !result.delivered()).toList();
        outbox.markPublished(results.stream().filter(Result::delivered).map(Result::eventId).toList());
        failed.forEach(result -> outbox.markFailed(result.eventId(), result.error()));
        return new Batch(
                results.size() - failed.size(),
                failed.size(),
                failed.isEmpty() ? null : failed.getFirst().error());
    }

    public record Batch(int published, int failed, String firstError) {}
}
