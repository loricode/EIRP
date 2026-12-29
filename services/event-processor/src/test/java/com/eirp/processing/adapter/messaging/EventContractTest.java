package com.eirp.processing.adapter.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.eirp.processing.adapter.messaging.EventContract.ViolationException;
import com.eirp.processing.domain.OrderAccepted;
import com.eirp.processing.domain.OrderAccepted.Line;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class EventContractTest {

    private final EventContract contract = new EventContract(JsonMapper.builder().build());

    EventContractTest() throws IOException {}

    @Test
    void readsAValidEvent() throws Exception {
        OrderAccepted event = contract.read(example("valid"));

        assertThat(event.eventId()).hasToString("0b8f6c1e-6f0a-4c39-9d55-0c5f6f2f7a11");
        assertThat(event.correlationId()).isEqualTo("demo-0001");
        assertThat(event.lines()).containsExactly(new Line("KEYBOARD-01", 2), new Line("MOUSE-01", 1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid-unsupported-version", "invalid-missing-event-id", "invalid-zero-quantity", "invalid-no-lines"})
    void rejectsEventsThatBreakTheContract(String example) throws Exception {
        byte[] body = example(example);

        ViolationException violation = catchThrowableOfType(ViolationException.class, () -> contract.read(body));

        assertThat(violation).hasMessageStartingWith("Contract violation");
        assertThat(violation.eventId() == null).isEqualTo(example.equals("invalid-missing-event-id"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{not json", "[]", "null", "42", "{} trailing"})
    void rejectsUnreadableMessages(String body) {
        assertThat(catchThrowableOfType(
                        ViolationException.class, () -> contract.read(body.getBytes(StandardCharsets.UTF_8))))
                .isNotNull();
    }

    @Test
    void rejectsDatesThatDoNotExist() throws Exception {
        String body = new String(example("valid"), StandardCharsets.UTF_8)
                .replaceFirst("\"occurredAt\": *\"[^\"]+\"", "\"occurredAt\": \"2026-02-30T10:00:00Z\"");

        ViolationException violation = catchThrowableOfType(
                ViolationException.class, () -> contract.read(body.getBytes(StandardCharsets.UTF_8)));

        assertThat(violation).hasMessage("Contract violation: occurredAt is not a real date");
        assertThat(violation.eventId()).isNotNull();
    }

    private static byte[] example(String name) throws IOException {
        try (InputStream file = EventContractTest.class.getResourceAsStream("/contracts/examples/" + name + ".json")) {
            return file.readAllBytes();
        }
    }
}
