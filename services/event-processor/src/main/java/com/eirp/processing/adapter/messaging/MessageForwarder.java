package com.eirp.processing.adapter.messaging;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

/** Copia un mensaje a otra cola y espera la confirmación. El original se confirma después. */
@Component
class MessageForwarder {

    private static final long CONFIRM_TIMEOUT_SECONDS = 5;

    /** Los pone RabbitMQ al reentregar. En la copia serían falsos: empieza una vida nueva. */
    static final String DELIVERY_COUNT = "x-delivery-count";
    private static final String ACQUIRED_COUNT = "x-acquired-count";

    private final RabbitTemplate rabbit;

    MessageForwarder(RabbitTemplate rabbit) {
        this.rabbit = rabbit;
    }

    void forward(Message original, String queue, Map<String, Object> headers) {
        Message copy = MessageBuilder.fromClonedMessage(original)
                .removeHeader(DELIVERY_COUNT)
                .removeHeader(ACQUIRED_COUNT)
                .copyHeaders(headers)
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .build();
        CorrelationData confirmation = new CorrelationData();
        rabbit.send("", queue, copy, confirmation);
        boolean delivered;
        try {
            delivered = confirmation.getFuture().get(CONFIRM_TIMEOUT_SECONDS, TimeUnit.SECONDS).ack()
                    && confirmation.getReturned() == null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AmqpException("Interrupted while forwarding to " + queue, e);
        } catch (Exception e) {
            throw new AmqpException("Not confirmed by " + queue, e);
        }
        if (!delivered) {
            throw new AmqpException("Not accepted by " + queue);
        }
    }
}
