package com.eirp.orders.adapter.persistence;

import com.eirp.orders.adapter.telemetry.DatabaseGauge;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
class OutboxMetrics {

    OutboxMetrics(MeterRegistry registry, JdbcEventOutbox outbox) {
        Gauge.builder("eirp.outbox.pending", new DatabaseGauge(outbox::countPending), DatabaseGauge::getAsDouble)
                .strongReference(true)
                .description("Events waiting to be published")
                .register(registry);
        Gauge.builder(
                        "eirp.outbox.oldest.age",
                        new DatabaseGauge(outbox::oldestPendingAgeSeconds),
                        DatabaseGauge::getAsDouble)
                .strongReference(true)
                .description("Age of the oldest event waiting to be published")
                .baseUnit("seconds")
                .register(registry);
    }
}
