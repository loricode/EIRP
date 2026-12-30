package com.eirp.operations.incident.application;

import com.eirp.operations.application.FailureStore;
import com.eirp.operations.catalog.application.HealthMonitor;
import com.eirp.operations.catalog.domain.Catalog;
import com.eirp.operations.incident.application.IncidentContext.DependencyHealth;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
class ContextSnapshot {

    private static final Logger log = LoggerFactory.getLogger(ContextSnapshot.class);

    private final Catalog catalog;
    private final HealthMonitor monitor;
    private final FailureStore failures;

    ContextSnapshot(Catalog catalog, HealthMonitor monitor, FailureStore failures) {
        this.catalog = catalog;
        this.monitor = monitor;
        this.failures = failures;
    }

    IncidentContext of(String name) {
        Long openFailures = openFailures();
        return catalog.find(name)
                .map(component -> new IncidentContext(
                        true,
                        component.owner(),
                        component.runbook(),
                        monitor.versionOf(name).orElse(null),
                        component.dependencies().stream()
                                .map(dependency -> new DependencyHealth(
                                        dependency.component(),
                                        dependency.criticality(),
                                        monitor.healthOf(dependency.component()).status()))
                                .toList(),
                        catalog.impactOf(name),
                        openFailures))
                .orElseGet(() -> new IncidentContext(false, null, null, null, List.of(), List.of(), openFailures));
    }

    private Long openFailures() {
        try {
            return failures.countOpen();
        } catch (RuntimeException e) {
            // El incidente importa más que su contexto.
            log.warn("Open failures not available for the incident context: {}", e.getMessage());
            return null;
        }
    }
}
