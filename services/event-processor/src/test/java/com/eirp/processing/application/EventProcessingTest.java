package com.eirp.processing.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.eirp.processing.application.EventStatusStore.EventView;
import com.eirp.processing.application.EventStatusStore.Transition;
import com.eirp.processing.application.EventStatusStore.UnavailableException;
import com.eirp.processing.domain.Delivery;
import com.eirp.processing.domain.EventStatus;
import com.eirp.processing.domain.OrderAccepted;
import com.eirp.processing.domain.OrderAccepted.Line;
import com.eirp.processing.domain.Outcome;
import com.eirp.processing.domain.RetryPolicy;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EventProcessingTest {

    private static final Instant NOW = Instant.parse("2026-12-29T10:00:00Z");
    private static final OrderAccepted EVENT =
            new OrderAccepted(UUID.randomUUID(), "corr", NOW, UUID.randomUUID(), List.of(new Line("A", 1)));

    private final List<Transition> recorded = new ArrayList<>();
    private boolean storeAvailable = true;

    @Test
    void completesProcessedAndRejectedEvents() {
        assertThat(processing(event -> new Outcome(null, NOW)).process(EVENT, new Delivery(0, 1))).isEqualTo(new Decision.Complete());
        assertThat(processing(event -> new Outcome("no stock", NOW)).process(EVENT, new Delivery(0, 1))).isEqualTo(new Decision.Complete());

        assertThat(recorded).extracting(Transition::status).containsExactly(EventStatus.PROCESSED, EventStatus.REJECTED);
        assertThat(recorded.getLast().reason()).isEqualTo("no stock");
    }

    @Test
    void retriesThreeTimesAndThenGivesUp() {
        EventProcessing processing = processing(EventProcessingTest::databaseDown);

        assertThat(processing.process(EVENT, new Delivery(0, 1))).isEqualTo(new Decision.Retry(1));
        assertThat(processing.process(EVENT, new Delivery(0, 3))).isEqualTo(new Decision.Retry(3));
        assertThat(processing.process(EVENT, new Delivery(0, 4)))
                .isEqualTo(new Decision.DeadLetter(4, "IllegalStateException: database down"));
        assertThat(recorded).extracting(Transition::status)
                .containsExactly(EventStatus.RETRYING, EventStatus.RETRYING, EventStatus.DEAD_LETTERED);
    }

    @Test
    void doesNotSpendAnAttemptWhenTheStatusCannotBeStored() {
        storeAvailable = false;

        assertThat(processing(event -> new Outcome(null, NOW)).process(EVENT, new Delivery(0, 2))).isEqualTo(new Decision.Postpone(2));
        assertThat(processing(EventProcessingTest::databaseDown).process(EVENT, new Delivery(0, 4))).isEqualTo(new Decision.Postpone(4));
    }

    @Test
    void discardsContractViolationsEvenWithoutAnIdentifier() {
        EventProcessing processing = processing(EventProcessingTest::databaseDown);

        assertThat(processing.reject(null, null, new Delivery(0, 1), "unreadable")).isEqualTo(new Decision.DeadLetter(1, "unreadable"));
        assertThat(recorded).isEmpty();
        assertThat(processing.reject(EVENT.eventId(), "corr", new Delivery(0, 1), "v2")).isEqualTo(new Decision.DeadLetter(1, "v2"));
        assertThat(recorded).extracting(Transition::status).containsExactly(EventStatus.DEAD_LETTERED);
    }

    private static Outcome databaseDown(OrderAccepted event) {
        throw new IllegalStateException("database down");
    }

    private EventProcessing processing(ReservationLedger ledger) {
        EventStatusStore store = new EventStatusStore() {
            @Override
            public void record(Transition transition) {
                if (!storeAvailable) {
                    throw new UnavailableException(new IllegalStateException("status store down"));
                }
                recorded.add(transition);
            }

            @Override
            public Optional<EventView> find(UUID eventId) {
                return Optional.empty();
            }
        };
        return new EventProcessing(ledger, store, new RetryPolicy(3), Clock.fixed(NOW, ZoneOffset.UTC));
    }
}
