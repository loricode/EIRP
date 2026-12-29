package com.eirp.orders.application;

import com.eirp.orders.application.EventOutbox.PendingEvent;
import java.util.List;
import java.util.UUID;

public interface EventPublisher {

    /** Devuelve un resultado por evento. No lanza excepción si la mensajería no está disponible. */
    List<Result> publish(List<PendingEvent> events);

    /** {@code error} es nulo cuando la mensajería confirmó y encaminó el evento. */
    record Result(UUID eventId, String error) {
        public boolean delivered() {
            return error == null;
        }
    }
}
