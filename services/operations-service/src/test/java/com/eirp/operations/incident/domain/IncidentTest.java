package com.eirp.operations.incident.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eirp.operations.incident.domain.Incident.Assignee;
import com.eirp.operations.incident.domain.Incident.IllegalTransitionException;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class IncidentTest {

    private static final Instant START = Instant.parse("2026-12-29T10:00:00Z");
    private static final Assignee OLGA = new Assignee("1", "olga");

    private final Incident open = Incident.open("orders", Severity.WARNING, START, START.plusSeconds(60));

    @Test
    void goesFromOpenToClosed() {
        Incident closed = open.acknowledge(OLGA, at(1)).recover(at(2), at(3)).close("disk full", at(4));

        assertThat(closed.state()).isEqualTo(IncidentState.CLOSED);
        assertThat(closed.assignee()).isEqualTo(OLGA);
        assertThat(closed.cause()).isEqualTo("disk full");
        assertThat(closed.recoveredAt()).as("cuando terminó, no cuando se supo").isEqualTo(at(2));
    }

    @Test
    void aRelapseReturnsToWhereItWas() {
        Incident unattended = open.recover(at(1), at(1)).alerted(Severity.WARNING, at(2), at(2));
        Incident attended = open.acknowledge(OLGA, at(1)).recover(at(2), at(2)).alerted(Severity.WARNING, at(3), at(3));

        assertThat(unattended.state()).isEqualTo(IncidentState.OPEN);
        assertThat(attended.state()).isEqualTo(IncidentState.ACKNOWLEDGED);
        assertThat(attended.assignee()).isEqualTo(OLGA);
        assertThat(attended.relapses()).isEqualTo(1);
        assertThat(attended.recoveredAt()).isNull();
    }

    @Test
    void keepsTheHighestSeverityAndTheEarliestStart() {
        Incident incident = open.alerted(Severity.CRITICAL, START.minusSeconds(30), at(1))
                .alerted(Severity.WARNING, at(1), at(2));

        assertThat(incident.severity()).isEqualTo(Severity.CRITICAL);
        assertThat(incident.startedAt()).isEqualTo(START.minusSeconds(30));
        assertThat(incident.relapses()).isZero();
    }

    @Test
    void rejectsAnyOtherChange() {
        Map<IncidentState, Incident> each = new EnumMap<>(IncidentState.class);
        each.put(IncidentState.OPEN, open);
        each.put(IncidentState.ACKNOWLEDGED, open.acknowledge(OLGA, at(1)));
        each.put(IncidentState.RECOVERED, open.recover(at(1), at(1)));
        each.put(IncidentState.CLOSED, open.recover(at(1), at(1)).close("x", at(2)));

        each.forEach((state, incident) -> {
            check(state, List.of(IncidentState.OPEN), () -> incident.acknowledge(OLGA, at(3)));
            check(state, List.of(IncidentState.OPEN, IncidentState.ACKNOWLEDGED), () -> incident.recover(at(3), at(3)));
            check(state, List.of(IncidentState.RECOVERED), () -> incident.close("x", at(3)));
        });
    }

    private static void check(IncidentState state, List<IncidentState> allowed, Runnable change) {
        if (allowed.contains(state)) {
            change.run();
        } else {
            assertThatThrownBy(change::run).isInstanceOfSatisfying(IllegalTransitionException.class,
                    e -> assertThat(e.state()).isEqualTo(state));
        }
    }

    private static Instant at(int minutes) {
        return START.plusSeconds(60L * minutes);
    }
}
