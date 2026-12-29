package com.eirp.operations.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eirp.operations.domain.Failure.IllegalTransitionException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FailureTest {

    private static final Instant T0 = Instant.parse("2026-12-29T10:00:00Z");
    private static final Instant T1 = T0.plusSeconds(60);

    @Test
    void followsAReplayUntilItIsResolved() {
        Failure open = Failure.open(deadLetter(0, "timeout"), T0);

        Failure requested = open.requestReplay(T1);
        Failure resolved = requested.published(T1).resolve("PROCESSED", T1);

        assertThat(open.state()).isEqualTo(FailureState.OPEN);
        assertThat(requested.replay()).isEqualTo(1);
        assertThat(resolved.state()).isEqualTo(FailureState.RESOLVED);
        assertThat(resolved.outcome()).isEqualTo("PROCESSED");
        assertThat(resolved.failedAt()).isEqualTo(T0);
    }

    @Test
    void reopensOnlyForTheReplayInProgress() {
        Failure replaying = Failure.open(deadLetter(0, "first"), T0).requestReplay(T1).published(T1);

        assertThat(replaying.isReopenedBy(deadLetter(0, "late copy"))).isFalse();
        Failure reopened = replaying.reopen(deadLetter(1, "second"), T1);

        assertThat(reopened.state()).isEqualTo(FailureState.OPEN);
        assertThat(reopened.reason()).isEqualTo("second");
        assertThat(reopened.id()).isEqualTo(replaying.id());
        assertThat(reopened.isReopenedBy(deadLetter(1, "copy"))).isFalse();
        assertThat(reopened.requestReplay(T1).replay()).isEqualTo(2);
    }

    @Test
    void reopensWhenTheReplayFailedBeforeItsPublicationWasStored() {
        Failure requested = Failure.open(deadLetter(0, "first"), T0).requestReplay(T1);

        assertThat(requested.reopen(deadLetter(1, "second"), T1).state()).isEqualTo(FailureState.OPEN);
    }

    @ParameterizedTest
    @EnumSource(value = FailureState.class, names = "OPEN", mode = EnumSource.Mode.EXCLUDE)
    void acceptsDecisionsOnlyWhileOpen(FailureState state) {
        Failure failure = new Failure(UUID.randomUUID(), null, "c", state, 1, 4, "r", null, T0, T0);

        assertThatThrownBy(() -> failure.requestReplay(T1)).isInstanceOf(IllegalTransitionException.class);
        assertThatThrownBy(() -> failure.discard(T1)).isInstanceOf(IllegalTransitionException.class);
    }

    private static DeadLetter deadLetter(int replay, String reason) {
        return new DeadLetter("key", UUID.randomUUID(), "m", "c", "application/json", new byte[0], replay, 4, reason);
    }
}
