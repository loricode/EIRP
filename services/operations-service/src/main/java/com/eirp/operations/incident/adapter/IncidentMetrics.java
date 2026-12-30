package com.eirp.operations.incident.adapter;

import com.eirp.operations.adapter.telemetry.DatabaseGauge;
import com.eirp.operations.incident.application.IncidentStore;
import com.eirp.operations.incident.domain.Severity;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Component;

@Component
class IncidentMetrics {

    IncidentMetrics(MeterRegistry registry, IncidentStore incidents) {
        for (Severity severity : Severity.values()) {
            Gauge.builder(
                            "eirp.incidents.unclosed",
                            new DatabaseGauge(() -> incidents.countUnclosed(severity)),
                            DatabaseGauge::getAsDouble)
                    .strongReference(true)
                    .tag("severity", severity.name().toLowerCase(Locale.ROOT))
                    .description("Incidents not closed yet")
                    .register(registry);
        }
    }
}
