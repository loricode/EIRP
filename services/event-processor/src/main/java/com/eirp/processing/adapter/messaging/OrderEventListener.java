package com.eirp.processing.adapter.messaging;

import com.eirp.processing.adapter.messaging.EventContract.ViolationException;
import com.eirp.processing.application.Decision;
import com.eirp.processing.application.EventProcessing;
import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class OrderEventListener {

    static final String ATTEMPT_HEADER = "x-eirp-attempt";
    static final String ATTEMPTS_HEADER = "x-eirp-attempts";
    static final String REASON_HEADER = "x-eirp-reason";
    private static final int MAX_REASON_LENGTH = 1000;
    private static final Logger log = LoggerFactory.getLogger(OrderEventListener.class);

    private final EventContract contract;
    private final EventProcessing processing;
    private final MessageForwarder forwarder;
    private final MeterRegistry metrics;
    private final int postponeLevel;

    OrderEventListener(
            EventContract contract,
            EventProcessing processing,
            MessageForwarder forwarder,
            MeterRegistry metrics,
            @Value("${eirp.retry.postpone-level}") int postponeLevel) {
        this.contract = contract;
        this.processing = processing;
        this.forwarder = forwarder;
        this.metrics = metrics;
        this.postponeLevel = postponeLevel;
    }

    @RabbitListener(queues = RabbitTopology.QUEUE, ackMode = "MANUAL")
    void receive(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        try {
            Decision decision = decide(message);
            settle(message, decision);
            metrics.counter("eirp.events.handled", "decision", decision.getClass().getSimpleName()).increment();
        } catch (RuntimeException e) {
            // Ni siquiera se pudo reenviar. Vuelve a la cola; el límite de entregas evita un bucle infinito.
            log.error("Message {} returned to the queue", message.getMessageProperties().getMessageId(), e);
            channel.basicNack(tag, false, true);
            return;
        }
        channel.basicAck(tag, false);
    }

    private Decision decide(Message message) {
        int attempt = attemptOf(message);
        try {
            return processing.process(contract.read(message.getBody()), attempt);
        } catch (ViolationException e) {
            return processing.reject(e.eventId(), e.correlationId(), attempt, e.getMessage());
        }
    }

    private void settle(Message message, Decision decision) {
        switch (decision) {
            case Decision.Complete() -> { }
            case Decision.Retry(int failedAttempt) -> forwarder.forward(
                    message,
                    RabbitTopology.retryQueue(failedAttempt),
                    Map.of(ATTEMPT_HEADER, failedAttempt + 1));
            case Decision.Postpone(int attempt) -> forwarder.forward(
                    message, RabbitTopology.retryQueue(postponeLevel), Map.of(ATTEMPT_HEADER, attempt));
            case Decision.DeadLetter(int attempts, String reason) -> forwarder.forward(
                    message,
                    RabbitTopology.DEAD_LETTER_QUEUE,
                    Map.of(
                            ATTEMPTS_HEADER, attempts,
                            REASON_HEADER, reason.substring(0, Math.min(reason.length(), MAX_REASON_LENGTH))));
        }
    }

    private static int attemptOf(Message message) {
        Object attempt = message.getMessageProperties().getHeader(ATTEMPT_HEADER);
        return attempt instanceof Number number ? Math.max(1, number.intValue()) : 1;
    }
}
