package com.eirp.orders.adapter.messaging;

import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** El emisor solo conoce el exchange. Cada consumidor declara sus propias colas. */
@Configuration
class RabbitTopology {

    @Bean
    TopicExchange orderEvents() {
        return new TopicExchange(RabbitEventPublisher.EXCHANGE, true, false);
    }
}
