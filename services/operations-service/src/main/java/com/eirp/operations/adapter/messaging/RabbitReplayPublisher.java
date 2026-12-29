package com.eirp.operations.adapter.messaging;

import com.eirp.operations.application.FailureStore.PendingReplay;
import com.eirp.operations.application.ReplayPublisher;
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
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

@Component
class RabbitReplayPublisher implements ReplayPublisher {

    private static final Duration CONFIRM_TIMEOUT = Duration.ofSeconds(5);

    private final RabbitTemplate rabbit;

    RabbitReplayPublisher(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    @Override
    public List<String> publish(List<PendingReplay> replays) {
        List<CorrelationData> sent = new ArrayList<>();
        String connectionError = null;
        for (PendingReplay replay : replays) {
            CorrelationData confirmation = new CorrelationData();
            try {
                rabbit.send("", RabbitTopology.PROCESSOR_QUEUE, toMessage(replay), confirmation);
                sent.add(confirmation);
            } catch (AmqpException e) {
                // Sin conexión no tiene sentido probar el resto del lote.
                connectionError = "Broker unavailable: " + e.getMessage();
                break;
            }
        }
        List<String> errors = new ArrayList<>();
        long deadline = System.nanoTime() + CONFIRM_TIMEOUT.toNanos();
        for (CorrelationData confirmation : sent) {
            errors.add(awaitConfirmation(confirmation, deadline));
        }
        while (errors.size() < replays.size()) {
            errors.add(connectionError);
        }
        return errors;
    }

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

    /** El contenido original sin cambios y el número de reproceso. El contador de intentos empieza de cero. */
    private static Message toMessage(PendingReplay replay) {
        return MessageBuilder.withBody(replay.payload())
                .setContentType(replay.contentType() == null
                        ? MessageProperties.CONTENT_TYPE_BYTES
                        : replay.contentType())
                .setMessageId(replay.messageId())
                .setCorrelationId(replay.failure().correlationId())
                .setHeader(DeadLetterReader.REPLAY_HEADER, replay.failure().replay())
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
    }
}
