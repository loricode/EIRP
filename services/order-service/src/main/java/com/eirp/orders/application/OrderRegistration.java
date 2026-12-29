package com.eirp.orders.application;

import com.eirp.orders.application.OrderRepository.IdempotencyKeyTakenException;
import com.eirp.orders.application.OrderRepository.StoredRequest;
import com.eirp.orders.domain.Order;
import com.eirp.orders.domain.OrderDraft;
import com.eirp.orders.domain.OrderLine;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HexFormat;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

@Service
public class OrderRegistration {

    private final OrderRepository orders;
    private final EventOutbox outbox;
    private final TransactionOperations transaction;
    private final Clock clock;

    public OrderRegistration(
            OrderRepository orders, EventOutbox outbox, TransactionOperations transaction, Clock clock) {
        this.orders = orders;
        this.outbox = outbox;
        this.transaction = transaction;
        this.clock = clock;
    }

    public RegisteredOrder register(
            OrderDraft draft, String clientId, String idempotencyKey, String correlationId) {
        // Oracle guarda microsegundos; se recorta antes para que lo leído sea igual a lo escrito.
        Order order = Order.accept(draft, correlationId, clock.instant().truncatedTo(ChronoUnit.MICROS));
        String fingerprint = fingerprint(order);
        try {
            transaction.executeWithoutResult(status -> {
                orders.save(order, clientId, idempotencyKey, fingerprint);
                outbox.append(order);
            });
            return new RegisteredOrder(order.id(), order.eventId(), order.correlationId());
        } catch (IdempotencyKeyTakenException e) {
            // Se intenta insertar y se resuelve el choque: consultar antes dejaría una ventana
            // entre dos peticiones simultáneas con la misma clave.
            StoredRequest stored = orders.findRequest(clientId, idempotencyKey).orElseThrow(() -> e);
            if (!stored.fingerprint().equals(fingerprint)) {
                throw new IdempotencyConflictException();
            }
            return stored.order();
        }
    }

    /** Huella del contenido. No depende del orden de las líneas. */
    private static String fingerprint(Order order) {
        StringBuilder content = new StringBuilder();
        appendText(content, order.customerId());
        order.lines().stream().sorted(Comparator.comparing(OrderLine::sku)).forEach(line -> {
            appendText(content, line.sku());
            content.append(line.quantity()).append(';');
        });
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(content.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** La longitud evita que dos contenidos distintos produzcan el mismo texto. */
    private static void appendText(StringBuilder content, String text) {
        content.append(text.length()).append(':').append(text).append(';');
    }

    public static class IdempotencyConflictException extends RuntimeException {
        public IdempotencyConflictException() {
            super("The idempotency key was already used with different content");
        }
    }
}
