package com.eirp.processing.adapter.messaging;

import com.eirp.processing.adapter.messaging.EventContract.ViolationException;
import com.eirp.processing.adapter.telemetry.Traces;
import com.eirp.processing.application.Decision;
import com.eirp.processing.application.EventProcessing;
import com.eirp.processing.domain.Delivery;
import com.eirp.processing.domain.OrderAccepted;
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
    static final String REPLAY_HEADER = "x-eirp-replay";
    static final String ATTEMPTS_HEADER = "x-eirp-attempts";
    static final String REASON_HEADER = "x-eirp-reason";
    private static final int MAX_REASON_LENGTH = 1000;
    private static final Logger log = LoggerFactory.getLogger(OrderEventListener.class);

    private final EventContract contract;
    private final EventProcessing processing;
    private final MessageForwarder forwarder;
    private final MeterRegistry metrics;
    private final Traces traces;
    private final int postponeLevel;

    OrderEventListener(
            EventContract contract,
            EventProcessing processing,
            MessageForwarder forwarder,
            MeterRegistry metrics,
            Traces traces,
            @Value("${eirp.retry.postpone-level}") int postponeLevel) {
        this.contract = contract;
        this.processing = processing;
        this.forwarder = forwarder;
        this.metrics = metrics;
        this.traces = traces;
        this.postponeLevel = postponeLevel;
    }

    @RabbitListener(queues = RabbitTopology.QUEUE, ackMode = "MANUAL")
    void receive(Message message, Channel channel) throws IOException {
        long tag = message.getMessageProperties().getDeliveryTag();
        try {
            Decision decision = decide(message);
            settle(message, decision);
            if (!(decision instanceof Decision.Complete)) {
                traces.fail(decision.getClass().getSimpleName());
            }
            metrics.counter("eirp.events.handled", "decision", decision.getClass().getSimpleName()).increment();
        } catch (RuntimeException e) {
            // Ni siquiera se pudo reenviar. Vuelve a la cola con reject y no con nack: RabbitMQ solo cuenta
            // el primero, y sin ese contador el mensaje podría girar sin fin.
            log.error("Message {} returned to the queue", message.getMessageProperties().getMessageId(), e);
            traces.fail("ReturnedToQueue");
            channel.basicReject(tag, true);
            return;
        }
        channel.basicAck(tag, false);
    }

    private Decision decide(Message message) {
        Delivery delivery = new Delivery(
                intHeader(message, REPLAY_HEADER, 0), Math.max(1, intHeader(message, ATTEMPT_HEADER, 1)));
        traces.attempt(delivery.replay(), delivery.attempt());
        try {
            OrderAccepted event = contract.read(message.getBody());
            traces.identify(event.eventId(), event.correlationId());
            int returned = intHeader(message, MessageForwarder.DELIVERY_COUNT, 0);
            if (returned >= RabbitTopology.DELIVERY_LIMIT) {
                // Última entrega antes de que RabbitMQ lo aparte por su cuenta, sin dejar constancia del estado.
                return processing.reject(
                        event.eventId(),
                        event.correlationId(),
                        delivery,
                        "Delivered " + (returned + 1) + " times without finishing");
            }
            return processing.process(event, delivery);
        } catch (ViolationException e) {
            traces.identify(e.eventId(), e.correlationId());
            return processing.reject(e.eventId(), e.correlationId(), delivery, e.getMessage());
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

    private static int intHeader(Message message, String name, int defaultValue) {
        Object value = message.getMessageProperties().getHeader(name);
        return value instanceof Number number ? number.intValue() : defaultValue;
    }
}
