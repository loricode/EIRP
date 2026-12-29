package com.eirp.orders;

import static org.assertj.core.api.Assertions.assertThat;

import com.eirp.orders.application.EventOutbox.PendingEvent;
import com.eirp.orders.application.OrderRegistration;
import com.eirp.orders.application.OutboxRelay;
import com.eirp.orders.application.RegisteredOrder;
import com.eirp.orders.domain.OrderDraft;
import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

class EventDeliveryTest extends IntegrationTest {

    private static final String QUEUE = "test.orders";

    @Autowired
    OrderRegistration registration;

    @Autowired
    OutboxRelay relay;

    @Autowired
    RabbitTemplate rabbit;

    @Autowired
    AmqpAdmin amqp;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    MeterRegistry metrics;

    @BeforeEach
    void createConsumerQueue() {
        amqp.declareQueue(new Queue(QUEUE));
        amqp.declareBinding(new Binding(QUEUE, Binding.DestinationType.QUEUE, "orders.events", "order.accepted.*", null));
    }

    @AfterEach
    void deleteConsumerQueue() {
        amqp.deleteQueue(QUEUE);
    }

    @Test
    void publishesTheEventAccordingToTheContract() throws Exception {
        RegisteredOrder order = register("k1");

        assertThat(relay.publishBatch(10)).isEqualTo(new OutboxRelay.Batch(1, 0, null));
        assertThat(relay.publishBatch(10).published()).isZero();

        Message message = rabbit.receive(QUEUE, 5_000);
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(order.eventId().toString());
        assertThat(message.getMessageProperties().getCorrelationId()).isEqualTo("corr-k1");
        assertThat(body).contains(order.eventId().toString(), order.orderId().toString(), "corr-k1");
        try (InputStream schema = getClass().getResourceAsStream("/contracts/order-accepted.v1.schema.json")) {
            assertThat(SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                            .getSchema(schema)
                            .validate(body, InputFormat.JSON))
                    .isEmpty();
        }
    }

    @Test
    void keepsUnroutableEventsPending() {
        amqp.deleteQueue(QUEUE);
        register("k1");

        OutboxRelay.Batch batch = relay.publishBatch(10);

        assertThat(batch.failed()).isEqualTo(1);
        assertThat(batch.firstError()).contains("Unroutable");
        assertThat(pendingInDatabase()).isEqualTo(1);

        createConsumerQueue();
        assertThat(relay.publishBatch(10).published()).isEqualTo(1);
        assertThat(pendingInDatabase()).isZero();
    }

    @Test
    void publishesAgainWithTheSameIdWhenTheInstanceDiesBeforeCommitting() {
        RegisteredOrder order = register("k1");
        transaction.executeWithoutResult(status -> {
            assertThat(relay.publishBatch(10).published()).isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(relay.publishBatch(10).published()).isEqualTo(1);

        for (int copy = 0; copy < 2; copy++) {
            assertThat(rabbit.receive(QUEUE, 5_000).getMessageProperties().getMessageId())
                    .isEqualTo(order.eventId().toString());
        }
    }

    @Test
    void twoInstancesShareThePendingEventsWithoutOverlapping() {
        for (int i = 0; i < 20; i++) {
            register("k" + i);
        }

        transaction.executeWithoutResult(status -> {
            List<UUID> first = ids(outbox.lockPending(10));
            // En otro hilo: otra conexión y otra transacción mientras la primera sigue abierta.
            List<UUID> second = CompletableFuture.supplyAsync(
                            () -> transaction.execute(other -> ids(outbox.lockPending(10))))
                    .orTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .join();

            assertThat(first).hasSize(10);
            assertThat(second).hasSize(10).doesNotContainAnyElementsOf(first);
        });

        assertThat(relay.publishBatch(50).published()).isEqualTo(20);
    }

    @Test
    void exposesPendingEventsAsMetrics() throws Exception {
        assertThat(gauge("eirp.outbox.pending")).isZero();
        assertThat(gauge("eirp.outbox.oldest.age")).isZero();

        register("k1");
        Thread.sleep(50);
        assertThat(gauge("eirp.outbox.pending")).isEqualTo(1);
        assertThat(gauge("eirp.outbox.oldest.age")).isPositive();

        relay.publishBatch(10);
        assertThat(gauge("eirp.outbox.pending")).isZero();
        assertThat(gauge("eirp.outbox.oldest.age")).isZero();
    }

    private RegisteredOrder register(String key) {
        return registration.register(
                new OrderDraft("CUST-1", List.of(new OrderDraft.Line("A", 1))), "shop", key, "corr-" + key);
    }

    private int pendingInDatabase() {
        return jdbc.sql("SELECT COUNT(*) FROM outbox_event WHERE published_at IS NULL").query(Integer.class).single();
    }

    private double gauge(String name) {
        return metrics.get(name).gauge().value();
    }

    private static List<UUID> ids(List<PendingEvent> events) {
        return events.stream().map(PendingEvent::eventId).toList();
    }
}
