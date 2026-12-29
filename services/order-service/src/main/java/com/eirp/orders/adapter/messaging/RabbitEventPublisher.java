package com.eirp.orders.adapter.messaging;

import com.eirp.orders.adapter.telemetry.Traces;
import com.eirp.orders.application.EventOutbox.PendingEvent;
import com.eirp.orders.application.EventPublisher;
import io.micrometer.tracing.Span;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

@Component
class RabbitEventPublisher implements EventPublisher {

    static final String EXCHANGE = "orders.events";
    private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);

    private final RabbitTemplate rabbit;
    private final Traces traces;

    RabbitEventPublisher(RabbitTemplate rabbit, Traces traces) {
        this.rabbit = rabbit;
        this.traces = traces;
    }

    @Override
    public List<Result> publish(List<PendingEvent> events) {
        List<Result> results = new ArrayList<>();
        List<CorrelationData> sent = new ArrayList<>();
        List<Span> spans = new ArrayList<>();
        String connectionError = null;
        for (PendingEvent event : events) {
            if (connectionError == null) {
                CorrelationData confirmation = new CorrelationData(event.eventId().toString());
                Span span = traces.start("outbox publish", event.traceContext());
                Traces.identify(span, event.eventId(), event.correlationId());
                try {
                    traces.run(span, () -> rabbit.send(EXCHANGE, event.routingKey(), toMessage(event), confirmation));
                    sent.add(confirmation);
                    spans.add(span);
                    continue;
                } catch (AmqpException e) {
                    // Sin conexión no tiene sentido probar el resto del lote.
                    connectionError = "Broker unavailable: " + e.getMessage();
                    Traces.finish(span, connectionError);
                }
            }
            results.add(new Result(event.eventId(), connectionError));
        }

        long deadline = System.nanoTime() + CONFIRM_TIMEOUT.toNanos();
        for (int i = 0; i < sent.size(); i++) {
            String error = awaitConfirmation(sent.get(i), deadline);
            Traces.finish(spans.get(i), error);
            results.add(new Result(events.get(i).eventId(), error));
        }
        return results;
    }

    /** Un mensaje sin cola de destino también se confirma: hay que comprobar además que no fue devuelto. */
    private static String awaitConfirmation(CorrelationData confirmation, long deadline) {
        try {
            long remaining = Math.max(0, deadline - System.nanoTime());
            CorrelationData.Confirm confirm = confirmation.getFuture().get(remaining, TimeUnit.NANOSECONDS);
            if (!confirm.ack()) {
                return "Rejected by broker: " + confirm.reason();
            }
            return confirmation.getReturned() == null
                    ? null
                    : "Unroutable: " + confirmation.getReturned().getReplyText();
        } catch (TimeoutException e) {
            return "Not confirmed in time";
        } catch (ExecutionException e) {
            return "Not confirmed: " + e.getCause();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Interrupted while waiting for confirmation";
        }
    }

    private static Message toMessage(PendingEvent event) {
        return MessageBuilder.withBody(event.payload().getBytes(StandardCharsets.UTF_8))
                .setContentType("application/json")
                .setContentEncoding("UTF-8")
                .setMessageId(event.eventId().toString())
                .setCorrelationId(event.correlationId())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
    }
}
