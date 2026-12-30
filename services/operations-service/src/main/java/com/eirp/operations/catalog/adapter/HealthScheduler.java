package com.eirp.operations.catalog.adapter;

import com.eirp.operations.catalog.application.HealthMonitor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty(name = "eirp.catalog.enabled", matchIfMissing = true)
class HealthScheduler {

    private final HealthMonitor monitor;

    HealthScheduler(HealthMonitor monitor) {
        this.monitor = monitor;
    }

    @Scheduled(fixedRateString = "${eirp.catalog.health-interval}")
    void health() {
        monitor.checkHealth();
    }

    @Scheduled(fixedDelayString = "${eirp.catalog.version-interval}")
    void versions() {
        monitor.refreshVersions();
    }
}
