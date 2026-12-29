package com.eirp.orders.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.eirp.orders.domain.InvalidOrderException.Violation;
import com.eirp.orders.domain.OrderDraft.Line;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OrderTest {

    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");

    @Test
    void acceptsTheAllowedLimits() {
        List<Line> lines = IntStream.rangeClosed(1, 100).mapToObj(i -> new Line("SKU-" + i, i == 1 ? 1 : 10_000)).toList();

        Order order = Order.accept(new OrderDraft("C".repeat(64), lines), "corr", NOW);

        assertThat(order.lines()).hasSize(100);
        assertThat(order.id()).isNotEqualTo(order.eventId());
        assertThat(order.acceptedAt()).isEqualTo(NOW);
    }

    @Test
    void reportsEveryInvalidFieldAtOnce() {
        assertThat(violatedFields(new OrderDraft(" ", Arrays.asList(new Line("A", 0), new Line("A", 1), new Line(null, null), null))))
                .containsExactly(
                        "customerId", "lines[0].quantity", "lines[1].sku", "lines[2].sku", "lines[2].quantity", "lines[3]");
    }

    @Test
    void rejectsOrdersWithoutLinesOrWithTooMany() {
        List<Line> tooMany = IntStream.rangeClosed(1, 101).mapToObj(i -> new Line("SKU-" + i, 1)).toList();

        assertThat(violatedFields(new OrderDraft("C1", null))).containsExactly("lines");
        assertThat(violatedFields(new OrderDraft("C1", List.of()))).containsExactly("lines");
        assertThat(violatedFields(new OrderDraft("C1", tooMany))).containsExactly("lines");
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 10_001})
    void rejectsQuantitiesOutOfRange(int quantity) {
        assertThat(violatedFields(new OrderDraft("C1", List.of(new Line("A", quantity))))).containsExactly("lines[0].quantity");
    }

    private static List<String> violatedFields(OrderDraft draft) {
        return catchThrowableOfType(InvalidOrderException.class, () -> Order.accept(draft, "corr", NOW))
                .violations().stream().map(Violation::field).toList();
    }
}
