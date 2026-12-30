package com.eirp.operations.adapter.persistence;

import static com.eirp.operations.adapter.persistence.JdbcFailureStore.instant;
import static com.eirp.operations.adapter.persistence.JdbcFailureStore.utc;

import com.eirp.operations.application.FailureStore.Page;
import com.eirp.operations.change.Change;
import com.eirp.operations.incident.application.IncidentContext;
import com.eirp.operations.incident.application.IncidentStore;
import com.eirp.operations.incident.domain.AlertNotice;
import com.eirp.operations.incident.domain.Incident;
import com.eirp.operations.incident.domain.Incident.Assignee;
import com.eirp.operations.incident.domain.IncidentState;
import com.eirp.operations.incident.domain.Severity;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcIncidentStore implements IncidentStore {

    private static final String COLUMNS = """
            incident_id, component, state, severity, started_at, detected_at, assignee_id, assignee_name, \
            acknowledged_at, recovered_at, closed_at, cause, relapses, updated_at""";
    /** La misma expresión del índice único: así Oracle lo usa. */
    private static final String UNCLOSED = "CASE WHEN state <> 'CLOSED' THEN component END";
    private static final String ALERT_COLUMNS = "fingerprint, name, severity, summary, started_at, last_seen_at, ended_at";

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    JdbcIncidentStore(JdbcClient jdbc, JsonMapper json, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.json = json;
        this.events = events;
    }

    @Override
    public boolean insertIfNoneUnclosed(Incident incident, IncidentContext context) {
        try {
            jdbc.sql("""
                    INSERT INTO incident (incident_id, component, state, severity, started_at, detected_at, relapses,
                        context, updated_at)
                    VALUES (:id, :component, :state, :severity, :startedAt, :detectedAt, 0, :context, :detectedAt)
                    """)
                    .param("id", incident.id().toString())
                    .param("component", incident.component())
                    .param("state", incident.state().name())
                    .param("severity", incident.severity().name())
                    .param("startedAt", utc(incident.startedAt()))
                    .param("detectedAt", utc(incident.detectedAt()))
                    .param("context", json.writeValueAsString(context))
                    .update();
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public Optional<Incident> lockUnclosed(String component) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM incident WHERE " + UNCLOSED + " = :component FOR UPDATE WAIT 3")
                .param("component", component)
                .query(JdbcIncidentStore::toIncident)
                .optional();
    }

    @Override
    public Optional<Incident> lockById(UUID incidentId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM incident WHERE incident_id = :id FOR UPDATE WAIT 3")
                .param("id", incidentId.toString())
                .query(JdbcIncidentStore::toIncident)
                .optional();
    }

    @Override
    public void update(Incident incident) {
        Assignee assignee = incident.assignee();
        jdbc.sql("""
                UPDATE incident SET state = :state, severity = :severity, started_at = :startedAt,
                    assignee_id = :assigneeId, assignee_name = :assigneeName, acknowledged_at = :acknowledgedAt,
                    recovered_at = :recoveredAt, closed_at = :closedAt, cause = :cause, relapses = :relapses,
                    updated_at = :updatedAt
                WHERE incident_id = :id
                """)
                .param("state", incident.state().name())
                .param("severity", incident.severity().name())
                .param("startedAt", utc(incident.startedAt()))
                .param("assigneeId", assignee == null ? null : assignee.id(), Types.VARCHAR)
                .param("assigneeName", assignee == null ? null : assignee.name(), Types.VARCHAR)
                .param("acknowledgedAt", nullableUtc(incident.acknowledgedAt()), Types.TIMESTAMP)
                .param("recoveredAt", nullableUtc(incident.recoveredAt()), Types.TIMESTAMP)
                .param("closedAt", nullableUtc(incident.closedAt()), Types.TIMESTAMP)
                .param("cause", incident.cause(), Types.VARCHAR)
                .param("relapses", incident.relapses())
                .param("updatedAt", utc(incident.updatedAt()))
                .param("id", incident.id().toString())
                .update();
    }

    @Override
    public List<Alert> alerts(UUID incidentId) {
        return jdbc.sql("SELECT " + ALERT_COLUMNS + " FROM incident_alert WHERE incident_id = :id"
                        + " ORDER BY started_at, fingerprint")
                .param("id", incidentId.toString())
                .query(JdbcIncidentStore::toAlert)
                .list();
    }

    @Override
    public void saveActive(UUID incidentId, AlertNotice notice, Instant now) {
        // Si ya estaba activa conserva su primera hora de inicio.
        int updated = jdbc.sql("""
                UPDATE incident_alert SET severity = :severity, summary = :summary, last_seen_at = :now,
                    started_at = CASE WHEN ended_at IS NULL THEN LEAST(started_at, :startedAt) ELSE :startedAt END,
                    ended_at = NULL
                WHERE incident_id = :id AND fingerprint = :fingerprint
                """)
                .param("severity", notice.severity().name())
                .param("summary", notice.summary(), Types.VARCHAR)
                .param("now", utc(now))
                .param("startedAt", utc(notice.startedAt()))
                .param("id", incidentId.toString())
                .param("fingerprint", notice.fingerprint())
                .update();
        if (updated > 0) {
            return;
        }
        // Sin carrera posible: la fila del incidente está bloqueada.
        jdbc.sql("""
                INSERT INTO incident_alert (incident_id, fingerprint, name, severity, summary, started_at, last_seen_at)
                VALUES (:id, :fingerprint, :name, :severity, :summary, :startedAt, :now)
                """)
                .param("id", incidentId.toString())
                .param("fingerprint", notice.fingerprint())
                .param("name", notice.name())
                .param("severity", notice.severity().name())
                .param("summary", notice.summary(), Types.VARCHAR)
                .param("startedAt", utc(notice.startedAt()))
                .param("now", utc(now))
                .update();
    }

    @Override
    public void endAlert(UUID incidentId, String fingerprint, Instant endedAt) {
        jdbc.sql("UPDATE incident_alert SET ended_at = :endedAt WHERE incident_id = :id AND fingerprint = :fingerprint")
                .param("endedAt", utc(endedAt))
                .param("id", incidentId.toString())
                .param("fingerprint", fingerprint)
                .update();
    }

    @Override
    public void addHistory(UUID incidentId, HistoryType type, String actorName, String detail, Instant now) {
        jdbc.sql("""
                INSERT INTO incident_history (incident_id, occurred_at, type, actor_name, detail)
                VALUES (:id, :now, :type, :actorName, :detail)
                """)
                .param("id", incidentId.toString())
                .param("now", utc(now))
                .param("type", type.name())
                .param("actorName", actorName, Types.VARCHAR)
                .param("detail", detail, Types.VARCHAR)
                .update();
        // Todo cambio visible deja una entrada en el historial. Que una alerta se repita no lo es.
        events.publishEvent(new Change(Change.Type.INCIDENT, incidentId.toString()));
    }

    @Override
    public List<ActiveAlert> findSilent(Instant limit) {
        return jdbc.sql("SELECT i.component, " + ALERT_COLUMNS.replaceAll("(\\w+)", "a.$1")
                        + " FROM incident i JOIN incident_alert a ON a.incident_id = i.incident_id"
                        + " WHERE i.state IN ('OPEN', 'ACKNOWLEDGED') AND a.ended_at IS NULL AND a.last_seen_at <= :limit")
                .param("limit", utc(limit))
                .query((rs, row) -> new ActiveAlert(rs.getString("component"), toAlert(rs, row)))
                .list();
    }

    @Override
    public List<UUID> findUnattended(Instant limit) {
        return jdbc.sql("""
                SELECT incident_id FROM incident
                WHERE state = 'RECOVERED' AND assignee_id IS NULL AND updated_at <= :limit
                """)
                .param("limit", utc(limit))
                .query((rs, row) -> UUID.fromString(rs.getString("incident_id")))
                .list();
    }

    @Override
    public Page<Incident> list(IncidentState state, String component, Long before, int limit) {
        Map<String, String> filters = new LinkedHashMap<>();
        filters.put("state", state == null ? null : state.name());
        filters.put("component", component);
        return Pages.query(
                jdbc,
                "SELECT " + COLUMNS + ", sequence_no FROM incident",
                "sequence_no",
                filters,
                before,
                limit,
                JdbcIncidentStore::toIncident);
    }

    @Override
    public Optional<IncidentDetail> findDetail(UUID incidentId) {
        List<HistoryEntry> history = jdbc.sql("""
                SELECT occurred_at, type, actor_name, detail FROM incident_history
                WHERE incident_id = :id ORDER BY entry_id
                """)
                .param("id", incidentId.toString())
                .query((rs, row) -> new HistoryEntry(
                        instant(rs, "occurred_at"),
                        HistoryType.valueOf(rs.getString("type")),
                        rs.getString("actor_name"),
                        rs.getString("detail")))
                .list();
        List<Alert> alerts = alerts(incidentId);
        return jdbc.sql("SELECT " + COLUMNS + ", context FROM incident WHERE incident_id = :id")
                .param("id", incidentId.toString())
                .query((rs, row) -> new IncidentDetail(toIncident(rs, row), toContext(rs), alerts, history))
                .optional();
    }

    @Override
    public List<Incident> findUnclosed(Collection<String> components) {
        if (components.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT " + COLUMNS + " FROM incident WHERE " + UNCLOSED + " IN (:components) ORDER BY started_at")
                .param("components", components)
                .query(JdbcIncidentStore::toIncident)
                .list();
    }

    @Override
    public long countUnclosed(Severity severity) {
        return jdbc.sql("SELECT COUNT(*) FROM incident WHERE state <> 'CLOSED' AND severity = :severity")
                .param("severity", severity.name())
                .query(Long.class)
                .single();
    }

    private IncidentContext toContext(ResultSet rs) throws SQLException {
        String context = rs.getString("context");
        return context == null ? null : json.readValue(context, IncidentContext.class);
    }

    private static Incident toIncident(ResultSet rs, int row) throws SQLException {
        String assigneeId = rs.getString("assignee_id");
        return new Incident(
                UUID.fromString(rs.getString("incident_id")),
                rs.getString("component"),
                IncidentState.valueOf(rs.getString("state")),
                Severity.valueOf(rs.getString("severity")),
                instant(rs, "started_at"),
                instant(rs, "detected_at"),
                assigneeId == null ? null : new Assignee(assigneeId, rs.getString("assignee_name")),
                instant(rs, "acknowledged_at"),
                instant(rs, "recovered_at"),
                instant(rs, "closed_at"),
                rs.getString("cause"),
                rs.getInt("relapses"),
                instant(rs, "updated_at"));
    }

    private static Alert toAlert(ResultSet rs, int row) throws SQLException {
        return new Alert(
                rs.getString("fingerprint"),
                rs.getString("name"),
                Severity.valueOf(rs.getString("severity")),
                rs.getString("summary"),
                instant(rs, "started_at"),
                instant(rs, "last_seen_at"),
                instant(rs, "ended_at"));
    }

    private static LocalDateTime nullableUtc(Instant instant) {
        return instant == null ? null : utc(instant);
    }
}
