package com.eirp.orders;

import static org.assertj.core.api.Assertions.assertThat;

import com.eirp.orders.application.OutboxRelay;
import com.eirp.testing.RecordedSpans;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

class TracingTest extends IntegrationTest {

    private static final String QUEUE = "test.traces";
    private static final String TOKEN = IDENTITY.bearer("shop", "orders:write");

    @Autowired
    OutboxRelay relay;

    @Autowired
    RabbitTemplate rabbit;

    @Autowired
    AmqpAdmin amqp;

    @Autowired
    RecordedSpans.Reader spans;

    @BeforeEach
    void prepare() {
        amqp.declareQueue(new Queue(QUEUE));
        amqp.declareBinding(new Binding(QUEUE, Binding.DestinationType.QUEUE, "orders.events", "order.accepted.*", null));
        spans.clear();
    }

    @AfterEach
    void deleteQueue() {
        amqp.deleteQueue(QUEUE);
    }

    @Test
    void publishesInTheTraceOfTheRequest() {
        post("CUST-1", "key", null);
        // La publicación solo dispone de lo guardado en la base de datos, igual que tras un reinicio.
        assertThat(relay.publishBatch(10).published()).isEqualTo(1);

        SpanData publish = named("outbox publish");
        List<SpanData> trace = spans.ofTrace(publish.getTraceId());
        SpanData request = trace.stream().filter(span -> !span.getParentSpanContext().isValid()).findFirst().orElseThrow();
        assertThat(request.getName()).contains("/api/v1/orders");
        assertThat(publish.getParentSpanId()).isEqualTo(request.getSpanId());
        assertThat(trace).extracting(SpanData::getName).anyMatch(name -> name.contains("INSERT") || name.contains("query"));
        assertThat(received()).contains(publish.getTraceId());
        for (SpanData span : List.of(request, publish)) {
            assertThat(span.getAttributes().asMap().toString()).contains("eirp.correlation_id=corr-1", "eirp.event_id");
        }
    }

    @Test
    void publishesWithoutAUsableContext() {
        for (String stored : new String[] {null, "garbage", "00-00000000000000000000000000000000-0000000000000000-01"}) {
            post("CUST-1", "key-" + stored, null);
            jdbc.sql("UPDATE outbox_event SET trace_context = :context WHERE published_at IS NULL")
                    .param("context", stored, java.sql.Types.VARCHAR).update();

            assertThat(relay.publishBatch(10).published()).as("%s", stored).isEqualTo(1);
            assertThat(received()).as("empieza una traza nueva").matches("00-(?!0{32})[0-9a-f]{32}-.*");
        }
    }

    @Test
    void acceptsRequestsWithAnInvalidTraceHeader() {
        post("CUST-1", "key", "00-not-a-trace");

        assertThat(count("outbox_event")).isEqualTo(1);
    }

    @Test
    void marksFailedPublicationsAsErrors() {
        post("CUST-1", "key", null);
        amqp.deleteQueue(QUEUE);

        assertThat(relay.publishBatch(10).failed()).isEqualTo(1);

        assertThat(named("outbox publish").getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
    }

    @Test
    void doesNotTraceIdlePollingNorHealthChecks() {
        relay.publishBatch(10);
        assertThat(http.get().uri("/actuator/health")).hasStatusOk();

        assertThat(spans.all()).isEmpty();
    }

    @Test
    void keepsSensitiveDataOutOfTheTraces() {
        post("SECRET-CUSTOMER", "SECRET-KEY", null);
        relay.publishBatch(10);

        String exported = spans.all().toString();
        assertThat(exported).contains("outbox publish")
                .doesNotContain("SECRET-CUSTOMER", "SECRET-KEY", TOKEN.substring("Bearer ".length()));
    }

    private void post(String customer, String key, String traceparent) {
        var request = http.post().uri("/api/v1/orders")
                .header("Authorization", TOKEN)
                .header("Idempotency-Key", key)
                .header("X-Correlation-Id", "corr-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"customerId\":\"" + customer + "\",\"lines\":[{\"sku\":\"A\",\"quantity\":1}]}");
        assertThat(traceparent == null ? request : request.header("traceparent", traceparent)).hasStatus(202);
    }

    private String received() {
        Message message = rabbit.receive(QUEUE, 5_000);
        return message.getMessageProperties().getHeader("traceparent");
    }

    private SpanData named(String name) {
        return spans.all().stream().filter(span -> span.getName().equals(name)).findFirst().orElseThrow();
    }
}
