package com.eirp.processing.adapter.messaging;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class RabbitTopology {

    static final String EXCHANGE = "orders.events";
    static final String QUEUE = "order-events.process";
    static final String DEAD_LETTER_QUEUE = "order-events.dlq";
    static final int DELIVERY_LIMIT = 5;

    /** @param failedAttempt intento que acaba de fallar; el primero espera en la cola 1 */
    static String retryQueue(int failedAttempt) {
        return "order-events.retry." + failedAttempt;
    }

    @Bean
    Declarables topology(@Value("${eirp.retry.delays}") Duration[] delays) {
        TopicExchange exchange = new TopicExchange(EXCHANGE, true, false);
        Queue main = deadLetteringTo(DEAD_LETTER_QUEUE, QueueBuilder.durable(QUEUE)
                        // Protege del mensaje que tumba el proceso antes de poder contar el intento.
                        .withArgument("x-delivery-limit", DELIVERY_LIMIT))
                .build();
        // El asterisco incluye versiones futuras: es mejor apartarlas en la DLQ que no recibirlas.
        Binding binding = BindingBuilder.bind(main).to(exchange).with("order.accepted.*");

        // Sin este argumento, RabbitMQ borra un mensaje tras 21 entregas sin confirmar.
        // operations-service declara la misma cola: los argumentos deben coincidir.
        Queue deadLetters = QueueBuilder.durable(DEAD_LETTER_QUEUE)
                .quorum()
                .withArgument("x-delivery-limit", -1)
                .build();

        List<Declarable> declarables = new ArrayList<>(List.of(exchange, main, binding, deadLetters));
        for (int i = 0; i < delays.length; i++) {
            // Una cola por espera: RabbitMQ solo hace vencer el mensaje que está al frente.
            declarables.add(deadLetteringTo(QUEUE, QueueBuilder.durable(retryQueue(i + 1))
                            .ttl(Math.toIntExact(delays[i].toMillis())))
                    .build());
        }
        return new Declarables(declarables);
    }

    /** Con at-least-once, RabbitMQ no borra el mensaje hasta que la cola de destino lo confirma. */
    private static QueueBuilder deadLetteringTo(String queue, QueueBuilder builder) {
        return builder.quorum()
                .deadLetterExchange("")
                .deadLetterRoutingKey(queue)
                .withArgument("x-dead-letter-strategy", "at-least-once")
                .withArgument("x-overflow", "reject-publish");
    }
}
