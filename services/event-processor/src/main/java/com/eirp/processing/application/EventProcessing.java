package com.eirp.processing.application;

import com.eirp.processing.application.EventStatusStore.Transition;
import com.eirp.processing.application.EventStatusStore.UnavailableException;
import com.eirp.processing.domain.Delivery;
import com.eirp.processing.domain.EventStatus;
import com.eirp.processing.domain.OrderAccepted;
import com.eirp.processing.domain.Outcome;
import com.eirp.processing.domain.RetryPolicy;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Orden de las escrituras: Oracle, estado, y después el mensaje. Si el proceso cae entre dos de ellas,
 * el mensaje se entrega otra vez y {@link ReservationLedger#reserveOnce} evita repetir el efecto.
 */
@Service
public class EventProcessing {

    private static final Logger log = LoggerFactory.getLogger(EventProcessing.class);

    private final ReservationLedger ledger;
    private final EventStatusStore statuses;
    private final RetryPolicy retryPolicy;
    private final Clock clock;

    public EventProcessing(
            ReservationLedger ledger, EventStatusStore statuses, RetryPolicy retryPolicy, Clock clock) {
        this.ledger = ledger;
        this.statuses = statuses;
        this.retryPolicy = retryPolicy;
        this.clock = clock;
    }

    public Decision process(OrderAccepted event, Delivery delivery) {
        Outcome outcome;
        try {
            outcome = ledger.reserveOnce(event);
        } catch (RuntimeException e) {
            // Una causa desconocida se trata como transitoria: si persiste, acabará en la DLQ.
            return failed(event, delivery, e);
        }
        Transition transition = new Transition(
                event.eventId(),
                event.correlationId(),
                outcome.status(),
                delivery,
                outcome.rejectionReason(),
                outcome.decidedAt());
        return recordThen(transition, new Decision.Complete());
    }

    /** Aparta un mensaje sin procesarlo. {@code eventId} es nulo si no pudo leerse. */
    public Decision reject(UUID eventId, String correlationId, Delivery delivery, String reason) {
        // Los motivos nombran campos y reglas, nunca valores: el contenido no debe llegar a los logs.
        log.warn("Event {} set aside without processing it: {}", eventId, reason);
        Decision deadLetter = new Decision.DeadLetter(delivery.attempt(), reason);
        return eventId == null
                ? deadLetter
                : recordThen(
                        new Transition(
                                eventId, correlationId, EventStatus.DEAD_LETTERED, delivery, reason, clock.instant()),
                        deadLetter);
    }

    private Decision failed(OrderAccepted event, Delivery delivery, RuntimeException cause) {
        int attempt = delivery.attempt();
        String reason = cause.getClass().getSimpleName() + ": " + cause.getMessage();
        boolean retry = retryPolicy.allowsRetryAfter(attempt);
        log.warn("Event {} failed on attempt {} ({}): {}",
                event.eventId(), attempt, retry ? "will retry" : "dead letter", reason);
        Transition transition = new Transition(
                event.eventId(),
                event.correlationId(),
                retry ? EventStatus.RETRYING : EventStatus.DEAD_LETTERED,
                delivery,
                reason,
                clock.instant());
        return recordThen(transition, retry ? new Decision.Retry(attempt) : new Decision.DeadLetter(attempt, reason));
    }

    private Decision recordThen(Transition transition, Decision decision) {
        try {
            statuses.record(transition);
            return decision;
        } catch (UnavailableException e) {
            log.warn("Status {} of event {} postponed: {}",
                    transition.status(), transition.eventId(), e.getCause().getMessage());
            return new Decision.Postpone(transition.delivery().attempt());
        }
    }
}
