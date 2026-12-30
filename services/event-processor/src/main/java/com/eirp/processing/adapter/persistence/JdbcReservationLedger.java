package com.eirp.processing.adapter.persistence;

import com.eirp.processing.application.ReservationLedger;
import com.eirp.processing.domain.OrderAccepted;
import com.eirp.processing.domain.Outcome;
import com.eirp.processing.domain.StockReservation;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Repository
class JdbcReservationLedger implements ReservationLedger {

    private static final int MAX_REASON_LENGTH = 1000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batch;
    private final Clock clock;
    private final MeterRegistry metrics;

    JdbcReservationLedger(JdbcClient jdbc, JdbcTemplate batch, Clock clock, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.batch = batch;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Override
    @Transactional
    public Outcome reserveOnce(OrderAccepted event) {
        String eventId = event.eventId().toString();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        try {
            // Va primero: si el mismo evento llega en paralelo, Oracle hace esperar aquí a la segunda copia.
            jdbc.sql("INSERT INTO processed_event (event_id, order_id, processed_at) VALUES (:id, :orderId, :now)")
                    .param("id", eventId)
                    .param("orderId", event.orderId().toString())
                    .param("now", LocalDateTime.ofInstant(now, ZoneOffset.UTC))
                    .update();
        } catch (DuplicateKeyException e) {
            return findOutcome(eventId);
        }

        Map<String, Integer> requested = StockReservation.requestedBySku(event);
        StockReservation reservation = StockReservation.decide(requested, lockStock(requested));
        if (!reservation.accepted()) {
            String reason = reservation.rejectionReason();
            String stored = reason.substring(0, Math.min(reason.length(), MAX_REASON_LENGTH));
            jdbc.sql("UPDATE processed_event SET rejection_reason = :reason WHERE event_id = :id")
                    .param("reason", stored)
                    .param("id", eventId)
                    .update();
            return decided(event, new Outcome(stored, now));
        }

        List<Map.Entry<String, Integer>> lines = List.copyOf(requested.entrySet());
        batch.batchUpdate(
                "UPDATE inventory SET available = available - ? WHERE sku = ?",
                lines.stream().map(line -> new Object[] {line.getValue(), line.getKey()}).toList());
        batch.batchUpdate(
                "INSERT INTO reservation (event_id, sku, quantity) VALUES (?, ?, ?)",
                lines.stream().map(line -> new Object[] {eventId, line.getKey(), line.getValue()}).toList());
        return decided(event, new Outcome(null, now));
    }

    /** Mide la orden completa, esperas incluidas. Solo pasa por aquí la primera vez que se aplica el evento. */
    private Outcome decided(OrderAccepted event, Outcome outcome) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // Son los relojes de dos servicios: un desfase podría dar un valor negativo.
                Duration elapsed = Duration.between(event.occurredAt(), clock.instant());
                metrics.timer("eirp.order.completion", "outcome", outcome.status().name())
                        .record(elapsed.isNegative() ? Duration.ZERO : elapsed);
            }
        });
        return outcome;
    }

    /** Bloquea las filas de una en una y siempre en el mismo orden. Oracle mismo limita la espera a 3 s. */
    private Map<String, Integer> lockStock(Map<String, Integer> requested) {
        Map<String, Integer> available = new HashMap<>();
        for (String sku : requested.keySet()) {
            jdbc.sql("SELECT available FROM inventory WHERE sku = :sku FOR UPDATE WAIT 3")
                    .param("sku", sku)
                    .query(Integer.class)
                    .optional()
                    .ifPresent(units -> available.put(sku, units));
        }
        return available;
    }

    private Outcome findOutcome(String eventId) {
        return jdbc.sql("SELECT rejection_reason, processed_at FROM processed_event WHERE event_id = :id")
                .param("id", eventId)
                .query((rs, row) -> new Outcome(
                        rs.getString("rejection_reason"),
                        rs.getObject("processed_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)))
                .single();
    }
}
