package com.eirp.orders.application;

import com.eirp.orders.domain.Order;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository {

    /** @throws IdempotencyKeyTakenException si la clave ya pertenece a otra orden */
    void save(Order order, String idempotencyKey, String fingerprint);

    Optional<Order> findById(UUID orderId);

    Optional<StoredRequest> findRequest(String idempotencyKey);

    record StoredRequest(String fingerprint, RegisteredOrder order) {}

    class IdempotencyKeyTakenException extends RuntimeException {
        public IdempotencyKeyTakenException(Throwable cause) {
            super("Idempotency key already used", cause);
        }
    }
}
