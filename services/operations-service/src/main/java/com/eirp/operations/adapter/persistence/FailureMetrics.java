package com.eirp.operations.adapter.persistence;

import com.eirp.operations.adapter.telemetry.DatabaseGauge;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
class FailureMetrics {

    FailureMetrics(MeterRegistry registry, JdbcFailureStore failures) {
        Gauge.builder("eirp.failures.open", new DatabaseGauge(failures::countOpen), DatabaseGauge::getAsDouble)
                .strongReference(true)
                .description("Failures waiting for a decision")
                .register(registry);
        Gauge.builder(
                        "eirp.replays.oldest.age",
                        new DatabaseGauge(failures::oldestReplayAgeSeconds),
                        DatabaseGauge::getAsDouble)
                .strongReference(true)
                .description("Age of the oldest replay without a known outcome")
                .baseUnit("seconds")
                .register(registry);
    }
}
