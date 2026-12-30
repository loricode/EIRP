package com.eirp.operations.incident.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class AlertChannelTest {

    private static final Instant START = Instant.parse("2026-12-29T10:00:00Z");

    private final AlertChannel channel = new AlertChannel(Duration.ofMinutes(3), START);

    @Test
    void isNotLostRightAfterStarting() {
        assertThat(channel.isLost(at(179))).isFalse();
        assertThat(channel.isWorking(at(179))).as("tampoco se sabe si funciona").isFalse();
        assertThat(channel.isLost(at(180))).isTrue();
    }

    @Test
    void silenceMeansNothingUntilTheSignalHasBeenSteady() {
        channel.signal(at(10));
        channel.signal(at(100));
        assertThat(channel.silenceMeansRecovery(at(189))).isFalse();
        assertThat(channel.silenceMeansRecovery(at(190))).isTrue();
    }

    @Test
    void anInterruptionStartsTheCountAgain() {
        channel.signal(at(0));
        channel.signal(at(100));
        assertThat(channel.isLost(at(280))).isTrue();
        assertThat(channel.silenceMeansRecovery(at(280))).isFalse();

        channel.signal(at(600));
        channel.signal(at(700));
        assertThat(channel.isLost(at(700))).isFalse();
        assertThat(channel.silenceMeansRecovery(at(779))).isFalse();
        assertThat(channel.silenceMeansRecovery(at(780))).isTrue();
    }

    private static Instant at(int seconds) {
        return START.plusSeconds(seconds);
    }
}
