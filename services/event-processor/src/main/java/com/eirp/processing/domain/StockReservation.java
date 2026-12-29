package com.eirp.processing.domain;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Decide si una orden puede reservarse completa. No reserva parcialmente. */
public record StockReservation(Map<String, Integer> requested, List<String> shortages) {

    /** Unidades pedidas por SKU, siempre en el mismo orden: bloquearlas así evita interbloqueos. */
    public static Map<String, Integer> requestedBySku(OrderAccepted event) {
        Map<String, Integer> requested = new TreeMap<>();
        event.lines().forEach(line -> requested.merge(line.sku(), line.quantity(), Integer::sum));
        return requested;
    }

    /** @param available existencias por SKU; un SKU ausente no existe en el inventario */
    public static StockReservation decide(Map<String, Integer> requested, Map<String, Integer> available) {
        List<String> shortages = requested.entrySet().stream()
                .filter(line -> available.getOrDefault(line.getKey(), 0) < line.getValue())
                .map(line -> available.containsKey(line.getKey())
                        ? "%s: requested %d, available %d"
                                .formatted(line.getKey(), line.getValue(), available.get(line.getKey()))
                        : line.getKey() + ": unknown SKU")
                .toList();
        return new StockReservation(requested, shortages);
    }

    public boolean accepted() {
        return shortages.isEmpty();
    }

    public String rejectionReason() {
        return accepted() ? null : "Insufficient stock. " + String.join("; ", shortages);
    }
}
