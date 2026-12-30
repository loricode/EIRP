package com.eirp.gateway;

import static com.eirp.gateway.StubService.answer;
import static com.eirp.gateway.StubService.sleep;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.eirp.testing.RecordedSpans;
import com.eirp.testing.TestIdentityServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker.State;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Con servicios simulados y plazos cortos. Cada prueba usa clientes nuevos: así empieza con su límite intacto. */
@AutoConfigureTracing
@Import(RecordedSpans.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "TELEMETRY_ENABLED=false",
    "spring.http.clients.read-timeout=1s",
    "eirp.gateway.max-concurrent-calls=5",
    "eirp.gateway.max-body-size=10KB",
    "eirp.gateway.upload-timeout=1s",
    "eirp.gateway.breaker.window=10",
    "eirp.gateway.breaker.minimum-calls=6",
    "eirp.gateway.breaker.slow-call=600ms",
    "eirp.gateway.breaker.open-for=1s",
    "eirp.limits.standard.per-second=50",
    "eirp.limits.standard.burst=100",
    "eirp.limits.clients.small.per-second=1",
    "eirp.limits.clients.small.burst=3"
})
class GatewayTest {

    static final TestIdentityServer IDENTITY = new TestIdentityServer();
    static final StubService ORDERS = new StubService();
    static final StubService EVENTS = new StubService();
    static final StubService OPERATIONS = new StubService();
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final String ORDER = "{\"customerId\":\"CUST-1\"}";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        IDENTITY.register(registry);
        registry.add("eirp.gateway.destinations.order-service.url", ORDERS::url);
        registry.add("eirp.gateway.destinations.event-processor.url", EVENTS::url);
        registry.add("eirp.gateway.destinations.operations-service.url", OPERATIONS::url);
    }

    @LocalServerPort
    int port;

    @Autowired
    CircuitBreakerRegistry breakers;

    @Autowired
    MeterRegistry metrics;

    @Autowired
    RecordedSpans.Reader spans;

    private final String token = IDENTITY.bearer("client-" + UUID.randomUUID(), "orders:write");

    @BeforeEach
    void reset() {
        List.of(ORDERS, EVENTS, OPERATIONS).forEach(StubService::reset);
        breakers.getAllCircuitBreakers().forEach(breaker -> breaker.reset());
        spans.clear();
    }

    @Test
    void forwardsRequestsAndResponsesUnchanged() throws Exception {
        Map<String, String> seen = new ConcurrentHashMap<>();
        ORDERS.behaviour = exchange -> {
            seen.put("uri", exchange.getRequestMethod() + " " + exchange.getRequestURI());
            seen.put("body", new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            for (String header : List.of("Authorization", "Idempotency-Key", "X-Correlation-Id")) {
                seen.put(header, exchange.getRequestHeaders().getFirst(header));
            }
            exchange.getResponseHeaders().add("Location", "/api/v1/orders/7");
            exchange.getResponseHeaders().add("X-Correlation-Id", "corr-1");
            answer(exchange, 202, "{\"orderId\":7}");
        };

        HttpResponse<String> response = send(post(token).header("X-Correlation-Id", "corr-1"));

        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(response.body()).isEqualTo("{\"orderId\":7}");
        assertThat(response.headers().firstValue("Location")).contains("/api/v1/orders/7");
        assertThat(response.headers().firstValue("X-Correlation-Id")).contains("corr-1");
        assertThat(seen).containsAllEntriesOf(Map.of(
                "uri", "POST /api/v1/orders", "body", ORDER, "Authorization", token,
                "Idempotency-Key", "key", "X-Correlation-Id", "corr-1"));
        assertThat(spans.all()).as("se encuentra con el identificador del cliente").anySatisfy(span ->
                assertThat(span.getAttributes().asMap().toString()).contains("eirp.correlation_id=corr-1"));

        ORDERS.behaviour = exchange -> answer(exchange, 400, "{\"violations\":[]}");
        HttpResponse<String> invalid = send(post(token));
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(invalid.body()).isEqualTo("{\"violations\":[]}");
    }

    @Test
    void sendsEachPathToItsService() throws Exception {
        assertThat(send(get("/api/v1/events/1", token)).statusCode()).isEqualTo(200);
        assertThat(send(get("/api/v1/failures?limit=5", token)).statusCode()).isEqualTo(200);
        assertThat(send(get("/api/v1/failures/3", token)).statusCode()).isEqualTo(200);
        assertThat(send(get("/api/v1/audit?failureId=3", token)).statusCode()).isEqualTo(200);

        assertThat(EVENTS.received).hasValue(1);
        assertThat(OPERATIONS.received).hasValue(3);
        assertThat(ORDERS.received).hasValue(0);
    }

    @Test
    void doesNotExposeAnythingElse() throws Exception {
        String metricsReader = IDENTITY.bearer("metrics", "metrics:read");
        for (String path : List.of("/", "/api/v2/orders", "/api/v1/unknown", "/actuator/env", "/order-service/actuator")) {
            assertThat(send(get(path, metricsReader)).statusCode()).as(path).isEqualTo(404);
        }
        for (String path : List.of("/api/v1/orders/..%2F..%2F..%2Factuator%2Fprometheus", "/api/v1/orders/%2e%2e/%2e%2e/actuator/prometheus",
                "/api/v1/orders/..;/actuator")) {
            assertThat(send(get(path, metricsReader)).statusCode()).as(path).isIn(400, 404);
        }
        assertThat(ORDERS.received.get() + EVENTS.received.get() + OPERATIONS.received.get()).isZero();
    }

    @Test
    void rejectsInvalidTokensWithoutCallingTheService() throws Exception {
        for (String invalid : IDENTITY.invalidBearers("shop", "orders:write")) {
            assertThat(send(post(invalid)).statusCode()).isEqualTo(401);
        }
        assertThat(send(HttpRequest.newBuilder(uri("/api/v1/orders"))).statusCode()).isEqualTo(401);
        assertThat(send(HttpRequest.newBuilder(uri("/actuator/prometheus"))).statusCode()).isEqualTo(401);
        assertThat(send(get("/actuator/prometheus", token)).statusCode()).isEqualTo(403);
        assertThat(send(HttpRequest.newBuilder(uri("/actuator/health"))).statusCode()).isEqualTo(200);
        assertThat(ORDERS.received).hasValue(0);
    }

    @Test
    void limitsEachClientSeparately() throws Exception {
        String small = IDENTITY.bearer("small", "orders:write");
        List<Integer> statuses = new ArrayList<>();
        HttpResponse<String> last = null;
        for (int i = 0; i < 6; i++) {
            last = send(post(small));
            statuses.add(last.statusCode());
        }

        assertThat(statuses).startsWith(200, 200, 200).endsWith(429, 429);
        assertThat(ORDERS.received.get()).isEqualTo((int) statuses.stream().filter(status -> status == 200).count());
        assertThat(last.body()).contains("\"reason\":\"rate_limited\"");
        assertThat(send(post(token)).statusCode()).as("otro cliente").isEqualTo(200);

        TimeUnit.SECONDS.sleep(Integer.parseInt(last.headers().firstValue("Retry-After").orElseThrow()));
        assertThat(send(post(small)).statusCode()).as("tras esperar").isEqualTo(200);
    }

    @Test
    void answersInTimeWhenTheServiceDoesNot() throws Exception {
        ORDERS.behaviour = exchange -> {
            sleep(3_000);
            answer(exchange, 202, "{}");
        };

        long start = System.nanoTime();
        HttpResponse<String> response = send(post(token));

        assertThat(response.statusCode()).isEqualTo(504);
        assertThat(response.body()).contains("may have completed", "same Idempotency-Key");
        assertThat(response.headers().firstValue("Retry-After")).isEmpty();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));
        assertThat(ORDERS.received).as("no se repite").hasValue(1);
    }

    @Test
    void reportsAnInterruptedAnswerAsUncertain() throws Exception {
        ORDERS.behaviour = com.sun.net.httpserver.HttpExchange::close;

        HttpResponse<String> response = send(post(token));

        assertThat(response.statusCode()).isEqualTo(502);
        assertThat(response.body()).contains("may have completed");
        assertThat(ORDERS.received).as("no se repite").hasValue(1);

        // Algunos clientes HTTP repiten solos las consultas interrumpidas y los 503 con Retry-After.
        EVENTS.behaviour = com.sun.net.httpserver.HttpExchange::close;
        assertThat(send(get("/api/v1/events/1", token)).statusCode()).isEqualTo(502);
        EVENTS.behaviour = exchange -> {
            exchange.getResponseHeaders().add("Retry-After", "1");
            answer(exchange, 503, "{}");
        };
        assertThat(send(get("/api/v1/events/1", token)).statusCode()).isEqualTo(503);
        assertThat(EVENTS.received).as("tampoco las consultas").hasValue(2);
    }

    @Test
    void stopsCallingAFailingServiceAndRecoversByItself() throws Exception {
        ORDERS.behaviour = exchange -> answer(exchange, 500, "{}");
        for (int i = 0; i < 6; i++) {
            assertThat(send(post(token)).statusCode()).isEqualTo(500);
        }
        ORDERS.reset();

        long start = System.nanoTime();
        HttpResponse<String> rejected = send(post(token));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(100));
        assertThat(rejected.statusCode()).isEqualTo(503);
        assertThat(rejected.headers().firstValue("Retry-After")).contains("1");
        assertThat(rejected.body()).contains("circuit_open", "was not processed");
        assertThat(ORDERS.received).hasValue(0);
        assertThat(metrics.get("resilience4j.circuitbreaker.state").tag("name", "order-service").tag("state", "open")
                .gauge().value()).isEqualTo(1);
        assertThat(send(get("/api/v1/events/1", token)).statusCode()).as("otro servicio").isEqualTo(200);

        await().atMost(Duration.ofSeconds(5)).until(() -> stateOf("order-service") == State.HALF_OPEN);
        for (int i = 0; i < 3; i++) {
            assertThat(send(post(token)).statusCode()).isEqualTo(200);
        }
        assertThat(stateOf("order-service")).isEqualTo(State.CLOSED);
    }

    @Test
    void stopsCallingASlowService() throws Exception {
        EVENTS.behaviour = exchange -> {
            sleep(700);
            answer(exchange, 200, "{}");
        };
        for (int i = 0; i < 6; i++) {
            assertThat(send(get("/api/v1/events/1", token)).statusCode()).isEqualTo(200);
        }
        assertThat(send(get("/api/v1/events/1", token)).statusCode()).isEqualTo(503);
    }

    @Test
    void doesNotCountClientErrorsAsFailures() throws Exception {
        ORDERS.behaviour = exchange -> answer(exchange, 400, "{}");
        for (int i = 0; i < 30; i++) {
            assertThat(send(post(token)).statusCode()).isEqualTo(400);
        }
        assertThat(stateOf("order-service")).isEqualTo(State.CLOSED);
    }

    @Test
    void aBlockedServiceDoesNotDelayTheOthers() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ORDERS.behaviour = exchange -> {
            try {
                release.await(900, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            answer(exchange, 200, "{}");
        };
        List<CompletableFuture<HttpResponse<String>>> blocked = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            blocked.add(CLIENT.sendAsync(post(token).build(), HttpResponse.BodyHandlers.ofString()));
        }
        await().until(() -> ORDERS.received.get() == 5);

        HttpResponse<String> excess = send(post(token));
        HttpResponse<String> other = send(get("/api/v1/failures", token));
        assertThat(blocked).as("siguen esperando").noneMatch(CompletableFuture::isDone);
        release.countDown();

        assertThat(excess.statusCode()).isEqualTo(503);
        assertThat(excess.body()).contains("saturated");
        assertThat(other.statusCode()).isEqualTo(200);
        for (var response : blocked) {
            assertThat(response.get().statusCode()).isEqualTo(200);
        }
        assertThat(send(post(token)).statusCode()).as("se liberan los permisos").isEqualTo(200);
    }

    @Test
    void doesNotBlameTheServiceForSlowOrLargeUploads() throws Exception {
        assertThat(send(post(token).POST(HttpRequest.BodyPublishers.ofString("x".repeat(20_000)))).statusCode())
                .isEqualTo(413);
        try (Socket socket = new Socket("localhost", port)) {
            OutputStream out = socket.getOutputStream();
            out.write(("POST /api/v1/orders HTTP/1.1\r\nHost: localhost\r\nAuthorization: " + token
                    + "\r\nContent-Length: 1000\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            for (int i = 0; i < 8; i++) {
                out.write('x');
                out.flush();
                sleep(200);
            }
            byte[] answer = new byte[12];
            socket.setSoTimeout(5_000);
            socket.getInputStream().readNBytes(answer, 0, answer.length);
            assertThat(new String(answer, StandardCharsets.US_ASCII)).isEqualTo("HTTP/1.1 408");
        }
        assertThat(ORDERS.received).hasValue(0);
    }

    @Test
    void startsItsOwnTraceForEachRequest() throws Exception {
        String external = "0af7651916cd43dd8448eb211c80319c";
        List<String> seen = new ArrayList<>();
        ORDERS.behaviour = exchange -> {
            seen.addAll(exchange.getRequestHeaders().getOrDefault("traceparent", List.of()));
            seen.addAll(exchange.getRequestHeaders().getOrDefault("baggage", List.of()));
            seen.addAll(exchange.getRequestHeaders().getOrDefault("X-B3-TraceId", List.of()));
            answer(exchange, 200, "{}");
        };

        // El 00 final pide no registrarla.
        send(post(token).header("traceparent", "00-" + external + "-b7ad6b7169203331-00")
                .header("X-B3-TraceId", external).header("baggage", "a=b"));

        assertThat(seen).singleElement().asString().matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[13]").doesNotContain(external);
        List<SpanData> trace = spans.ofTrace(seen.getFirst().split("-")[1]);
        assertThat(trace).anyMatch(span -> !span.getParentSpanContext().isValid() && span.getName().contains("/api/v1/orders"));
        assertThat(trace).hasSizeGreaterThan(1);
        assertThat(spans.all().toString()).doesNotContain(token.substring("Bearer ".length()));
    }

    @Test
    void explainsRejectionsInTracesAndMetrics() throws Exception {
        double before = rejections("circuit_open");
        breakers.circuitBreaker("order-service").transitionToOpenState();

        HttpResponse<String> response = send(post(token).header("X-Correlation-Id", "corr-9"));

        assertThat(response.headers().firstValue("X-Correlation-Id")).contains("corr-9");
        assertThat(rejections("circuit_open")).isEqualTo(before + 1);
        assertThat(metrics.get("eirp.gateway.rejections").tag("destination", "event-processor").tag("reason", "timeout")
                .counter().count()).isZero();
        assertThat(spans.all()).anySatisfy(span -> assertThat(span.getAttributes().asMap().toString())
                .contains("eirp.rejection=circuit_open", "eirp.destination=order-service", "eirp.correlation_id=corr-9"));
    }

    @Test
    void doesNotInterpretTheAnswers() throws Exception {
        List<String> cookies = new ArrayList<>();
        ORDERS.behaviour = exchange -> {
            cookies.addAll(exchange.getRequestHeaders().getOrDefault("Cookie", List.of()));
            exchange.getResponseHeaders().add("Set-Cookie", "session=of-one-client");
            exchange.getResponseHeaders().add("Location", EVENTS.url());
            answer(exchange, 302, "");
        };
        assertThat(send(post(token)).statusCode()).isEqualTo(302);
        assertThat(send(post(IDENTITY.bearer("another", "orders:write"))).statusCode()).isEqualTo(302);
        assertThat(cookies).as("las cookies no pasan de un cliente a otro").isEmpty();
        assertThat(EVENTS.received).hasValue(0);
    }

    @Test
    void reportsAnUnreachableServiceAsNotProcessed() throws Exception {
        EVENTS.stop();
        try {
            HttpResponse<String> response = send(get("/api/v1/events/1", token));
            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(response.body()).contains("unreachable", "was not processed");
            assertThat(response.headers().firstValue("Retry-After")).contains("1");
        } finally {
            EVENTS.start();
        }
    }

    @Test
    void groupsMetricsByRoute() throws Exception {
        for (int i = 0; i < 3; i++) {
            send(get("/api/v1/orders/" + UUID.randomUUID(), token));
        }
        for (String name : List.of("http.server.requests", "http.client.requests")) {
            assertThat(metrics.get(name).meters()).as(name)
                    .noneMatch(meter -> meter.getId().getTag("uri").matches(".*[0-9a-f]{8}-.*"));
        }
    }

    private State stateOf(String service) {
        return breakers.circuitBreaker(service).getState();
    }

    private double rejections(String reason) {
        return metrics.get("eirp.gateway.rejections").tag("destination", "order-service").tag("reason", reason)
                .counter().count();
    }

    private HttpRequest.Builder get(String path, String bearer) {
        return HttpRequest.newBuilder(uri(path)).header("Authorization", bearer);
    }

    private HttpRequest.Builder post(String bearer) {
        return get("/api/v1/orders", bearer).header("Idempotency-Key", "key").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(ORDER));
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private static HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
