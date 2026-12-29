package com.eirp.orders.application;

import com.eirp.orders.domain.Order;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository {

    /** @throws IdempotencyKeyTakenException si el cliente ya usó la clave en otra orden */
    void save(Order order, String clientId, String idempotencyKey, String fingerprint);

    Optional<Order> findById(UUID orderId, String clientId);

    Optional<StoredRequest> findRequest(String clientId, String idempotencyKey);

    record StoredRequest(String fingerprint, RegisteredOrder order) {}

    class IdempotencyKeyTakenException extends RuntimeException {
        public IdempotencyKeyTakenException(Throwable cause) {
            super("Idempotency key already used", cause);
        }
    }
}
