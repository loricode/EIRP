package com.eirp.operations.adapter.persistence;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
class FailureMetrics {

    FailureMetrics(MeterRegistry registry, JdbcFailureStore failures) {
        Gauge.builder("eirp.failures.open", failures, JdbcFailureStore::countOpen)
                .description("Failures waiting for a decision")
                .register(registry);
        Gauge.builder("eirp.replays.oldest.age", failures, JdbcFailureStore::oldestReplayAgeSeconds)
                .description("Age of the oldest replay without a known outcome")
                .baseUnit("seconds")
                .register(registry);
    }
}
