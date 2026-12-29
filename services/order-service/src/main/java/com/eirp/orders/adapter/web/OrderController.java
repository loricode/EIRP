package com.eirp.orders.adapter.web;

import com.eirp.orders.adapter.telemetry.Traces;
import com.eirp.orders.application.OrderRegistration;
import com.eirp.orders.application.OrderRepository;
import com.eirp.orders.application.RegisteredOrder;
import com.eirp.orders.domain.InvalidOrderException;
import com.eirp.orders.domain.InvalidOrderException.Violation;
import com.eirp.orders.domain.Order;
import com.eirp.orders.domain.OrderDraft;
import com.eirp.orders.domain.OrderLine;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/orders")
class OrderController {

    static final String CORRELATION_HEADER = "X-Correlation-Id";
    static final String IDEMPOTENCY_HEADER = "Idempotency-Key";
    private static final Pattern CORRELATION_FORMAT = Pattern.compile("[A-Za-z0-9-]{1,64}");
    private static final int MAX_KEY_LENGTH = 128;

    private final OrderRegistration registration;
    private final OrderRepository orders;
    private final Traces traces;

    OrderController(OrderRegistration registration, OrderRepository orders, Traces traces) {
        this.registration = registration;
        this.orders = orders;
        this.traces = traces;
    }

    @PostMapping
    ResponseEntity<Accepted> register(
            @AuthenticationPrincipal Jwt token,
            @RequestHeader(name = IDEMPOTENCY_HEADER, required = false) String idempotencyKey,
            @RequestHeader(name = CORRELATION_HEADER, required = false) String correlationId,
            @RequestBody OrderDraft draft) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw new InvalidOrderException(List.of(new Violation(
                    IDEMPOTENCY_HEADER, "header must have between 1 and " + MAX_KEY_LENGTH + " characters")));
        }
        RegisteredOrder order = registration.register(
                draft, clientOf(token), idempotencyKey, correlationOrNew(correlationId));
        traces.identifyCurrent(order.eventId(), order.correlationId());
        return ResponseEntity.accepted()
                .location(URI.create("/api/v1/orders/" + order.orderId()))
                .header(CORRELATION_HEADER, order.correlationId())
                .body(new Accepted(order.orderId(), order.eventId()));
    }

    @GetMapping("/{orderId}")
    ResponseEntity<OrderView> find(@AuthenticationPrincipal Jwt token, @PathVariable UUID orderId) {
        return ResponseEntity.of(orders.findById(orderId, clientOf(token)).map(OrderView::from));
    }

    /** Sistema para el que se emitió el token. */
    private static String clientOf(Jwt token) {
        String client = token.getClaimAsString("azp");
        if (client == null || client.isBlank()) {
            throw new AccessDeniedException("The token does not identify a client");
        }
        return client;
    }

    private static String correlationOrNew(String value) {
        return value != null && CORRELATION_FORMAT.matcher(value).matches()
                ? value
                : UUID.randomUUID().toString();
    }

    record Accepted(UUID orderId, UUID eventId) {}

    record OrderView(
            UUID orderId,
            UUID eventId,
            String customerId,
            List<OrderLine> lines,
            String correlationId,
            Instant acceptedAt) {

        static OrderView from(Order order) {
            return new OrderView(
                    order.id(),
                    order.eventId(),
                    order.customerId(),
                    order.lines(),
                    order.correlationId(),
                    order.acceptedAt());
        }
    }
}
