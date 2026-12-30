package com.eirp.operations.adapter.changes;

import java.util.Map;
import org.springframework.amqp.core.FanoutExchange;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** Cada consola conecta su propia cola temporal a este exchange. Si no hay ninguna, el aviso no va a ningún sitio. */
@Configuration
class RabbitChangeChannel {

    static final String EXCHANGE = "operations.changes";

    @Bean
    FanoutExchange changesExchange() {
        return new FanoutExchange(EXCHANGE);
    }

    /**
     * Con su propia plantilla: la común crea una traza por mensaje y exige que alguna cola lo reciba, y ninguna de
     * las dos cosas tiene sentido para un aviso.
     */
    @Bean
    ChangeNotifier.Channel changesChannel(ConnectionFactory connections, JsonMapper json) {
        RabbitTemplate rabbit = new RabbitTemplate(connections);
        return (Map<String, ?> message) -> rabbit.send(EXCHANGE, "", MessageBuilder
                .withBody(json.writeValueAsBytes(message))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                .setDeliveryMode(MessageDeliveryMode.NON_PERSISTENT)
                .build());
    }
}
