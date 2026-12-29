package com.eirp.operations.application;

import com.eirp.operations.application.FailureStore.Page;
import com.eirp.operations.domain.Failure;
import java.time.Instant;
import java.util.UUID;

/** Solo admite añadir y consultar. */
public interface AuditLog {

    void append(Operator operator, Action action, Failure failure, String reason, Instant now);

    Page<Entry> list(UUID failureId, Long before, int limit);

    enum Action {
        REPLAY_REQUESTED,
        FAILURE_DISCARDED
    }

    record Entry(
            long id,
            Instant occurredAt,
            String operatorId,
            String operatorName,
            Action action,
            UUID failureId,
            UUID eventId,
            String reason) {}
}
