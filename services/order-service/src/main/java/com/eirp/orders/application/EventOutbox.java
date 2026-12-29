package com.eirp.orders.application;

import com.eirp.orders.domain.Order;
import java.util.List;
import java.util.UUID;

/** Eventos guardados junto a la orden y pendientes de publicar. */
public interface EventOutbox {

    void append(Order order);

    /** Reserva pendientes para esta transacción, saltando los que ya tiene otra instancia. */
    List<PendingEvent> lockPending(int limit);

    void markPublished(List<UUID> eventIds);

    void markFailed(UUID eventId, String error);

    /** {@code traceContext} permite continuar la traza de la petición original; puede ser nulo. */
    record PendingEvent(
            UUID eventId, String correlationId, String routingKey, String payload, String traceContext) {}
}
