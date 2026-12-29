package com.eirp.orders.adapter.persistence;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
class OutboxMetrics {

    OutboxMetrics(MeterRegistry registry, JdbcEventOutbox outbox) {
        Gauge.builder("eirp.outbox.pending", outbox, JdbcEventOutbox::countPending)
                .description("Events waiting to be published")
                .register(registry);
        Gauge.builder("eirp.outbox.oldest.age", outbox, JdbcEventOutbox::oldestPendingAgeSeconds)
                .description("Age of the oldest event waiting to be published")
                .baseUnit("seconds")
                .register(registry);
    }
}
