package com.eirp.operations.application;

import com.eirp.operations.application.AuditLog.Action;
import com.eirp.operations.domain.Failure;
import com.eirp.operations.domain.Failure.IllegalTransitionException;
import com.eirp.operations.domain.FailureState;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Decisiones de los operadores. Cada una se guarda junto a su registro de auditoría o no se guarda. */
@Service
public class FailureDecisions {

    private final FailureStore failures;
    private final AuditLog audit;
    private final Clock clock;

    public FailureDecisions(FailureStore failures, AuditLog audit, Clock clock) {
        this.failures = failures;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public List<ReplayResult> requestReplays(Collection<UUID> failureIds, Operator operator, String reason) {
        Instant now = now();
        List<ReplayResult> results = new ArrayList<>();
        // Siempre en el mismo orden: dos peticiones con los mismos fallos no pueden bloquearse entre sí.
        for (UUID id : new TreeSet<>(failureIds)) {
            Optional<Failure> found = failures.lockById(id);
            if (found.isEmpty()) {
                results.add(new ReplayResult(id, false, null, "The failure does not exist"));
                continue;
            }
            try {
                Failure requested = found.get().requestReplay(now);
                failures.update(requested);
                failures.addReplay(requested, operator, reason);
                audit.append(operator, Action.REPLAY_REQUESTED, requested, reason, now);
                results.add(new ReplayResult(id, true, requested.state(), null));
            } catch (IllegalTransitionException e) {
                results.add(new ReplayResult(id, false, found.get().state(), e.getMessage()));
            }
        }
        return results;
    }

    /** Vacío si el fallo no existe. */
    @Transactional
    public Optional<Failure> discard(UUID failureId, Operator operator, String reason) {
        return failures.lockById(failureId).map(failure -> {
            Instant now = now();
            Failure discarded = failure.discard(now);
            failures.update(discarded);
            audit.append(operator, Action.FAILURE_DISCARDED, discarded, reason, now);
            return discarded;
        });
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    public record ReplayResult(UUID failureId, boolean accepted, FailureState state, String error) {}
}
