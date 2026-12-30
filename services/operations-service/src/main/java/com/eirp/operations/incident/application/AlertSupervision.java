package com.eirp.operations.incident.application;

import com.eirp.operations.incident.application.IncidentStore.ActiveAlert;
import com.eirp.operations.incident.application.IncidentStore.HistoryType;
import com.eirp.operations.incident.domain.AlertChannel;
import com.eirp.operations.incident.domain.AlertNotice;
import com.eirp.operations.incident.domain.Incident;
import com.eirp.operations.incident.domain.IncidentState;
import com.eirp.operations.incident.domain.Severity;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Lo que ningún aviso cuenta: que un problema terminó sin que llegara su final, que las alertas han dejado de
 * llegar, o que nadie atendió un incidente ya recuperado.
 */
@Service
public class AlertSupervision {

    private static final String CHANNEL_COMPONENT = "observability";
    private static final String CHANNEL_ALERT = "AlertsNotArriving";

    private final IncidentStore incidents;
    private final AlertIntake intake;
    private final TransactionOperations transaction;
    private final Clock clock;
    private final Duration silence;
    private final Duration unattended;
    private final AlertChannel channel;

    public AlertSupervision(
            IncidentStore incidents,
            AlertIntake intake,
            TransactionOperations transaction,
            Clock clock,
            @Value("${eirp.incidents.silence}") Duration silence,
            @Value("${eirp.incidents.close-unattended-after}") Duration unattended) {
        this.incidents = incidents;
        this.intake = intake;
        this.transaction = transaction;
        this.clock = clock;
        this.silence = silence;
        this.unattended = unattended;
        this.channel = new AlertChannel(silence, clock.instant());
    }

    /** Llegó la señal de vigilancia. */
    public void signal() {
        channel.signal(clock.instant());
    }

    public void check() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (channel.isLost(now)) {
            intake.register(channelAlert(true, now));
        } else if (channel.isWorking(now)) {
            intake.register(channelAlert(false, now));
        }
        if (channel.silenceMeansRecovery(now)) {
            for (ActiveAlert silent : incidents.findSilent(now.minus(silence))) {
                if (!silent.alert().fingerprint().equals(CHANNEL_ALERT)) {
                    end(silent);
                }
            }
        }
        for (UUID incident : incidents.findUnattended(now.minus(unattended))) {
            closeUnattended(incident, now);
        }
    }

    private void end(ActiveAlert silent) {
        var alert = silent.alert();
        // Terminó en algún momento desde entonces: es lo último que se sabe con certeza.
        intake.register(new AlertNotice(
                alert.fingerprint(), alert.name(), silent.component(), alert.severity(),
                "not repeated since " + alert.lastSeenAt().truncatedTo(ChronoUnit.SECONDS),
                false, alert.startedAt(), alert.lastSeenAt()));
    }

    private AlertNotice channelAlert(boolean active, Instant now) {
        return new AlertNotice(
                CHANNEL_ALERT, CHANNEL_ALERT, CHANNEL_COMPONENT, Severity.CRITICAL,
                active ? "No signal from the alerting system. Other problems may go unnoticed" : null,
                active, channel.lastSignal().truncatedTo(ChronoUnit.MICROS), active ? null : now);
    }

    private void closeUnattended(UUID incidentId, Instant now) {
        transaction.executeWithoutResult(status -> {
            Incident incident = incidents.lockById(incidentId).orElseThrow();
            if (incident.state() != IncidentState.RECOVERED || incident.assignee() != null) {
                return; // Cambió desde que se buscó.
            }
            incidents.update(incident.close(null, now));
            incidents.addHistory(
                    incidentId, HistoryType.CLOSED, null, "Nobody took charge: no cause was recorded", now);
        });
    }
}
