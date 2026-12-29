package com.eirp.operations.domain;

import java.time.Instant;
import java.util.UUID;

/** Evento fallido y su ciclo de vida. Cada operación devuelve el estado siguiente o rechaza el cambio. */
public record Failure(
        UUID id,
        UUID eventId,
        String correlationId,
        FailureState state,
        int replay,
        int attempts,
        String reason,
        String outcome,
        Instant failedAt,
        Instant updatedAt) {

    public static Failure open(DeadLetter message, Instant now) {
        return new Failure(
                UUID.randomUUID(),
                message.eventId(),
                message.correlationId(),
                FailureState.OPEN,
                message.replay(),
                message.attempts(),
                message.reason(),
                null,
                now,
                now);
    }

    /** Falso si el mensaje es una copia de un fallo ya conocido. */
    public boolean isReopenedBy(DeadLetter message) {
        return state.replayInProgress() && message.replay() == replay;
    }

    public Failure reopen(DeadLetter message, Instant now) {
        if (!isReopenedBy(message)) {
            throw new IllegalTransitionException(state, "reopened");
        }
        return new Failure(
                id, eventId, correlationId, FailureState.OPEN, replay,
                message.attempts(), message.reason(), null, failedAt, now);
    }

    public Failure requestReplay(Instant now) {
        require(state == FailureState.OPEN, "replayed");
        return with(FailureState.REPLAY_REQUESTED, replay + 1, null, now);
    }

    public Failure published(Instant now) {
        require(state == FailureState.REPLAY_REQUESTED, "published");
        return with(FailureState.REPLAYING, replay, null, now);
    }

    public Failure resolve(String result, Instant now) {
        require(state == FailureState.REPLAYING, "resolved");
        return with(FailureState.RESOLVED, replay, result, now);
    }

    public Failure discard(Instant now) {
        require(state == FailureState.OPEN, "discarded");
        return with(FailureState.DISCARDED, replay, null, now);
    }

    private void require(boolean allowed, String action) {
        if (!allowed) {
            throw new IllegalTransitionException(state, action);
        }
    }

    private Failure with(FailureState newState, int newReplay, String newOutcome, Instant now) {
        return new Failure(
                id, eventId, correlationId, newState, newReplay, attempts, reason, newOutcome, failedAt, now);
    }

    public static class IllegalTransitionException extends RuntimeException {
        public IllegalTransitionException(FailureState state, String action) {
            super("A failure in state " + state + " cannot be " + action);
        }
    }
}
