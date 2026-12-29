package com.eirp.operations.adapter.messaging;

import com.eirp.operations.domain.DeadLetter;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Extrae lo que pueda de un mensaje fallido. Nunca lo rechaza: puede haber llegado aquí por ilegible. */
@Component
class DeadLetterReader {

    static final String REPLAY_HEADER = "x-eirp-replay";
    private static final int MAX_REASON_LENGTH = 1000;
    private static final int MAX_TEXT_LENGTH = 255;

    private final JsonMapper json;

    DeadLetterReader(JsonMapper json) {
        this.json = json;
    }

    DeadLetter read(Message message) {
        MessageProperties properties = message.getMessageProperties();
        byte[] body = message.getBody();
        JsonNode event = parse(body);
        UUID eventId = eventId(event);
        String correlationId = event == null ? "" : event.path("correlationId").asString("");
        return new DeadLetter(
                eventId == null ? sha256(body) : eventId.toString(),
                eventId,
                limit(properties.getMessageId(), MAX_TEXT_LENGTH),
                limit(correlationId.isBlank() ? properties.getCorrelationId() : correlationId, MAX_TEXT_LENGTH),
                limit(properties.getContentType(), MAX_TEXT_LENGTH),
                body,
                Math.max(0, number(properties, REPLAY_HEADER)),
                Math.max(1, number(properties, "x-eirp-attempts")),
                limit(reason(properties), MAX_REASON_LENGTH));
    }

    private static String reason(MessageProperties properties) {
        Object reason = properties.getHeader("x-eirp-reason");
        if (reason != null && !reason.toString().isBlank()) {
            return reason.toString();
        }
        // Lo apartó RabbitMQ por su cuenta, sin pasar por el procesador.
        Object broker = properties.getHeader("x-last-death-reason");
        return "Moved by the broker: " + (broker == null ? "unknown reason" : broker);
    }

    private JsonNode parse(byte[] body) {
        try {
            return json.readTree(body);
        } catch (JacksonException e) {
            return null;
        }
    }

    private static UUID eventId(JsonNode event) {
        try {
            return event == null ? null : UUID.fromString(event.path("eventId").asString(""));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int number(MessageProperties properties, String header) {
        Object value = properties.getHeader(header);
        return value instanceof Number number ? number.intValue() : 0;
    }

    private static String limit(String text, int length) {
        return text == null || text.length() <= length ? text : text.substring(0, length);
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
