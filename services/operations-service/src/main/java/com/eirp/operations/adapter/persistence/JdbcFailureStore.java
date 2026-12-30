package com.eirp.operations.adapter.persistence;

import com.eirp.operations.adapter.telemetry.Traces;
import com.eirp.operations.application.FailureStore;
import com.eirp.operations.application.Operator;
import com.eirp.operations.change.Change;
import com.eirp.operations.domain.DeadLetter;
import com.eirp.operations.domain.Failure;
import com.eirp.operations.domain.FailureState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcFailureStore implements FailureStore {

    private static final String COLUMNS = """
            failure_id, event_id, correlation_id, state, replay_number, attempts, reason, outcome, \
            failed_at, updated_at""";

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Traces traces;
    private final ApplicationEventPublisher events;

    JdbcFailureStore(JdbcClient jdbc, Clock clock, Traces traces, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.traces = traces;
        this.events = events;
    }

    @Override
    public boolean insertIfAbsent(DeadLetter message, Failure failure) {
        try {
            jdbc.sql("""
                    INSERT INTO failed_event (failure_id, event_key, event_id, message_id, correlation_id,
                        content_type, payload, state, replay_number, attempts, reason, failed_at, updated_at,
                        trace_context)
                    VALUES (:id, :key, :eventId, :messageId, :correlationId,
                        :contentType, :payload, :state, :replay, :attempts, :reason, :now, :now, :traceContext)
                    """)
                    .param("id", failure.id().toString())
                    .param("key", message.key())
                    .param("eventId", text(message.eventId()), Types.VARCHAR)
                    .param("messageId", message.messageId(), Types.VARCHAR)
                    .param("correlationId", message.correlationId(), Types.VARCHAR)
                    .param("contentType", message.contentType(), Types.VARCHAR)
                    .param("payload", message.payload())
                    .param("state", failure.state().name())
                    .param("replay", failure.replay())
                    .param("attempts", failure.attempts())
                    .param("reason", failure.reason())
                    .param("now", utc(failure.failedAt()))
                    .param("traceContext", traces.receivedContext(), Types.VARCHAR)
                    .update();
            changed(failure);
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public Optional<Failure> lockByKey(String key) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM failed_event WHERE event_key = :key FOR UPDATE WAIT 3")
                .param("key", key)
                .query(JdbcFailureStore::toFailure)
                .optional();
    }

    @Override
    public Optional<Failure> lockById(UUID failureId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM failed_event WHERE failure_id = :id FOR UPDATE WAIT 3")
                .param("id", failureId.toString())
                .query(JdbcFailureStore::toFailure)
                .optional();
    }

    @Override
    public void update(Failure failure) {
        // Solo vuelve a OPEN cuando llega un fallo nuevo: es el único cambio que trae otra traza.
        boolean failedAgain = failure.state() == FailureState.OPEN;
        jdbc.sql("""
                UPDATE failed_event SET state = :state, replay_number = :replay, attempts = :attempts,
                    reason = :reason, outcome = :outcome, updated_at = :updatedAt, checked_at = NULL,
                    trace_context = CASE WHEN :failedAgain = 1 THEN :traceContext ELSE trace_context END
                WHERE failure_id = :id
                """)
                .param("state", failure.state().name())
                .param("replay", failure.replay())
                .param("attempts", failure.attempts())
                .param("reason", failure.reason())
                .param("outcome", failure.outcome(), Types.VARCHAR)
                .param("updatedAt", utc(failure.updatedAt()))
                .param("failedAgain", failedAgain ? 1 : 0)
                .param("traceContext", failedAgain ? traces.receivedContext() : null, Types.VARCHAR)
                .param("id", failure.id().toString())
                .update();
        changed(failure);
    }

    private void changed(Failure failure) {
        events.publishEvent(new Change(Change.Type.FAILURE, failure.id().toString()));
    }

    @Override
    public void addReplay(Failure failure, Operator operator, String reason) {
        jdbc.sql("""
                INSERT INTO replay (failure_id, replay_number, requested_by, reason, requested_at, trace_context)
                VALUES (:id, :replay, :requestedBy, :reason, :now, :traceContext)
                """)
                .param("id", failure.id().toString())
                .param("replay", failure.replay())
                .param("requestedBy", operator.name())
                .param("reason", reason)
                .param("now", utc(failure.updatedAt()))
                .param("traceContext", traces.currentContext(), Types.VARCHAR)
                .update();
    }

    @Override
    public void markReplayPublished(Failure failure) {
        jdbc.sql("UPDATE replay SET published_at = :now WHERE failure_id = :id AND replay_number = :replay")
                .param("now", utc(failure.updatedAt()))
                .param("id", failure.id().toString())
                .param("replay", failure.replay())
                .update();
    }

    @Override
    public void finishReplay(Failure failure, String outcome) {
        jdbc.sql("""
                UPDATE replay SET finished_at = :now, outcome = :outcome
                WHERE failure_id = :id AND replay_number = :replay
                """)
                .param("now", utc(failure.updatedAt()))
                .param("outcome", outcome)
                .param("id", failure.id().toString())
                .param("replay", failure.replay())
                .update();
    }

    @Override
    public List<PendingReplay> lockPendingReplays(int limit) {
        // Las filas se bloquean al leerlas: limitar la lectura limita también los bloqueos.
        return jdbc.sql("SELECT " + COLUMNS + ", message_id, content_type, payload, trace_context,"
                        + " (SELECT r.trace_context FROM replay r WHERE r.failure_id = failed_event.failure_id"
                        + " AND r.replay_number = failed_event.replay_number) AS request_trace_context"
                        + " FROM failed_event"
                        + " WHERE state = 'REPLAY_REQUESTED' ORDER BY updated_at FOR UPDATE SKIP LOCKED")
                .withMaxRows(limit)
                .withFetchSize(limit)
                .query((rs, row) -> new PendingReplay(
                        toFailure(rs, row),
                        rs.getString("message_id"),
                        rs.getString("content_type"),
                        rs.getBytes("payload"),
                        rs.getString("request_trace_context"),
                        rs.getString("trace_context")))
                .list();
    }

    @Override
    public List<Failure> findReplaying(int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM failed_event"
                        + " WHERE state = 'REPLAYING' AND event_id IS NOT NULL"
                        + " ORDER BY checked_at NULLS FIRST, updated_at")
                .withMaxRows(limit)
                .query(JdbcFailureStore::toFailure)
                .list();
    }

    @Override
    public void markChecked(UUID failureId, Instant now) {
        jdbc.sql("UPDATE failed_event SET checked_at = :now WHERE failure_id = :id")
                .param("now", utc(now))
                .param("id", failureId.toString())
                .update();
    }

    @Override
    public Page<Failure> list(FailureState state, Long before, int limit) {
        return Pages.query(
                jdbc,
                "SELECT " + COLUMNS + ", sequence_no FROM failed_event",
                "sequence_no",
                Collections.singletonMap("state", state == null ? null : state.name()),
                before,
                limit,
                JdbcFailureStore::toFailure);
    }

    @Override
    public Optional<FailureDetail> findDetail(UUID failureId) {
        List<ReplayEntry> replays = jdbc.sql("""
                SELECT replay_number, requested_by, reason, requested_at, published_at, finished_at, outcome
                FROM replay WHERE failure_id = :id ORDER BY replay_number
                """)
                .param("id", failureId.toString())
                .query((rs, row) -> new ReplayEntry(
                        rs.getInt("replay_number"),
                        rs.getString("requested_by"),
                        rs.getString("reason"),
                        instant(rs, "requested_at"),
                        instant(rs, "published_at"),
                        instant(rs, "finished_at"),
                        rs.getString("outcome")))
                .list();
        return jdbc.sql("SELECT " + COLUMNS + ", payload, trace_context FROM failed_event WHERE failure_id = :id")
                .param("id", failureId.toString())
                .query((rs, row) -> new FailureDetail(
                        toFailure(rs, row),
                        Traces.traceId(rs.getString("trace_context")),
                        rs.getBytes("payload"),
                        replays))
                .optional();
    }

    @Override
    public long countOpen() {
        return jdbc.sql("SELECT COUNT(*) FROM failed_event WHERE state = 'OPEN'").query(Long.class).single();
    }

    double oldestReplayAgeSeconds() {
        return jdbc.sql("""
                SELECT MIN(updated_at) AS oldest FROM failed_event WHERE state IN ('REPLAY_REQUESTED', 'REPLAYING')
                """)
                .query((rs, row) -> {
                    Instant oldest = instant(rs, "oldest");
                    return oldest == null
                            ? 0.0
                            : Math.max(0, Duration.between(oldest, clock.instant()).toMillis()) / 1000.0;
                })
                .single();
    }

    private static Failure toFailure(ResultSet rs, int row) throws SQLException {
        String eventId = rs.getString("event_id");
        return new Failure(
                UUID.fromString(rs.getString("failure_id")),
                eventId == null ? null : UUID.fromString(eventId),
                rs.getString("correlation_id"),
                FailureState.valueOf(rs.getString("state")),
                rs.getInt("replay_number"),
                rs.getInt("attempts"),
                rs.getString("reason"),
                rs.getString("outcome"),
                instant(rs, "failed_at"),
                instant(rs, "updated_at"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static String text(UUID id) {
        return id == null ? null : id.toString();
    }
}
