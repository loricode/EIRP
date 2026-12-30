package com.eirp.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.eirp.operations.application.AuditLog;
import com.eirp.operations.application.FailureStore;
import com.eirp.operations.application.ReplayRelay;
import com.eirp.operations.application.ReplayTracking;
import com.eirp.testing.RecordedSpans;
import com.eirp.testing.TestIdentityServer;
import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.MountableFile;

/** Los procesos periódicos están desactivados: cada prueba decide cuándo se publica y cuándo se comprueba. */
@Tag("integration")
@AutoConfigureMockMvc
@AutoConfigureTracing
@Import(RecordedSpans.class)
@SpringBootTest(properties = {
    "eirp.replay.enabled=false", "eirp.catalog.enabled=false", "eirp.incidents.enabled=false", "TELEMETRY_ENABLED=false"
})
class OperationsIntegrationTest {

    private static final String DLQ = "order-events.dlq";
    private static final String PROCESSOR_QUEUE = "order-events.process";
    private static final Duration LIMIT = Duration.ofSeconds(20);
    private static final String OWNER_PASSWORD = "owner1";

    static final OracleContainer ORACLE = new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
            // Con el equipo cargado supera el minuto que se espera por defecto.
            .withStartupTimeout(java.time.Duration.ofMinutes(3))
            .withEnv(Map.of(
                    "ORDERS_DB_PASSWORD", "orders1",
                    "FULFILLMENT_DB_PASSWORD", "fulfillment1",
                    "OPERATIONS_OWNER_DB_PASSWORD", OWNER_PASSWORD,
                    "OPERATIONS_DB_PASSWORD", "app1"))
            // El mismo script que usa el entorno real, para probar también sus permisos.
            .withCopyFileToContainer(
                    MountableFile.forHostPath("../../infra/oracle/01-create-users.sh", 0755),
                    "/container-entrypoint-initdb.d/01-create-users.sh");

    @ServiceConnection
    static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.2-management-alpine");

    static final TestIdentityServer IDENTITY = new TestIdentityServer();
    static final Map<String, String> PROCESSOR_STATUSES = new ConcurrentHashMap<>();
    static final Set<String> PROCESSOR_TOKENS = ConcurrentHashMap.newKeySet();
    static volatile boolean processorAvailable = true;

    static final String OPERATOR = IDENTITY.bearer("olga", "failures:read", "failures:operate");
    static final String VIEWER = IDENTITY.bearer("victor", "failures:read");
    static final String AUDITOR = IDENTITY.bearer("ada", "audit:read");

    static {
        ORACLE.start();
        RABBIT.start();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        IDENTITY.register(registry);
        String processor = startProcessor();
        registry.add("spring.datasource.url", ORACLE::getJdbcUrl);
        registry.add("spring.datasource.password", () -> "app1");
        registry.add("spring.flyway.password", () -> OWNER_PASSWORD);
        registry.add("eirp.event-processor.url", () -> processor);
        registry.add("spring.security.oauth2.client.provider.identity.token-uri", () -> processor + "/token");
        registry.add("spring.security.oauth2.client.registration.event-processor.client-secret", () -> "secret");
    }

    @Autowired
    MockMvcTester http;

    @Autowired
    RabbitTemplate rabbit;

    @Autowired
    AmqpAdmin amqp;

    @Autowired
    ReplayRelay relay;

    @Autowired
    ReplayTracking tracking;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    JdbcClient app;

    @Autowired
    RecordedSpans.Reader spans;

    @Autowired
    ConnectionFactory connections;

    @MockitoSpyBean
    AuditLog audit;

    @MockitoSpyBean
    FailureStore failures;

    private final JdbcClient owner = JdbcClient.create(
            new DriverManagerDataSource(ORACLE.getJdbcUrl(), "OPERATIONS_OWNER", OWNER_PASSWORD));

    @BeforeEach
    void reset() {
        amqp.declareQueue(new Queue(PROCESSOR_QUEUE));
        amqp.purgeQueue(PROCESSOR_QUEUE);
        for (String table : new String[] {"audit_entry", "replay", "failed_event"}) {
            owner.sql("DELETE FROM " + table).update();
        }
        PROCESSOR_STATUSES.clear();
        processorAvailable = true;
    }

    @Test
    void turnsADeadLetterIntoAFailure() {
        UUID event = UUID.randomUUID();
        String id = fail(event);

        MvcTestResult detail = get(OPERATOR, "/api/v1/failures/" + id);
        assertThat(read(detail, "$.failure.eventId")).isEqualTo(event.toString());
        assertThat(read(detail, "$.failure.state")).isEqualTo("OPEN");
        assertThat(read(detail, "$.failure.attempts")).isEqualTo("4");
        assertThat(read(detail, "$.failure.reason")).isEqualTo("database down");
        assertThat(read(detail, "$.failure.correlationId")).isEqualTo("corr-1");
        assertThat(read(detail, "$.payload")).isEqualTo(body(event));
    }

    @Test
    void answersInTimeWhenAnotherOperatorHoldsTheFailure() {
        String id = fail(UUID.randomUUID());
        TransactionTemplate other = new TransactionTemplate(transaction.getTransactionManager());
        other.setTimeout(60);
        other.executeWithoutResult(status -> {
            app.sql("SELECT state FROM failed_event WHERE failure_id = :id FOR UPDATE").param("id", id)
                    .query(String.class).single();
            long start = System.nanoTime();
            assertThat(java.util.concurrent.CompletableFuture.supplyAsync(() -> discard(OPERATOR, "test", id)).join())
                    .hasStatus(503);
            // Antes de los 5 s que tardaría en cortarse la conexión.
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(4_500));
        });

        assertThat(discard(OPERATOR, "test", id).getResponse().getStatus()).isBetween(200, 204);
    }

    @Test
    void ignoresCopiesOfAKnownFailure() {
        UUID event = UUID.randomUUID();
        String id = fail(event);
        sendDeadLetter(event, 0, "a copy");
        fail(UUID.randomUUID()); // Se procesa en orden: al verlo, la copia ya se trató.

        assertThat(count("failed_event")).isEqualTo(2);
        assertThat(reasonOf(id)).isEqualTo("database down");
    }

    @Test
    void keepsUnreadableMessagesByteByByte() {
        byte[] garbage = {(byte) 0xff, 0, 1, (byte) 0x80, '{'};
        rabbit.send("", DLQ, MessageBuilder.withBody(garbage).setHeader("x-last-death-reason", "delivery_limit").build());
        await().atMost(LIMIT).until(() -> count("failed_event") == 1);

        String id = read(get(OPERATOR, "/api/v1/failures"), "$.items[0].id");
        MvcTestResult detail = get(OPERATOR, "/api/v1/failures/" + id);
        assertThat(Base64.getDecoder().decode(read(detail, "$.payloadBase64"))).isEqualTo(garbage);
        assertThat(read(detail, "$.failure.reason")).isEqualTo("Moved by the broker: delivery_limit");

        assertThat(read(replay(OPERATOR, "try again", id), "$.results[0].accepted")).isEqualTo("true");
        assertThat(relay.publishBatch(10).published()).isEqualTo(1);
        assertThat(rabbit.receive(PROCESSOR_QUEUE, 5_000).getBody()).isEqualTo(garbage);
        assertThat(tracking.checkBatch(10)).isZero();
    }

    @Test
    void keepsTheMessageUntilTheDatabaseRecovers() {
        doThrow(new DataAccessResourceFailureException("simulated"))
                .doThrow(new DataAccessResourceFailureException("simulated"))
                .doCallRealMethod()
                .when(failures).insertIfAbsent(any(), any());

        fail(UUID.randomUUID());

        assertThat(count("failed_event")).isEqualTo(1);
    }

    @Test
    void pagesAreStableWhileNewFailuresArrive() {
        List<String> existing = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            existing.addFirst(fail(UUID.randomUUID()));
        }

        MvcTestResult first = get(VIEWER, "/api/v1/failures?state=OPEN&limit=2");
        fail(UUID.randomUUID());
        MvcTestResult second = get(VIEWER, "/api/v1/failures?state=OPEN&limit=2&before=" + read(first, "$.next"));
        MvcTestResult third = get(VIEWER, "/api/v1/failures?state=OPEN&limit=2&before=" + read(second, "$.next"));

        List<String> seen = new ArrayList<>();
        List.of(first, second, third).forEach(page -> seen.addAll(ids(page)));
        assertThat(seen).containsExactlyElementsOf(existing);
        assertThat(read(third, "$.next")).isEqualTo("null");
        assertThat(ids(get(VIEWER, "/api/v1/failures?state=RESOLVED"))).isEmpty();
        assertThat(get(VIEWER, "/api/v1/failures?limit=101")).hasStatus(400);
        assertThat(get(VIEWER, "/api/v1/failures?state=NOPE")).hasStatus(400);
    }

    @Test
    void replaysTheOriginalMessageUntilItIsResolved() {
        UUID event = UUID.randomUUID();
        String id = fail(event);

        MvcTestResult response = replay(OPERATOR, "database restored", id);

        assertThat(response).hasStatus(202);
        assertThat(read(response, "$.results[0].state")).isEqualTo("REPLAY_REQUESTED");
        assertThat(relay.publishBatch(10)).isEqualTo(new ReplayRelay.Batch(1, 0, null));
        Message published = rabbit.receive(PROCESSOR_QUEUE, 5_000);
        assertThat(published.getBody()).asString(StandardCharsets.UTF_8).isEqualTo(body(event));
        assertThat(published.getMessageProperties().<Integer>getHeader("x-eirp-replay")).isEqualTo(1);
        assertThat(published.getMessageProperties().getHeaders()).doesNotContainKeys("x-eirp-attempt", "x-eirp-attempts");

        assertThat(tracking.checkBatch(10)).as("todavía sin resultado").isZero();
        assertThat(stateOf(id)).isEqualTo("REPLAYING");
        PROCESSOR_STATUSES.put(event.toString(), "PROCESSED");
        assertThat(tracking.checkBatch(10)).isEqualTo(1);

        MvcTestResult detail = get(VIEWER, "/api/v1/failures/" + id);
        assertThat(read(detail, "$.failure.state")).isEqualTo("RESOLVED");
        assertThat(read(detail, "$.failure.outcome")).isEqualTo("PROCESSED");
        assertThat(read(detail, "$.replays[0].requestedBy")).isEqualTo("olga");
        assertThat(read(detail, "$.replays[0].reason")).isEqualTo("database restored");
        assertThat(read(detail, "$.replays[0].outcome")).isEqualTo("PROCESSED");
        assertThat(PROCESSOR_TOKENS).as("credenciales del servicio").containsExactly("Bearer service-token");
    }

    @Test
    void reopensTheSameFailureWhenTheReplayFails() {
        UUID event = UUID.randomUUID();
        String id = fail(event);
        replay(OPERATOR, "first try", id);
        relay.publishBatch(10);

        sendDeadLetter(event, 0, "late copy of the first failure");
        sendDeadLetter(event, 1, "still down");
        await().atMost(LIMIT).until(() -> stateOf(id).equals("OPEN"));

        assertThat(reasonOf(id)).isEqualTo("still down");
        assertThat(count("failed_event")).isEqualTo(1);
        replay(OPERATOR, "second try", id);
        MvcTestResult detail = get(VIEWER, "/api/v1/failures/" + id);
        assertThat(read(detail, "$.replays[0].outcome")).isEqualTo("FAILED");
        assertThat(read(detail, "$.replays[1].number")).isEqualTo("2");
    }

    @Test
    void acceptsOneOfTwoSimultaneousReplays() throws Exception {
        String id = fail(UUID.randomUUID());
        int requests = 6;
        CountDownLatch start = new CountDownLatch(1);
        List<String> accepted = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(requests)) {
            List<Future<MvcTestResult>> responses = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                responses.add(threads.submit(() -> {
                    start.await();
                    return replay(OPERATOR, "at once", id);
                }));
            }
            start.countDown();
            for (Future<MvcTestResult> response : responses) {
                accepted.add(read(response.get(), "$.results[0].accepted"));
                assertThat(read(response.get(), "$.results[0].state")).isEqualTo("REPLAY_REQUESTED");
            }
        }

        assertThat(accepted).filteredOn("true"::equals).hasSize(1);
        assertThat(count("audit_entry")).isEqualTo(1);
        assertThat(relay.publishBatch(10).published()).isEqualTo(1);
    }

    @Test
    void replaysWhatItCanAndExplainsTheRest() {
        String open = fail(UUID.randomUUID());
        String discarded = fail(UUID.randomUUID());
        String unknown = UUID.randomUUID().toString();
        assertThat(discard(OPERATOR, "obsolete", discarded)).hasStatusOk();

        MvcTestResult response = replay(OPERATOR, "retry", open, discarded, unknown);

        assertThat(this.<List<Boolean>>value(response, "$.results[?(@.failureId=='" + open + "')].accepted")).containsExactly(true);
        assertThat(this.<List<String>>value(response, "$.results[?(@.failureId=='" + discarded + "')].error"))
                .containsExactly("A failure in state DISCARDED cannot be replayed");
        assertThat(this.<List<String>>value(response, "$.results[?(@.failureId=='" + unknown + "')].error"))
                .containsExactly("The failure does not exist");
    }

    @Test
    void rejectsReplaysWithoutReasonOrOutsideTheLimits() {
        String id = fail(UUID.randomUUID());
        String[] tooMany = new String[101];
        Arrays.setAll(tooMany, i -> UUID.randomUUID().toString());

        assertThat(replay(OPERATOR, "", id)).hasStatus(400);
        assertThat(replay(OPERATOR, "x".repeat(501), id)).hasStatus(400);
        assertThat(replay(OPERATOR, "reason")).hasStatus(400);
        assertThat(replay(OPERATOR, "reason", tooMany)).hasStatus(400);
        assertThat(stateOf(id)).isEqualTo("OPEN");
    }

    @Test
    void keepsAcceptedReplaysPendingWhenTheyCannotBePublished() {
        String id = fail(UUID.randomUUID());
        replay(OPERATOR, "retry", id);
        amqp.deleteQueue(PROCESSOR_QUEUE);

        assertThat(relay.publishBatch(10).failed()).isEqualTo(1);
        assertThat(stateOf(id)).isEqualTo("REPLAY_REQUESTED");

        amqp.declareQueue(new Queue(PROCESSOR_QUEUE));
        assertThat(relay.publishBatch(10).published()).isEqualTo(1);
    }

    @Test
    void publishesTheSameReplayAgainWhenTheServiceDiesBeforeCommitting() {
        String id = fail(UUID.randomUUID());
        replay(OPERATOR, "retry", id);
        transaction.executeWithoutResult(status -> {
            relay.publishBatch(10);
            status.setRollbackOnly();
        });

        assertThat(relay.publishBatch(10).published()).isEqualTo(1);
        for (int copy = 0; copy < 2; copy++) {
            assertThat(rabbit.receive(PROCESSOR_QUEUE, 5_000).getMessageProperties().<Integer>getHeader("x-eirp-replay"))
                    .isEqualTo(1);
        }
    }

    @Test
    void waitsForTheProcessorToComeBack() {
        UUID event = UUID.randomUUID();
        String id = fail(event);
        replay(OPERATOR, "retry", id);
        relay.publishBatch(10);
        PROCESSOR_STATUSES.put(event.toString(), "REJECTED");
        processorAvailable = false;

        assertThatThrownBy(() -> tracking.checkBatch(10)).hasMessageContaining("Event processor unavailable");
        assertThat(stateOf(id)).isEqualTo("REPLAYING");

        processorAvailable = true;
        assertThat(tracking.checkBatch(10)).isEqualTo(1);
        assertThat(stateOf(id)).isEqualTo("RESOLVED");
    }

    @Test
    void discardsForGood() {
        String id = fail(UUID.randomUUID());

        assertThat(discard(OPERATOR, " ", id)).hasStatus(400);
        assertThat(discard(OPERATOR, "duplicated by the client", id)).hasStatusOk();

        assertThat(discard(OPERATOR, "again", id)).hasStatus(409);
        assertThat(discard(OPERATOR, "unknown", UUID.randomUUID().toString())).hasStatus(404);
        assertThat(stateOf(id)).isEqualTo("DISCARDED");
        assertThat(count("audit_entry")).isEqualTo(1);
    }

    @Test
    void auditsEveryDecision() {
        String[] ids = {fail(UUID.randomUUID()), fail(UUID.randomUUID()), fail(UUID.randomUUID())};
        replay(OPERATOR, "network restored", ids);

        MvcTestResult all = get(AUDITOR, "/api/v1/audit");
        assertThat(this.<List<String>>value(all, "$.items[*].failureId")).containsExactlyInAnyOrder(ids);
        assertThat(this.<List<String>>value(all, "$.items[*].operatorName")).containsOnly("olga");
        assertThat(this.<List<String>>value(all, "$.items[*].operatorId")).containsOnly("id-of-olga");
        assertThat(this.<List<String>>value(all, "$.items[*].reason")).containsOnly("network restored");
        assertThat(this.<List<String>>value(get(AUDITOR, "/api/v1/audit?failureId=" + ids[1]), "$.items[*].failureId"))
                .containsExactly(ids[1]);
    }

    @Test
    void appliesNoDecisionWithoutItsAuditEntry() {
        String id = fail(UUID.randomUUID());
        doThrow(new DataAccessResourceFailureException("simulated")).when(audit).append(any(), any(), any(), any(), any());

        assertThat(replay(OPERATOR, "retry", id)).hasStatus(503);
        assertThat(discard(OPERATOR, "retry", id)).hasStatus(503);

        assertThat(stateOf(id)).isEqualTo("OPEN");
        assertThat(count("replay")).isZero();
    }

    @Test
    void theApplicationCannotAlterTheAudit() {
        discard(OPERATOR, "obsolete", fail(UUID.randomUUID()));

        for (String statement : List.of(
                "UPDATE audit_entry SET operator_name = 'nobody'", "DELETE FROM audit_entry",
                "TRUNCATE TABLE audit_entry", "DROP TABLE audit_entry")) {
            assertThatThrownBy(() -> app.sql(statement).update()).as(statement)
                    .rootCause().hasMessageMatching("(?s).*ORA-(01031|41900|00942).*");
        }
        assertThat(count("audit_entry")).isEqualTo(1);
    }

    @Test
    void appliesThePermissionsOfEachRole() {
        String id = fail(UUID.randomUUID());
        String failure = "/api/v1/failures/" + id;

        assertThat(http.get().uri(failure)).hasStatus(401);
        for (String invalid : IDENTITY.invalidBearers("olga", "failures:read")) {
            assertThat(get(invalid, failure)).hasStatus(401);
        }
        assertThat(get(AUDITOR, failure)).hasStatus(403);
        assertThat(get(OPERATOR, "/api/v1/audit")).hasStatus(403);
        assertThat(replay(VIEWER, "retry", id)).hasStatus(403);
        assertThat(discard(VIEWER, "retry", id)).hasStatus(403);
        assertThat(read(get(VIEWER, failure), "$.payload")).isEqualTo("null");
        assertThat(read(get(VIEWER, failure), "$.payloadBase64")).isEqualTo("null");
        assertThat(stateOf(id)).isEqualTo("OPEN");
        assertThat(http.get().uri("/actuator/health")).hasStatusOk();
    }

    @Test
    void exposesMetrics() {
        fail(UUID.randomUUID());
        replay(OPERATOR, "retry", fail(UUID.randomUUID()));
        String token = IDENTITY.bearer("prometheus", "metrics:read");

        assertThat(read(get(token, "/actuator/metrics/eirp.failures.open"), "$.measurements[0].value")).isEqualTo("1.0");
        assertThat(Double.parseDouble(read(get(token, "/actuator/metrics/eirp.replays.oldest.age"), "$.measurements[0].value")))
                .isPositive();
    }

    @Test
    void linksAReplayToTheTraceOfTheFailure() {
        String firstTrace = "4bf92f3577b34da6a3ce929d0e0e4736";
        String secondTrace = "5bf92f3577b34da6a3ce929d0e0e4736";
        UUID event = UUID.randomUUID();
        sendDeadLetterInTrace(event, 0, firstTrace);
        await().atMost(LIMIT).until(() -> count("failed_event") == 1);
        String id = read(get(VIEWER, "/api/v1/failures"), "$.items[0].id");
        assertThat(traceOf(id)).isEqualTo(firstTrace);
        spans.clear();

        replay(OPERATOR, "retry", id);
        assertThat(traceOf(id)).as("decidir no cambia la traza del fallo").isEqualTo(firstTrace);
        relay.publishBatch(10);

        SpanData publish = spans.all().stream()
                .filter(span -> span.getName().equals("replay publish")).findFirst().orElseThrow();
        assertThat(publish.getLinks()).extracting(link -> link.getSpanContext().getTraceId()).containsExactly(firstTrace);
        assertThat(publish.getAttributes().asMap().toString()).contains("eirp.correlation_id=corr-1");
        assertThat(spans.ofTrace(publish.getTraceId())).extracting(SpanData::getName)
                .anyMatch(name -> name.contains("/api/v1/failures/replays"));
        assertThat(rabbit.receive(PROCESSOR_QUEUE, 5_000).getMessageProperties().<String>getHeader("traceparent"))
                .contains(publish.getTraceId());

        sendDeadLetterInTrace(event, 1, secondTrace);
        await().atMost(LIMIT).until(() -> stateOf(id).equals("OPEN"));
        assertThat(traceOf(id)).as("ahora falló en otra traza").isEqualTo(secondTrace);
    }

    @Test
    void notifiesOnlyConfirmedChangesAndWithoutTheirData() {
        // No se borra sola: cada lectura con espera es un consumidor que llega y se va.
        Queue console = new Queue("console-test", true, false, false);
        amqp.declareQueue(console);
        amqp.declareBinding(new Binding(
                console.getName(), Binding.DestinationType.QUEUE, "operations.changes", "", null));
        while (rabbit.receive(console.getName(), 600) != null) {
            // Avisos de las pruebas anteriores que aún se estaban juntando.
        }
        String id = fail(UUID.randomUUID());
        assertThat(new String(rabbit.receive(console.getName(), 5_000).getBody(), StandardCharsets.UTF_8))
                .isIn("{\"changes\":[{\"type\":\"failure\",\"id\":\"" + id + "\"}]}",
                        "{\"changes\":[{\"id\":\"" + id + "\",\"type\":\"failure\"}]}");

        doThrow(new DataAccessResourceFailureException("simulated")).when(audit).append(any(), any(), any(), any(), any());
        assertThat(replay(OPERATOR, "retry", id)).hasStatus(503);
        assertThat(rabbit.receive(console.getName(), 1_500)).as("la decisión se deshizo").isNull();
        amqp.deleteQueue(console.getName());
    }

    @Test
    void showsAndReplaysFailuresWithoutAKnownTrace() {
        sendDeadLetterInTrace(UUID.randomUUID(), 0, null);
        await().atMost(LIMIT).until(() -> count("failed_event") == 1);
        String id = read(get(VIEWER, "/api/v1/failures"), "$.items[0].id");

        assertThat(traceOf(id)).isEqualTo("null");
        replay(OPERATOR, "retry", id);
        owner.sql("UPDATE replay SET trace_context = NULL").update();
        assertThat(relay.publishBatch(10).published()).isEqualTo(1);
    }

    private String traceOf(String id) {
        return read(get(VIEWER, "/api/v1/failures/" + id), "$.traceId");
    }

    /** Con una plantilla sin instrumentar: la de la aplicación pondría su propia cabecera. */
    private void sendDeadLetterInTrace(UUID event, int replay, String traceId) {
        var message = MessageBuilder.withBody(body(event).getBytes(StandardCharsets.UTF_8))
                .setHeader("x-eirp-replay", replay);
        if (traceId != null) {
            message.setHeader("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01");
        }
        new RabbitTemplate(connections).send("", DLQ, message.build());
    }

    /** Envía un evento a la DLQ y devuelve el identificador del fallo creado. */
    private String fail(UUID event) {
        sendDeadLetter(event, 0, "database down");
        return await().atMost(LIMIT).until(
                () -> owner.sql("SELECT failure_id FROM failed_event WHERE event_id = :id")
                        .param("id", event.toString()).query(String.class).optional(),
                Optional::isPresent).orElseThrow();
    }

    private void sendDeadLetter(UUID event, int replay, String reason) {
        var message = MessageBuilder.withBody(body(event).getBytes(StandardCharsets.UTF_8))
                .setContentType("application/json")
                .setMessageId(event.toString())
                .setHeader("x-eirp-attempts", 4)
                .setHeader("x-eirp-reason", reason);
        rabbit.send("", DLQ, (replay == 0 ? message : message.setHeader("x-eirp-replay", replay)).build());
    }

    private static String body(UUID event) {
        return "{\"eventId\":\"" + event + "\",\"correlationId\":\"corr-1\",\"note\":\"ñ\"}";
    }

    private MvcTestResult get(String token, String uri) {
        return http.get().uri(uri).header("Authorization", token).exchange();
    }

    private MvcTestResult replay(String token, String reason, String... ids) {
        String list = List.of(ids).stream().map(id -> '"' + id + '"').collect(Collectors.joining(","));
        return post(token, "/api/v1/failures/replays", "{\"failureIds\":[" + list + "],\"reason\":\"" + reason + "\"}");
    }

    private MvcTestResult discard(String token, String reason, String id) {
        return post(token, "/api/v1/failures/" + id + "/discard", "{\"reason\":\"" + reason + "\"}");
    }

    private MvcTestResult post(String token, String uri, String json) {
        return http.post().uri(uri).header("Authorization", token)
                .contentType(MediaType.APPLICATION_JSON).content(json).exchange();
    }

    private String stateOf(String id) {
        return owner.sql("SELECT state FROM failed_event WHERE failure_id = :id").param("id", id).query(String.class).single();
    }

    private String reasonOf(String id) {
        return owner.sql("SELECT reason FROM failed_event WHERE failure_id = :id").param("id", id).query(String.class).single();
    }

    private int count(String table) {
        return owner.sql("SELECT COUNT(*) FROM " + table).query(Integer.class).single();
    }

    private List<String> ids(MvcTestResult page) {
        return value(page, "$.items[*].id");
    }

    private String read(MvcTestResult response, String path) {
        return String.valueOf(this.<Object>value(response, path));
    }

    private <T> T value(MvcTestResult response, String path) {
        try {
            return JsonPath.read(response.getResponse().getContentAsString(StandardCharsets.UTF_8), path);
        } catch (UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Sustituye al procesador y al punto de emisión de tokens. */
    private static String startProcessor() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/token", exchange -> respond(exchange, 200,
                    "{\"access_token\":\"service-token\",\"token_type\":\"Bearer\",\"expires_in\":300}"));
            server.createContext("/api/v1/events/", exchange -> {
                PROCESSOR_TOKENS.add(exchange.getRequestHeaders().getFirst("Authorization"));
                String path = exchange.getRequestURI().getPath();
                String status = PROCESSOR_STATUSES.get(path.substring(path.lastIndexOf('/') + 1));
                respond(exchange, !processorAvailable ? 503 : status == null ? 404 : 200, "{\"status\":\"" + status + "\"}");
            });
            server.start();
            return "http://127.0.0.1:" + server.getAddress().getPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
