package com.eirp.operations.application;

import com.eirp.operations.domain.DeadLetter;
import com.eirp.operations.domain.Failure;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FailureIntake {

    private static final Logger log = LoggerFactory.getLogger(FailureIntake.class);

    private final FailureStore failures;
    private final Clock clock;

    public FailureIntake(FailureStore failures, Clock clock) {
        this.failures = failures;
        this.clock = clock;
    }

    /** Recibir dos veces el mismo mensaje no cambia nada. */
    @Transactional
    public void register(DeadLetter message) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (failures.insertIfAbsent(message, Failure.open(message, now))) {
            return;
        }
        Failure known = failures.lockByKey(message.key()).orElseThrow();
        if (!known.isReopenedBy(message)) {
            log.info("Duplicate dead letter ignored: failure {}, replay {}", known.id(), message.replay());
            return;
        }
        Failure reopened = known.reopen(message, now);
        failures.update(reopened);
        failures.finishReplay(reopened, "FAILED");
    }
}
