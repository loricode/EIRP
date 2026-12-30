package com.eirp.operations.incident.application;

import com.eirp.operations.incident.application.IncidentStore.Alert;
import com.eirp.operations.incident.application.IncidentStore.HistoryType;
import com.eirp.operations.incident.domain.AlertNotice;
import com.eirp.operations.incident.domain.Incident;
import com.eirp.operations.incident.domain.IncidentState;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Convierte avisos en incidentes. Recibir dos veces el mismo aviso no cambia nada. */
@Service
public class AlertIntake {

    private static final Logger log = LoggerFactory.getLogger(AlertIntake.class);

    private final IncidentStore incidents;
    private final ContextSnapshot contexts;
    private final Clock clock;

    public AlertIntake(IncidentStore incidents, ContextSnapshot contexts, Clock clock) {
        this.incidents = incidents;
        this.contexts = contexts;
        this.clock = clock;
    }

    @Transactional
    public void register(AlertNotice notice) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (notice.active()) {
            started(notice, now);
        } else {
            ended(notice, now);
        }
    }

    private void started(AlertNotice notice, Instant now) {
        Incident incident = findOrOpen(notice, now);
        Optional<Alert> known = alert(incident, notice.fingerprint());
        incidents.saveActive(incident.id(), notice, now);
        if (known.filter(Alert::active).isPresent()) {
            return; // Solo confirma que sigue activa.
        }
        if (incident.state() == IncidentState.RECOVERED) {
            incidents.addHistory(incident.id(), HistoryType.RELAPSED, null, null, now);
        }
        incidents.update(incident.alerted(notice.severity(), notice.startedAt(), now));
        incidents.addHistory(incident.id(), HistoryType.ALERT_STARTED, null, describe(notice), now);
    }

    private Incident findOrOpen(AlertNotice notice, Instant now) {
        return incidents.lockUnclosed(notice.component()).orElseGet(() -> {
            Incident opened = Incident.open(notice.component(), notice.severity(), notice.startedAt(), now);
            if (incidents.insertIfNoneUnclosed(opened, contexts.of(notice.component()))) {
                incidents.addHistory(opened.id(), HistoryType.OPENED, null, null, now);
                log.warn("Incident {} opened on {}: {}", opened.id(), notice.component(), notice.name());
                return opened;
            }
            // Otra alerta lo abrió a la vez.
            return incidents.lockUnclosed(notice.component()).orElseThrow();
        });
    }

    private void ended(AlertNotice notice, Instant now) {
        incidents.lockUnclosed(notice.component()).ifPresent(incident -> {
            List<Alert> alerts = incidents.alerts(incident.id());
            List<Alert> active = alerts.stream().filter(Alert::active).toList();
            if (active.stream().noneMatch(alert -> alert.fingerprint().equals(notice.fingerprint()))) {
                return;
            }
            incidents.endAlert(incident.id(), notice.fingerprint(), notice.endedAt());
            incidents.addHistory(incident.id(), HistoryType.ALERT_ENDED, null, describe(notice), now);
            if (active.size() == 1) {
                // La última en llegar no tiene por qué ser la última en terminar.
                Instant recoveredAt = alerts.stream()
                        .map(Alert::endedAt)
                        .filter(Objects::nonNull)
                        .reduce(notice.endedAt(), (one, other) -> one.isAfter(other) ? one : other);
                incidents.update(incident.recover(recoveredAt, now));
                incidents.addHistory(incident.id(), HistoryType.RECOVERED, null, null, now);
                log.info("Incident {} on {} recovered", incident.id(), incident.component());
            }
        });
    }

    private Optional<Alert> alert(Incident incident, String fingerprint) {
        return incidents.alerts(incident.id()).stream()
                .filter(alert -> alert.fingerprint().equals(fingerprint))
                .findFirst();
    }

    private static String describe(AlertNotice notice) {
        return notice.summary() == null ? notice.name() : notice.name() + ": " + notice.summary();
    }
}
