package com.eirp.orders.application;

import java.util.UUID;

public record RegisteredOrder(UUID orderId, UUID eventId, String correlationId) {}
