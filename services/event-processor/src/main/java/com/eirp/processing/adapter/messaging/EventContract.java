package com.eirp.processing.adapter.messaging;

import com.eirp.processing.domain.OrderAccepted;
import com.networknt.schema.Error;
import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Traduce el mensaje al dominio después de validarlo contra el esquema compartido. */
@Component
class EventContract {

    private static final String SCHEMA = "/contracts/order-accepted.v1.schema.json";

    private final Schema schema;
    private final JsonMapper json;

    EventContract(JsonMapper json) throws IOException {
        this.json = json;
        try (InputStream source = EventContract.class.getResourceAsStream(SCHEMA)) {
            this.schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(source);
        }
    }

    OrderAccepted read(byte[] body) throws ViolationException {
        String text = new String(body, StandardCharsets.UTF_8);
        JsonNode event;
        List<Error> errors;
        try {
            event = json.readTree(text);
            errors = schema.validate(text, InputFormat.JSON);
        } catch (JacksonException | IllegalArgumentException e) {
            throw new ViolationException(null, null, "Unreadable message");
        }
        if (!errors.isEmpty()) {
            String detail = errors.stream().map(Error::toString).limit(5).collect(Collectors.joining("; "));
            throw new ViolationException(eventId(event), correlationId(event), "Contract violation: " + detail);
        }
        List<OrderAccepted.Line> lines = new ArrayList<>();
        for (JsonNode line : event.path("data").path("lines")) {
            lines.add(new OrderAccepted.Line(line.path("sku").asString(), line.path("quantity").asInt()));
        }
        return new OrderAccepted(
                eventId(event),
                correlationId(event),
                occurredAt(event),
                UUID.fromString(event.path("data").path("orderId").asString()),
                lines);
    }

    /** El esquema comprueba el formato, pero admite fechas que no existen, como el 30 de febrero. */
    private static Instant occurredAt(JsonNode event) throws ViolationException {
        try {
            return Instant.parse(event.path("occurredAt").asString());
        } catch (DateTimeParseException e) {
            throw new ViolationException(
                    eventId(event), correlationId(event), "Contract violation: occurredAt is not a real date");
        }
    }

    private static UUID eventId(JsonNode event) {
        try {
            return UUID.fromString(event.path("eventId").asString(""));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String correlationId(JsonNode event) {
        String value = event.path("correlationId").asString("");
        return value.isBlank() ? "unknown" : value;
    }

    static class ViolationException extends Exception {

        private final transient UUID eventId;
        private final String correlationId;

        ViolationException(UUID eventId, String correlationId, String message) {
            super(message);
            this.eventId = eventId;
            this.correlationId = correlationId;
        }

        UUID eventId() {
            return eventId;
        }

        String correlationId() {
            return correlationId;
        }
    }
}
