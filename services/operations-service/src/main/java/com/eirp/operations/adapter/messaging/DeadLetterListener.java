package com.eirp.operations.adapter.messaging;

import com.eirp.operations.adapter.telemetry.Traces;
import com.eirp.operations.application.FailureIntake;
import com.eirp.operations.domain.DeadLetter;
import com.rabbitmq.client.Channel;
import java.io.IOException;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/** Un mensaje se confirma solo cuando su fallo está guardado. */
@Component
class DeadLetterListener {

    private static final Duration PAUSE_AFTER_ERROR = Duration.ofSeconds(2);
    private static final Logger log = LoggerFactory.getLogger(DeadLetterListener.class);

    private final DeadLetterReader reader;
    private final FailureIntake intake;
    private final Traces traces;

    DeadLetterListener(DeadLetterReader reader, FailureIntake intake, Traces traces) {
        this.reader = reader;
        this.intake = intake;
        this.traces = traces;
    }

    @RabbitListener(queues = RabbitTopology.DEAD_LETTER_QUEUE, ackMode = "MANUAL", concurrency = "1")
    void receive(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        try {
            DeadLetter failed = reader.read(message);
            traces.identifyCurrent(failed.eventId(), failed.correlationId());
            intake.register(failed);
        } catch (RuntimeException e) {
            log.error("Dead letter not stored, it stays in the queue: {}", e.getMessage());
            pause();
            channel.basicNack(tag, false, true);
            return;
        }
        channel.basicAck(tag, false);
    }

    /** Sin la espera, el mensaje volvería de inmediato en un bucle rápido. */
    private static void pause() {
        try {
            Thread.sleep(PAUSE_AFTER_ERROR);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
