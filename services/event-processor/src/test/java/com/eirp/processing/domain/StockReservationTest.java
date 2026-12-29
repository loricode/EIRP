package com.eirp.processing.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.eirp.processing.domain.OrderAccepted.Line;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StockReservationTest {

    @Test
    void acceptsWhenEveryLineFitsExactly() {
        StockReservation reservation = StockReservation.decide(Map.of("A", 2, "B", 1), Map.of("A", 2, "B", 5));

        assertThat(reservation.accepted()).isTrue();
        assertThat(reservation.rejectionReason()).isNull();
    }

    @Test
    void rejectsTheWholeOrderAndExplainsEveryShortage() {
        Map<String, Integer> requested =
                StockReservation.requestedBySku(event(new Line("C", 1), new Line("B", 9), new Line("A", 1)));

        StockReservation reservation = StockReservation.decide(requested, Map.of("A", 1, "B", 8));

        assertThat(reservation.accepted()).isFalse();
        assertThat(reservation.shortages()).containsExactly("B: requested 9, available 8", "C: unknown SKU");
    }

    @Test
    void alwaysVisitsTheSkusInTheSameOrder() {
        assertThat(StockReservation.requestedBySku(event(new Line("C", 1), new Line("A", 1), new Line("B", 1))).keySet())
                .containsExactly("A", "B", "C");
    }

    private static OrderAccepted event(Line... lines) {
        return new OrderAccepted(UUID.randomUUID(), "corr", java.time.Instant.EPOCH, UUID.randomUUID(), List.of(lines));
    }
}
