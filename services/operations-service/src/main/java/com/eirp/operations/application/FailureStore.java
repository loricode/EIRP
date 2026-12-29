package com.eirp.operations.application;

import com.eirp.operations.domain.DeadLetter;
import com.eirp.operations.domain.Failure;
import com.eirp.operations.domain.FailureState;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface FailureStore {

    /** Devuelve falso si ya existe un fallo para ese evento. */
    boolean insertIfAbsent(DeadLetter message, Failure failure);

    Optional<Failure> lockByKey(String key);

    Optional<Failure> lockById(UUID failureId);

    void update(Failure failure);

    void addReplay(Failure failure, Operator operator, String reason);

    void markReplayPublished(Failure failure);

    void finishReplay(Failure failure, String outcome);

    /** Reserva reprocesos pendientes de publicar, saltando los que ya tiene otra instancia. */
    List<PendingReplay> lockPendingReplays(int limit);

    /** Reprocesos publicados de los que aún no se conoce el resultado; primero los consultados hace más tiempo. */
    List<Failure> findReplaying(int limit);

    void markChecked(UUID failureId, Instant now);

    Page<Failure> list(FailureState state, Long before, int limit);

    Optional<FailureDetail> findDetail(UUID failureId);

    record PendingReplay(Failure failure, String messageId, String contentType, byte[] payload) {}

    record ReplayEntry(
            int number,
            String requestedBy,
            String reason,
            Instant requestedAt,
            Instant publishedAt,
            Instant finishedAt,
            String outcome) {}

    record FailureDetail(Failure failure, byte[] payload, List<ReplayEntry> replays) {}

    /** {@code next} es nulo en la última página. */
    record Page<T>(List<T> items, Long next) {}
}
