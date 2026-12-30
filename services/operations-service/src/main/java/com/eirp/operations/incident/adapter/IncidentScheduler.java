package com.eirp.operations.incident.adapter;

import com.eirp.operations.adapter.Backoff;
import com.eirp.operations.incident.application.AlertSupervision;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnBooleanProperty(name = "eirp.incidents.enabled", matchIfMissing = true)
class IncidentScheduler {

    private final AlertSupervision supervision;
    private final Backoff backoff = new Backoff();

    IncidentScheduler(AlertSupervision supervision) {
        this.supervision = supervision;
    }

    @Scheduled(fixedDelayString = "${eirp.incidents.check-interval}")
    void check() {
        backoff.run("Incidents not reviewed", supervision::check);
    }
}
