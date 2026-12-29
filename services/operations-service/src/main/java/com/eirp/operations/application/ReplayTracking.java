package com.eirp.operations.application;

import com.eirp.operations.domain.Failure;
import com.eirp.operations.domain.FailureState;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/** Averigua cómo terminaron los reprocesos. Si uno vuelve a fallar no avisa el procesador, sino la DLQ. */
@Service
public class ReplayTracking {

    private final FailureStore failures;
    private final EventOutcomes outcomes;
    private final TransactionOperations transaction;
    private final Clock clock;

    public ReplayTracking(
            FailureStore failures, EventOutcomes outcomes, TransactionOperations transaction, Clock clock) {
        this.failures = failures;
        this.outcomes = outcomes;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** Devuelve cuántos fallos se resolvieron. La consulta al procesador se hace sin transacción abierta. */
    public int checkBatch(int size) {
        int resolved = 0;
        for (Failure failure : failures.findReplaying(size)) {
            Optional<String> outcome = outcomes.find(failure.eventId());
            Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            if (outcome.isEmpty()) {
                transaction.executeWithoutResult(status -> failures.markChecked(failure.id(), now));
            } else if (Boolean.TRUE.equals(transaction.execute(status -> resolve(failure, outcome.get(), now)))) {
                resolved++;
            }
        }
        return resolved;
    }

    private boolean resolve(Failure seen, String outcome, Instant now) {
        Failure current = failures.lockById(seen.id()).orElseThrow();
        if (current.state() != FailureState.REPLAYING || current.replay() != seen.replay()) {
            return false; // Cambió mientras se consultaba al procesador.
        }
        Failure resolved = current.resolve(outcome, now);
        failures.update(resolved);
        failures.finishReplay(resolved, outcome);
        return true;
    }
}
