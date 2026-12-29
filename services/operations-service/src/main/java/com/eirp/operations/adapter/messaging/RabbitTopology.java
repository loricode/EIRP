package com.eirp.operations.adapter.messaging;

import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class RabbitTopology {

    static final String DEAD_LETTER_QUEUE = "order-events.dlq";
    /** Cola del procesador. Publicar en el exchange repetiría el evento a consumidores que no fallaron. */
    static final String PROCESSOR_QUEUE = "order-events.process";

    /** event-processor declara la misma cola para no depender de quién arranque antes: deben coincidir. */
    @Bean
    Queue deadLetterQueue() {
        return QueueBuilder.durable(DEAD_LETTER_QUEUE)
                .quorum()
                .withArgument("x-delivery-limit", -1)
                .build();
    }
}
