package com.eirp.processing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

import com.eirp.processing.application.EventStatusStore;
import com.eirp.processing.application.EventStatusStore.EventView;
import com.eirp.processing.application.EventStatusStore.HistoryEntry;
import com.eirp.processing.application.EventStatusStore.UnavailableException;
import com.eirp.processing.application.ReservationLedger;
import com.eirp.processing.domain.EventStatus;
import com.eirp.processing.domain.OrderAccepted;
import com.eirp.processing.domain.OrderAccepted.Line;
import com.eirp.processing.domain.Outcome;
import com.eirp.testing.RecordedSpans;
import com.eirp.testing.TestIdentityServer;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatcher;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;

@Tag("integration")
@AutoConfigureMockMvc
@AutoConfigureTracing
@Import(RecordedSpans.class)
@SpringBootTest(properties = {"TELEMETRY_ENABLED=false", "eirp.retry.delays=300ms,600ms,900ms", "spring.flyway.locations=classpath:db/migration"})
class EventProcessorIntegrationTest {

    private static final String DLQ = "order-events.dlq";
    private static final Duration LIMIT = Duration.ofSeconds(20);

    @ServiceConnection
    static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
            // Con el equipo cargado supera el minuto que se espera por defecto.
            .withStartupTimeout(java.time.Duration.ofMinutes(3));

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.2-management-alpine");

    static final GenericContainer<?> DYNAMO =
            new GenericContainer<>("amazon/dynamodb-local:3.3.2").withExposedPorts(8000);

    static final TestIdentityServer IDENTITY = new TestIdentityServer();

    static {
        ORACLE.start();
        RABBIT.start();
        DYNAMO.start();
    }

    @DynamicPropertySource
    static void dynamo(DynamicPropertyRegistry registry) {
        IDENTITY.register(registry);
        registry.add("eirp.dynamodb.endpoint", () -> "http://" + DYNAMO.getHost() + ":" + DYNAMO.getMappedPort(8000));
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    RabbitTemplate rabbit;

    @Autowired
    AmqpAdmin amqp;

    @Autowired
    MockMvcTester http;

    @Autowired
    RecordedSpans.Reader spans;

    @Autowired
    MeterRegistry metrics;

    @Autowired
    ConnectionFactory connections;

    @Autowired
    PlatformTransactionManager transactions;

    @MockitoSpyBean
    ReservationLedger ledger;

    @MockitoSpyBean
    EventStatusStore statuses;

    @BeforeEach
    void resetInventory() {
        amqp.purgeQueue(DLQ);
        for (String table : new String[] {"reservation", "processed_event", "inventory"}) {
            jdbc.sql("DELETE FROM " + table).update();
        }
        jdbc.sql("INSERT INTO inventory (sku, available) VALUES ('A', 10)").update();
        jdbc.sql("INSERT INTO inventory (sku, available) VALUES ('B', 10)").update();
    }

    @Test
    void reservesTheStockOfEveryLine() {
        OrderAccepted event = event(new Line("A", 3), new Line("B", 1));

        publish(event);

        EventView view = awaitStatus(event, EventStatus.PROCESSED);
        assertThat(view.correlationId()).isEqualTo("corr-1");
        assertThat(view.attempts()).isEqualTo(1);
        assertThat(available("A")).isEqualTo(7);
        assertThat(available("B")).isEqualTo(9);
    }

    @Test
    void rejectsWithoutPartialReservationNorRetry() {
        OrderAccepted event = event(new Line("A", 3), new Line("B", 11), new Line("UNKNOWN", 1));

        publish(event);

        EventView view = awaitStatus(event, EventStatus.REJECTED);
        assertThat(view.history()).hasSize(1);
        assertThat(view.history().getFirst().reason()).contains("B: requested 11, available 10", "UNKNOWN: unknown SKU");
        assertThat(available("A")).isEqualTo(10);
        assertThat(messagesIn(DLQ)).isZero();
    }

    @Test
    void neverOversellsUnderConcurrency() throws Exception {
        List<OrderAccepted> events = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            // Líneas en orden alterno para provocar interbloqueos si no se ordenaran.
            events.add(i % 2 == 0 ? event(new Line("A", 1), new Line("B", 2)) : event(new Line("B", 2), new Line("A", 1)));
        }

        List<Outcome> outcomes = inParallel(events);

        assertThat(outcomes).filteredOn(outcome -> outcome.status() == EventStatus.PROCESSED).hasSize(5);
        assertThat(available("B")).isZero();
        assertThat(available("A")).isEqualTo(5);
        assertThat(jdbc.sql("SELECT SUM(quantity) FROM reservation WHERE sku = 'B'").query(Integer.class).single())
                .isEqualTo(10);
    }

    @Test
    void appliesParallelCopiesOfTheSameEventOnce() throws Exception {
        OrderAccepted event = event(new Line("A", 2));

        List<Outcome> outcomes = inParallel(List.of(event, event, event, event, event, event));

        assertThat(outcomes.stream().distinct()).hasSize(1);
        assertThat(available("A")).isEqualTo(8);
    }

    @Test
    void completesTheStatusWhenTheProcessDiedAfterReserving() {
        OrderAccepted event = event(new Line("A", 2));
        // Estado que deja una caída tras confirmar en Oracle: reserva hecha, estado y mensaje pendientes.
        ledger.reserveOnce(event);

        publish(event);
        publish(event);

        assertThat(awaitStatus(event, EventStatus.PROCESSED).history()).hasSize(1);
        await().atMost(LIMIT).untilAsserted(() -> verify(ledger, atLeast(3)).reserveOnce(argThat(isSame(event))));
        assertThat(available("A")).isEqualTo(8);
        assertThat(messagesIn(DLQ)).isZero();
    }

    @Test
    void recoversOnARetryAndKeepsTheHistory() {
        OrderAccepted event = event(new Line("A", 2));
        doThrow(new QueryTimeoutException("simulated"))
                .doThrow(new QueryTimeoutException("simulated"))
                .doCallRealMethod()
                .when(ledger).reserveOnce(argThat(isSame(event)));

        publish(event);

        EventView view = awaitStatus(event, EventStatus.PROCESSED);
        assertThat(view.attempts()).isEqualTo(3);
        assertThat(view.history()).extracting(HistoryEntry::status)
                .containsExactly(EventStatus.RETRYING, EventStatus.RETRYING, EventStatus.PROCESSED);
        assertThat(view.history()).extracting(HistoryEntry::attempt).containsExactly(1, 2, 3);
        assertThat(available("A")).isEqualTo(8);
    }

    @Test
    void doesNotWaitForeverForALockedRow() {
        OrderAccepted event = event(new Line("A", 2));
        TransactionTemplate other = new TransactionTemplate(transactions);
        other.setTimeout(60);

        other.executeWithoutResult(status -> {
            jdbc.sql("SELECT available FROM inventory WHERE sku = 'A' FOR UPDATE").query(Integer.class).single();
            publish(event);
            EventView waiting = awaitStatus(event, EventStatus.RETRYING);
            assertThat(waiting.history().getFirst().reason())
                    .as("lo decide Oracle, sin cortar la conexión")
                    .startsWith("PessimisticLockingFailureException");
        });

        awaitStatus(event, EventStatus.PROCESSED);
        assertThat(available("A")).isEqualTo(8);
    }

    @Test
    void processesOtherEventsWhileOneWaits() {
        OrderAccepted failing = event(new Line("A", 1));
        doThrow(new QueryTimeoutException("simulated")).when(ledger).reserveOnce(argThat(isSame(failing)));
        publish(failing);
        awaitStatus(failing, EventStatus.RETRYING);

        List<OrderAccepted> others = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            others.add(event(new Line("B", 1)));
        }
        others.forEach(this::publish);
        others.forEach(other -> awaitStatus(other, EventStatus.PROCESSED));

        EventView deadLettered = awaitStatus(failing, EventStatus.DEAD_LETTERED);
        assertThat(others).allSatisfy(other -> assertThat(statuses.find(other.eventId()).orElseThrow()
                        .history().getFirst().occurredAt())
                .isBefore(deadLettered.history().getLast().occurredAt()));
    }

    @Test
    void deadLettersTheOriginalMessageAfterThreeRetries() {
        OrderAccepted event = event(new Line("A", 1));
        doThrow(new QueryTimeoutException("simulated")).when(ledger).reserveOnce(argThat(isSame(event)));

        publish(event);

        EventView view = awaitStatus(event, EventStatus.DEAD_LETTERED);
        assertThat(view.attempts()).isEqualTo(4);
        assertThat(view.history()).hasSize(4);
        Message dead = rabbit.receive(DLQ, 5_000);
        assertThat(new String(dead.getBody(), StandardCharsets.UTF_8)).isEqualTo(json(event, 1));
        assertThat(dead.getMessageProperties().getMessageId()).isEqualTo(event.eventId().toString());
        assertThat(dead.getMessageProperties().<Integer>getHeader("x-eirp-attempts")).isEqualTo(4);
        assertThat(dead.getMessageProperties().<String>getHeader("x-eirp-reason")).contains("QueryTimeoutException");
        assertThat(available("A")).isEqualTo(10);
    }

    @Test
    void deadLettersContractViolationsAndContinues() {
        OrderAccepted future = event(new Line("A", 1));
        OrderAccepted valid = event(new Line("A", 1));

        send("order.accepted.v1", "unreadable", "{not json");
        send("order.accepted.v2", future.eventId().toString(), json(future, 2));
        publish(valid);

        awaitStatus(valid, EventStatus.PROCESSED);
        assertThat(awaitStatus(future, EventStatus.DEAD_LETTERED).attempts()).isEqualTo(1);
        await().atMost(LIMIT).until(() -> messagesIn(DLQ) == 2);
        assertThat(available("A")).isEqualTo(9);
    }

    @Test
    void completesTheStatusWhenTheStoreRecovers() {
        OrderAccepted event = event(new Line("A", 2));
        // Más fallos que reintentos: posponer el estado no debe gastar intentos.
        var failures = doThrow(new UnavailableException(new IllegalStateException("simulated")));
        for (int i = 0; i < 4; i++) {
            failures = failures.doThrow(new UnavailableException(new IllegalStateException("simulated")));
        }
        failures.doCallRealMethod().when(statuses).record(argThat(t -> t != null && t.eventId().equals(event.eventId())));

        publish(event);

        EventView view = awaitStatus(event, EventStatus.PROCESSED);
        assertThat(view.attempts()).isEqualTo(1);
        assertThat(view.history()).hasSize(1);
        assertThat(available("A")).isEqualTo(8);
        assertThat(messagesIn(DLQ)).isZero();
    }

    @Test
    void exposesTheEventStatusOverHttp() {
        OrderAccepted event = event(new Line("A", 1));
        publish(event);
        awaitStatus(event, EventStatus.PROCESSED);

        String token = IDENTITY.bearer("operator", "events:read");
        assertThat(http.get().uri("/api/v1/events/{id}", event.eventId()).header("Authorization", token))
                .hasStatusOk()
                .bodyJson()
                .hasPathSatisfying("$.status", status -> status.assertThat().isEqualTo("PROCESSED"))
                .hasPathSatisfying("$.correlationId", id -> id.assertThat().isEqualTo("corr-1"))
                .hasPathSatisfying("$.history[0].attempt", attempt -> attempt.assertThat().isEqualTo(1));
        assertThat(http.get().uri("/api/v1/events/{id}", UUID.randomUUID()).header("Authorization", token))
                .hasStatus(404);
    }

    @Test
    void requiresAValidTokenWithPermission() {
        var uri = "/api/v1/events/" + UUID.randomUUID();
        assertThat(http.get().uri(uri)).hasStatus(401);
        for (String invalid : IDENTITY.invalidBearers("operator", "events:read")) {
            assertThat(http.get().uri(uri).header("Authorization", invalid)).hasStatus(401);
        }
        assertThat(http.get().uri(uri).header("Authorization", IDENTITY.bearer("shop", "orders:write"))).hasStatus(403);
        assertThat(http.get().uri("/actuator/health")).hasStatusOk();
    }

    @Test
    void quarantinesAnEventThatNeverFinishes() {
        OrderAccepted event = event(new Line("A", 1));
        // Un error imprevisto devuelve el mensaje a la cola, igual que una caída del proceso.
        var crashes = doThrow(new IllegalStateException("simulated crash"));
        for (int i = 1; i < 5; i++) {
            crashes = crashes.doThrow(new IllegalStateException("simulated crash"));
        }
        crashes.doCallRealMethod().when(statuses).record(argThat(t -> t != null && t.eventId().equals(event.eventId())));

        publish(event);

        EventView view = awaitStatus(event, EventStatus.DEAD_LETTERED);
        assertThat(view.history().getLast().reason()).isEqualTo("Delivered 6 times without finishing");
        assertThat(rabbit.receive(DLQ, 5_000).getMessageProperties().getMessageId()).isEqualTo(event.eventId().toString());
    }

    @Test
    void keepsDeadLettersHoweverManyTimesTheyAreReturned() {
        rabbit.convertAndSend("", DLQ, "kept");

        for (int i = 0; i < 30; i++) {
            assertThat(returnToQueue(DLQ)).as("delivery %d", i + 1).isTrue();
        }

        assertThat(rabbit.receive(DLQ, 5_000).getBody()).asString().isEqualTo("kept");
    }

    @Test
    void keepsTheHistoryOfEveryReplay() {
        OrderAccepted event = event(new Line("A", 2));
        var failures = doThrow(new QueryTimeoutException("simulated"));
        for (int i = 1; i < 5; i++) {
            failures = failures.doThrow(new QueryTimeoutException("simulated"));
        }
        failures.doCallRealMethod().when(ledger).reserveOnce(argThat(isSame(event)));
        publish(event);
        awaitStatus(event, EventStatus.DEAD_LETTERED);

        rabbit.send("", "order-events.process", MessageBuilder.withBody(json(event, 1).getBytes(StandardCharsets.UTF_8))
                .setHeader("x-eirp-replay", 1)
                .build());

        EventView view = awaitStatus(event, EventStatus.PROCESSED);
        assertThat(view.replays()).isEqualTo(1);
        assertThat(view.attempts()).isEqualTo(2);
        assertThat(view.history()).extracting(HistoryEntry::replay).containsExactly(0, 0, 0, 0, 1, 1);
        assertThat(available("A")).isEqualTo(8);
    }

    @Test
    void keepsEveryAttemptInTheTraceOfTheMessage() {
        OrderAccepted event = event(new Line("A", 1));
        doThrow(new QueryTimeoutException("simulated")).doCallRealMethod()
                .when(ledger).reserveOnce(argThat(isSame(event)));
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";

        publishWithHeader(event, "00-" + traceId + "-00f067aa0ba902b7-01");
        awaitStatus(event, EventStatus.PROCESSED);

        await().atMost(LIMIT).untilAsserted(() -> {
            List<SpanData> attempts = spans.ofTrace(traceId).stream()
                    .filter(span -> span.getAttributes().asMap().toString().contains("eirp.attempt"))
                    .toList();
            assertThat(attempts).extracting(span -> span.getStatus().getStatusCode())
                    .containsExactly(StatusCode.ERROR, StatusCode.UNSET);
            assertThat(attempts).allSatisfy(span -> assertThat(span.getAttributes().asMap().toString())
                    .contains("eirp.event_id=" + event.eventId(), "eirp.correlation_id=corr-1"));
            assertThat(spans.ofTrace(traceId)).as("consultas a Oracle").anySatisfy(span ->
                    assertThat(span.getAttributes().asMap().toString()).containsIgnoringCase("UPDATE inventory"));
        });
        assertThat(spans.ofTrace(traceId).toString()).doesNotContain("CUST-1");
    }

    @Test
    void processesEventsWithoutAUsableTrace() {
        for (String context : new String[] {null, "garbage"}) {
            OrderAccepted event = event(new Line("A", 1));
            publishWithHeader(event, context);
            assertThat(awaitStatus(event, EventStatus.PROCESSED).attempts()).isEqualTo(1);
        }
    }

    @Test
    void measuresACompletedOrderOnce() {
        long before = completed();
        OrderAccepted event = event(new Line("A", 1));

        publish(event);
        awaitStatus(event, EventStatus.PROCESSED);
        ledger.reserveOnce(event);

        assertThat(completed() - before).isEqualTo(1);
        assertThat(metrics.get("eirp.order.completion").tag("outcome", "PROCESSED").timer().max(java.util.concurrent.TimeUnit.SECONDS))
                .as("incluye la espera desde occurredAt").isPositive();
    }

    private long completed() {
        return metrics.find("eirp.order.completion").timers().stream().mapToLong(timer -> timer.count()).sum();
    }

    /** Con una plantilla sin instrumentar: la de la aplicación pondría su propia cabecera. */
    private void publishWithHeader(OrderAccepted event, String traceparent) {
        var message = MessageBuilder.withBody(json(event, 1).getBytes(StandardCharsets.UTF_8))
                .setMessageId(event.eventId().toString());
        if (traceparent != null) {
            message.setHeader("traceparent", traceparent);
        }
        new RabbitTemplate(connections).send("orders.events", "order.accepted.v1", message.build());
    }

    private boolean returnToQueue(String queue) {
        return await().atMost(LIMIT).until(() -> rabbit.execute(channel -> {
            var message = channel.basicGet(queue, false);
            if (message == null) {
                return false;
            }
            // reject cuenta como entrega fallida; nack no, y la prueba no demostraría nada.
            channel.basicReject(message.getEnvelope().getDeliveryTag(), true);
            return true;
        }), returned -> returned);
    }

    private List<Outcome> inParallel(List<OrderAccepted> events) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Outcome> outcomes = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(events.size())) {
            List<Future<Outcome>> results = new ArrayList<>();
            for (OrderAccepted event : events) {
                results.add(threads.submit(() -> {
                    start.await();
                    return ledger.reserveOnce(event);
                }));
            }
            start.countDown();
            for (Future<Outcome> result : results) {
                outcomes.add(result.get());
            }
        }
        return outcomes;
    }

    private EventView awaitStatus(OrderAccepted event, EventStatus status) {
        return await().atMost(LIMIT)
                .until(() -> statuses.find(event.eventId()), view -> view.isPresent() && view.get().status() == status)
                .orElseThrow();
    }

    private int available(String sku) {
        return jdbc.sql("SELECT available FROM inventory WHERE sku = :sku").param("sku", sku).query(Integer.class).single();
    }

    private long messagesIn(String queue) {
        return rabbit.execute(channel -> channel.messageCount(queue));
    }

    private void publish(OrderAccepted event) {
        send("order.accepted.v1", event.eventId().toString(), json(event, 1));
    }

    private void send(String routingKey, String messageId, String body) {
        rabbit.send("orders.events", routingKey, MessageBuilder.withBody(body.getBytes(StandardCharsets.UTF_8))
                .setMessageId(messageId)
                .setContentType("application/json")
                .build());
    }

    private static ArgumentMatcher<OrderAccepted> isSame(OrderAccepted expected) {
        return actual -> actual != null && actual.eventId().equals(expected.eventId());
    }

    private static OrderAccepted event(Line... lines) {
        return new OrderAccepted(UUID.randomUUID(), "corr-1", Instant.parse("2026-12-29T10:00:00Z"), UUID.randomUUID(), List.of(lines));
    }

    private static String json(OrderAccepted event, int version) {
        String lines = event.lines().stream()
                .map(line -> "{\"sku\":\"%s\",\"quantity\":%d}".formatted(line.sku(), line.quantity()))
                .collect(Collectors.joining(","));
        return """
                {"eventId":"%s","eventType":"OrderAccepted","schemaVersion":%d,"occurredAt":"2026-12-29T10:00:00Z",\
                "correlationId":"%s","data":{"orderId":"%s","customerId":"CUST-1","lines":[%s]}}"""
                .formatted(event.eventId(), version, event.correlationId(), event.orderId(), lines);
    }
}
