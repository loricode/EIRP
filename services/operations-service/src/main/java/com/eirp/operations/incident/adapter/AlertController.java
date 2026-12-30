package com.eirp.operations.incident.adapter;

import com.eirp.operations.incident.application.AlertIntake;
import com.eirp.operations.incident.application.AlertSupervision;
import com.eirp.operations.incident.domain.AlertNotice;
import com.eirp.operations.incident.domain.Severity;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Recibe las notificaciones de Grafana. Un error 5xx hace que las repita; un 4xx, que las descarte: por eso una
 * alerta incompleta se registra con lo que tenga.
 */
@RestController
class AlertController {

    /** Regla siempre activa: que llegue demuestra que las demás también pueden llegar. */
    static final String WATCHDOG = "Watchdog";

    private static final Logger log = LoggerFactory.getLogger(AlertController.class);

    private final AlertIntake intake;
    private final AlertSupervision supervision;
    private final Clock clock;

    AlertController(AlertIntake intake, AlertSupervision supervision, Clock clock) {
        this.intake = intake;
        this.supervision = supervision;
        this.clock = clock;
    }

    @PostMapping("/internal/alerts")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void receive(@RequestBody Notification notification) {
        if (notification.alerts() == null) {
            return;
        }
        for (GrafanaAlert alert : notification.alerts()) {
            boolean active = "firing".equals(alert.status());
            if (WATCHDOG.equals(alert.label("alertname"))) {
                if (active) {
                    supervision.signal();
                }
            } else {
                // Cada una en su transacción. Si una falla se repiten todas, y las ya registradas no cambian.
                intake.register(notice(alert, active));
            }
        }
    }

    private AlertNotice notice(GrafanaAlert alert, boolean active) {
        String name = text(alert.label("alertname"), 200, "unnamed");
        String component = text(alert.label("component"), 100, "unknown");
        if ("unknown".equals(component)) {
            log.warn("Alert {} does not name its component", name);
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        return new AlertNotice(
                text(alert.fingerprint(), 100, name),
                name,
                component,
                severity(alert.label("severity")),
                text(alert.annotations() == null ? null : alert.annotations().get("summary"), 500, null),
                active,
                moment(alert.startsAt(), now),
                active ? null : moment(alert.endsAt(), now));
    }

    private static Severity severity(String value) {
        try {
            return Severity.valueOf(String.valueOf(value).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Severity.WARNING;
        }
    }

    private static String text(String value, int maximum, String missing) {
        if (value == null || value.isBlank()) {
            return missing;
        }
        return value.length() <= maximum ? value : value.substring(0, maximum);
    }

    /** Grafana envía el año 1 cuando no hay fecha. */
    private static Instant moment(Instant value, Instant missing) {
        return value == null || value.getEpochSecond() <= 0 || value.isAfter(missing)
                ? missing
                : value.truncatedTo(ChronoUnit.MICROS);
    }

    record Notification(List<GrafanaAlert> alerts) {}

    record GrafanaAlert(
            String status,
            Map<String, String> labels,
            Map<String, String> annotations,
            Instant startsAt,
            Instant endsAt,
            String fingerprint) {

        String label(String name) {
            return labels == null ? null : labels.get(name);
        }
    }
}
