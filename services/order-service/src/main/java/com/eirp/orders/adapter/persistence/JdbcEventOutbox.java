package com.eirp.orders.adapter.persistence;

import com.eirp.orders.adapter.telemetry.Traces;
import com.eirp.orders.application.EventOutbox;
import com.eirp.orders.domain.Order;
import com.eirp.orders.domain.OrderLine;
import java.sql.Types;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcEventOutbox implements EventOutbox {

    static final String ROUTING_KEY = "order.accepted.v1";
    private static final int MAX_ERROR_LENGTH = 500;

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final Clock clock;
    private final Traces traces;

    JdbcEventOutbox(JdbcClient jdbc, JsonMapper json, Clock clock, Traces traces) {
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.traces = traces;
    }

    @Override
    public void append(Order order) {
        jdbc.sql("""
                INSERT INTO outbox_event (event_id, correlation_id, routing_key, payload, created_at, trace_context)
                VALUES (:eventId, :correlationId, :routingKey, :payload, :createdAt, :traceContext)
                """)
                .param("eventId", order.eventId().toString())
                .param("correlationId", order.correlationId())
                .param("routingKey", ROUTING_KEY)
                .param("payload", json.writeValueAsString(OrderAcceptedV1.from(order)))
                .param("createdAt", LocalDateTime.ofInstant(order.acceptedAt(), ZoneOffset.UTC))
                .param("traceContext", traces.currentContext(), Types.VARCHAR)
                .update();
    }

    @Override
    public List<PendingEvent> lockPending(int limit) {
        // Oracle no admite FETCH FIRST con FOR UPDATE, y ROWNUM cuenta también las filas bloqueadas.
        // Las filas se bloquean al leerlas, así que limitar la lectura limita también los bloqueos.
        return jdbc.sql("""
                SELECT event_id, correlation_id, routing_key, payload, trace_context
                FROM outbox_event
                WHERE pending_since IS NOT NULL
                ORDER BY pending_since
                FOR UPDATE SKIP LOCKED
                """)
                .withMaxRows(limit)
                .withFetchSize(limit)
                .query((rs, row) -> new PendingEvent(
                        UUID.fromString(rs.getString("event_id")),
                        rs.getString("correlation_id"),
                        rs.getString("routing_key"),
                        rs.getString("payload"),
                        rs.getString("trace_context")))
                .list();
    }

    @Override
    public void markPublished(List<UUID> eventIds) {
        if (eventIds.isEmpty()) {
            return;
        }
        jdbc.sql("""
                UPDATE outbox_event SET published_at = :now, last_error = NULL WHERE event_id IN (:ids)
                """)
                .param("now", now())
                .param("ids", eventIds.stream().map(UUID::toString).toList())
                .update();
    }

    @Override
    public void markFailed(UUID eventId, String error) {
        jdbc.sql("""
                UPDATE outbox_event SET failed_attempts = failed_attempts + 1, last_error = :error
                WHERE event_id = :id
                """)
                .param("error", error.substring(0, Math.min(error.length(), MAX_ERROR_LENGTH)))
                .param("id", eventId.toString())
                .update();
    }

    long countPending() {
        return jdbc.sql("SELECT COUNT(*) FROM outbox_event WHERE pending_since IS NOT NULL")
                .query(Long.class)
                .single();
    }

    double oldestPendingAgeSeconds() {
        return jdbc.sql("SELECT MIN(pending_since) FROM outbox_event WHERE pending_since IS NOT NULL")
                .query((rs, row) -> {
                    LocalDateTime oldest = rs.getObject(1, LocalDateTime.class);
                    return oldest == null ? 0.0 : Math.max(0, Duration.between(oldest, now()).toMillis()) / 1000.0;
                })
                .single();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** Forma del evento según contracts/order-accepted.v1.schema.json. */
    private record OrderAcceptedV1(
            String eventId,
            String eventType,
            int schemaVersion,
            String occurredAt,
            String correlationId,
            Data data) {

        record Data(String orderId, String customerId, List<OrderLine> lines) {}

        static OrderAcceptedV1 from(Order order) {
            return new OrderAcceptedV1(
                    order.eventId().toString(),
                    "OrderAccepted",
                    1,
                    order.acceptedAt().toString(),
                    order.correlationId(),
                    new Data(order.id().toString(), order.customerId(), order.lines()));
        }
    }
}
