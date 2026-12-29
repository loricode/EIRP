package com.eirp.operations.adapter.persistence;

import com.eirp.operations.application.AuditLog;
import com.eirp.operations.application.FailureStore.Page;
import com.eirp.operations.application.Operator;
import com.eirp.operations.domain.Failure;
import java.sql.Types;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAuditLog implements AuditLog {

    private final JdbcClient jdbc;

    JdbcAuditLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(Operator operator, Action action, Failure failure, String reason, Instant now) {
        jdbc.sql("""
                INSERT INTO audit_entry (occurred_at, operator_id, operator_name, action, failure_id, event_id, reason)
                VALUES (:now, :operatorId, :operatorName, :action, :failureId, :eventId, :reason)
                """)
                .param("now", JdbcFailureStore.utc(now))
                .param("operatorId", operator.id())
                .param("operatorName", operator.name())
                .param("action", action.name())
                .param("failureId", failure.id().toString())
                .param("eventId", JdbcFailureStore.text(failure.eventId()), Types.VARCHAR)
                .param("reason", reason)
                .update();
    }

    @Override
    public Page<Entry> list(UUID failureId, Long before, int limit) {
        return Pages.query(
                jdbc,
                """
                SELECT entry_id, occurred_at, operator_id, operator_name, action, failure_id, event_id, reason
                FROM audit_entry""",
                "entry_id",
                "failure_id",
                JdbcFailureStore.text(failureId),
                before,
                limit,
                (rs, row) -> new Entry(
                        rs.getLong("entry_id"),
                        JdbcFailureStore.instant(rs, "occurred_at"),
                        rs.getString("operator_id"),
                        rs.getString("operator_name"),
                        Action.valueOf(rs.getString("action")),
                        UUID.fromString(rs.getString("failure_id")),
                        rs.getString("event_id") == null ? null : UUID.fromString(rs.getString("event_id")),
                        rs.getString("reason")));
    }
}
