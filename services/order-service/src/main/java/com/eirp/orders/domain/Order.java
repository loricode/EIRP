package com.eirp.orders.domain;

import com.eirp.orders.domain.InvalidOrderException.Violation;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Orden aceptada. Solo {@link #accept} aplica las reglas; el constructor reconstruye órdenes ya guardadas. */
public record Order(
        UUID id, UUID eventId, String customerId, List<OrderLine> lines, String correlationId, Instant acceptedAt) {

    public static final int MAX_LINES = 100;
    public static final int MAX_QUANTITY = 10_000;
    public static final int MAX_TEXT_LENGTH = 64;

    public Order {
        lines = List.copyOf(lines);
    }

    public static Order accept(OrderDraft draft, String correlationId, Instant now) {
        List<Violation> violations = new ArrayList<>();
        checkText("customerId", draft.customerId(), violations);

        List<OrderDraft.Line> draftLines = draft.lines() == null ? List.of() : draft.lines();
        if (draftLines.isEmpty() || draftLines.size() > MAX_LINES) {
            violations.add(new Violation("lines", "must contain between 1 and " + MAX_LINES + " lines"));
            throw new InvalidOrderException(violations);
        }

        List<OrderLine> lines = new ArrayList<>();
        Set<String> skus = new HashSet<>();
        for (int i = 0; i < draftLines.size(); i++) {
            String path = "lines[" + i + "]";
            OrderDraft.Line line = draftLines.get(i);
            if (line == null) {
                violations.add(new Violation(path, "must not be null"));
                continue;
            }
            checkText(path + ".sku", line.sku(), violations);
            if (line.sku() != null && !skus.add(line.sku())) {
                violations.add(new Violation(path + ".sku", "is repeated in the order"));
            }
            if (line.quantity() == null || line.quantity() < 1 || line.quantity() > MAX_QUANTITY) {
                violations.add(new Violation(path + ".quantity", "must be between 1 and " + MAX_QUANTITY));
            } else {
                lines.add(new OrderLine(line.sku(), line.quantity()));
            }
        }
        if (!violations.isEmpty()) {
            throw new InvalidOrderException(violations);
        }
        return new Order(UUID.randomUUID(), UUID.randomUUID(), draft.customerId(), lines, correlationId, now);
    }

    private static void checkText(String field, String value, List<Violation> violations) {
        if (value == null || value.isBlank() || value.length() > MAX_TEXT_LENGTH) {
            violations.add(new Violation(field, "must have between 1 and " + MAX_TEXT_LENGTH + " characters"));
        }
    }
}
