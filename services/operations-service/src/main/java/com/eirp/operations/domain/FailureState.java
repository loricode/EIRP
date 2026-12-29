package com.eirp.operations.domain;

public enum FailureState {
    OPEN,
    REPLAY_REQUESTED,
    REPLAYING,
    RESOLVED,
    DISCARDED;

    public boolean replayInProgress() {
        return this == REPLAY_REQUESTED || this == REPLAYING;
    }
}
