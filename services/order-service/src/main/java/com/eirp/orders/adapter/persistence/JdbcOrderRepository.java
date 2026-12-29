package com.eirp.orders.adapter.persistence;

import com.eirp.orders.application.OrderRepository;
import com.eirp.orders.application.RegisteredOrder;
import com.eirp.orders.domain.Order;
import com.eirp.orders.domain.OrderLine;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcOrderRepository implements OrderRepository {

    private final JdbcClient jdbc;
    private final JdbcTemplate batch;

    JdbcOrderRepository(JdbcClient jdbc, JdbcTemplate batch) {
        this.jdbc = jdbc;
        this.batch = batch;
    }

    @Override
    public void save(Order order, String clientId, String idempotencyKey, String fingerprint) {
        try {
            jdbc.sql("""
                    INSERT INTO orders (order_id, event_id, customer_id, correlation_id,
                                        client_id, idempotency_key, request_fingerprint, accepted_at)
                    VALUES (:id, :eventId, :customerId, :correlationId, :clientId, :key, :fingerprint, :acceptedAt)
                    """)
                    .param("id", order.id().toString())
                    .param("eventId", order.eventId().toString())
                    .param("customerId", order.customerId())
                    .param("correlationId", order.correlationId())
                    .param("clientId", clientId)
                    .param("key", idempotencyKey)
                    .param("fingerprint", fingerprint)
                    .param("acceptedAt", LocalDateTime.ofInstant(order.acceptedAt(), ZoneOffset.UTC))
                    .update();
        } catch (DuplicateKeyException e) {
            throw new IdempotencyKeyTakenException(e);
        }
        batch.batchUpdate(
                "INSERT INTO order_line (order_id, line_number, sku, quantity) VALUES (?, ?, ?, ?)",
                IntStream.range(0, order.lines().size())
                        .mapToObj(i -> new Object[] {
                            order.id().toString(), i + 1, order.lines().get(i).sku(), order.lines().get(i).quantity()
                        })
                        .toList());
    }

    @Override
    public Optional<Order> findById(UUID orderId, String clientId) {
        // Fuera del mapeo: dentro usaría una segunda conexión mientras retiene la primera.
        List<OrderLine> lines = findLines(orderId);
        return jdbc.sql("""
                SELECT event_id, customer_id, correlation_id, accepted_at
                FROM orders WHERE order_id = :id AND client_id = :clientId
                """)
                .param("id", orderId.toString())
                .param("clientId", clientId)
                .query((rs, row) -> new Order(
                        orderId,
                        UUID.fromString(rs.getString("event_id")),
                        rs.getString("customer_id"),
                        lines,
                        rs.getString("correlation_id"),
                        rs.getObject("accepted_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)))
                .optional();
    }

    @Override
    public Optional<StoredRequest> findRequest(String clientId, String idempotencyKey) {
        return jdbc.sql("""
                SELECT order_id, event_id, correlation_id, request_fingerprint
                FROM orders WHERE client_id = :clientId AND idempotency_key = :key
                """)
                .param("clientId", clientId)
                .param("key", idempotencyKey)
                .query((rs, row) -> new StoredRequest(
                        rs.getString("request_fingerprint"),
                        new RegisteredOrder(
                                UUID.fromString(rs.getString("order_id")),
                                UUID.fromString(rs.getString("event_id")),
                                rs.getString("correlation_id"))))
                .optional();
    }

    private List<OrderLine> findLines(UUID orderId) {
        return jdbc.sql("SELECT sku, quantity FROM order_line WHERE order_id = :id ORDER BY line_number")
                .param("id", orderId.toString())
                .query((rs, row) -> new OrderLine(rs.getString("sku"), rs.getInt("quantity")))
                .list();
    }
}
